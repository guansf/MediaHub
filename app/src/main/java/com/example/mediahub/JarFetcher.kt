package com.example.mediahub

import com.example.mediahub.core.dynamic.CacheVerdict
import com.example.mediahub.core.dynamic.JarCachePolicy
import com.example.mediahub.core.dynamic.JarDelivery
import com.example.mediahub.core.dynamic.JarIntegrity
import com.example.mediahub.core.dynamic.JarIntegrityException
import com.example.mediahub.core.dynamic.PartialTransfer
import com.example.mediahub.core.dynamic.ResumePlanner
import com.example.mediahub.core.dynamic.RetryPolicy
import com.example.mediahub.core.dynamic.TransferFailKind
import com.example.mediahub.core.dynamic.TransferFailures

/**
 * jar 下发的执行层：缓存 → 续传 → 重试 → 校验 → 落盘。
 *
 * 顺序是有讲究的，不是随便排的：
 *
 * 1. **先判缓存**。命中就完全不必碰网络，这是弱网下能不能用的分水岭。
 * 2. **再谈续传**。断点只有在「上次真的断过」时才有意义，而判断依据是半成品文件。
 * 3. **重试包在外层**。每次重试都重新规划续传 —— 因为上一轮可能已经推进了偏移，
 *    或者服务端换了文件需要从头来。
 * 4. **md5 放最后**。而且校验失败时**必须作废半成品**，否则下一轮会把坏字节当好的续上去。
 *
 * 反例也要说清：如果把重试写在续传里面（重试时复用同一个 offset），
 * 服务端换文件后就会得到「前半旧 + 后半新」的拼接文件，现象是偶发校验失败，
 * 而这种缺陷在本地测试里基本不可能复现。
 */
object JarFetcher {

    /** 一次下发的结局。字段够多是为了日志能如实还原「到底走的是哪条路径」。 */
    data class Outcome(
        val bytes: ByteArray,
        val md5: String,
        val fromCache: Boolean,
        val verdict: CacheVerdict,
        val usedStale: Boolean,
        /** 实际发出的请求次数（缓存命中为 0）。 */
        val attempts: Int,
        /** 本轮从已有字节续上的量。 */
        val resumedFrom: Long,
        val elapsedMs: Long,
    ) {
        fun describe(): String = buildString {
            append(if (fromCache) "cache-hit" else "network")
            append(" md5=${md5.take(8)} ${bytes.size}B")
            if (usedStale) append(" [过期缓存兜底]")
            if (attempts > 0) append(" attempts=$attempts")
            if (resumedFrom > 0) append(" resumed=${resumedFrom}B")
            append(" ${elapsedMs}ms")
        }
    }

    private const val MAX_RESTARTS = 2
    private const val CHUNK = 16 * 1024

    /**
     * 取到可用的 jar 字节。
     *
     * 失败策略：网络尽力而为，但**绝不静默降级成「没有 jar」**。
     * 只有一种情况会拿过期缓存顶上：确实下过一份完整且校验通过的，且这次网络彻底失败。
     * 那种情况下宁可加载旧版爬虫（用户看得见片单），也不要让整个源变成空列表。
     */
    fun fetch(
        store: JarCacheStore,
        delivery: JarDelivery,
        ttlMs: Long = JarCachePolicy.DEFAULT_TTL_MS,
        policy: RetryPolicy = RetryPolicy(),
        log: (String) -> Unit,
    ): Outcome {
        val startedAt = System.currentTimeMillis()
        val url = delivery.url
        val declared = delivery.md5

        val cached = store.load(url, declared)
        val decision = JarCachePolicy.evaluate(
            entry = cached?.entry,
            url = url,
            declaredMd5 = declared,
            nowMs = startedAt,
            ttlMs = ttlMs,
        )
        log("cache: ${delivery.fileName} ${decision.describe()} | dir=${store.stats()}")

        if (cached != null && !decision.needsNetwork) {
            return Outcome(
                bytes = cached.bytes,
                md5 = cached.entry.actualMd5,
                fromCache = true,
                verdict = decision.verdict,
                usedStale = false,
                attempts = 0,
                resumedFrom = 0L,
                elapsedMs = System.currentTimeMillis() - startedAt,
            )
        }

        // 过期缓存先留着，等网络彻底失败再拿出来兜底
        val staleBytes = cached?.takeIf { decision.usableAsFallback }?.bytes
        if (staleBytes != null) log("cache: 保留过期副本 ${staleBytes.size}B 作为离线兜底")

        var attempt = 0
        var restarts = 0
        var lastFailure = ""
        var resumedFrom = 0L

        while (attempt < policy.maxAttempts) {
            attempt++
            val plan = ResumePlanner.plan(
                partial = store.partState(url, declared),
                url = url,
                declaredMd5 = declared,
            )
            if (plan.isRestart) store.clearPart(url, declared)
            if (plan.offset > 0) resumedFrom = maxOf(resumedFrom, plan.offset)
            log("fetch: attempt $attempt/${policy.maxAttempts} ${plan.reason}")

            var mismatch: String? = null
            val sink = store.openPart(url, declared)
            try {
                if (plan.isRestart) sink.truncate()
                val meta = AndroidHttp.streamRange(url, plan.offset, plan.ifRange) { m, input ->
                    val why = ResumePlanner.validateResponse(plan, m.code, m.contentRange)
                    if (why != null) {
                        mismatch = why
                        return@streamRange
                    }
                    // 先把校验器落盘，再开始读 body：中途被杀时下一轮才知道「还是不是同一份」
                    store.savePartMeta(
                        PartialTransfer(
                            url = url,
                            declaredMd5 = declared,
                            downloadedBytes = sink.position(),
                            totalBytes = m.totalBytes,
                            etag = m.etag,
                            lastModified = m.lastModified,
                        ),
                    )
                    copy(input, sink)
                    store.savePartMeta(
                        PartialTransfer(
                            url = url,
                            declaredMd5 = declared,
                            downloadedBytes = sink.position(),
                            totalBytes = m.totalBytes,
                            etag = m.etag,
                            lastModified = m.lastModified,
                        ),
                    )
                    log(
                        "fetch: HTTP ${m.code}${if (m.isPartial) " 分段自 ${m.contentRange?.start}B" else " 全量"}" +
                            " 收到 ${sink.position()}B" +
                            (if (m.totalBytes > 0) "/${m.totalBytes}B" else "") +
                            (if (m.etag.isNotBlank()) " etag=${m.etag.take(16)}" else ""),
                    )
                }

                if (mismatch != null) {
                    // 不是网络失败，是「这份半成品接不上去」：丢掉重来，不消耗重试次数，
                    // 但要限次，否则服务端永远回 200 时会打转
                    log("fetch: ${mismatch}，丢弃半成品从头下载")
                    sink.close()
                    store.clearPart(url, declared)
                    restarts++
                    attempt--
                    if (restarts > MAX_RESTARTS) {
                        lastFailure = mismatch!!
                        break
                    }
                    continue
                }

                val total = sink.position()
                sink.close()

                if (meta.totalBytes > 0 && total < meta.totalBytes) {
                    // 服务端说还有更多，但流已经结束：连接被中途掐断。
                    // 这不是成功，必须当网络错误处理 —— 否则会把半截 jar 存成缓存
                    throw java.io.IOException("响应提前结束 ${total}/${meta.totalBytes}B")
                }

                val bytes = store.takePart(url, declared)
                    ?: throw java.io.IOException("半成品丢失（$total 字节）")
                val md5 = JarIntegrity.md5Hex(bytes)
                if (declared.isNotBlank() && !md5.equals(declared, ignoreCase = true)) {
                    // 内容不可信：半成品必须清掉，下一轮从头下。
                    // 保留半成品去重试，等于把坏字节拼进好字节里
                    throw JarIntegrityException(
                        "jar 校验失败：${delivery.fileName} 期望 md5=${declared.lowercase()} " +
                            "实际=${md5.lowercase()}（${bytes.size} 字节）",
                    )
                }

                store.save(
                    bytes = bytes,
                    url = url,
                    declaredMd5 = declared,
                    md5 = md5,
                    fileName = delivery.fileName,
                    fetchedAtMs = System.currentTimeMillis(),
                    etag = meta.etag,
                    lastModified = meta.lastModified,
                )
                log("fetch ok: ${delivery.fileName} ${bytes.size}B md5=${md5.take(8)} attempt=$attempt restarts=$restarts")
                return Outcome(
                    bytes = bytes,
                    md5 = md5,
                    fromCache = false,
                    verdict = decision.verdict,
                    usedStale = false,
                    attempts = attempt,
                    resumedFrom = resumedFrom,
                    elapsedMs = System.currentTimeMillis() - startedAt,
                )
            } catch (e: Exception) {
                runCatching { sink.close() }
                val failure = when (e) {
                    is HttpStatusException -> e.failure
                    is JarIntegrityException -> TransferFailures.classify(null, null)
                        .copy(kind = TransferFailKind.INTEGRITY, message = e.message.orEmpty())
                    else -> TransferFailures.classify(null, e)
                }
                lastFailure = failure.describe()
                val collected = store.partBytes(url, declared)
                log("fetch: attempt $attempt 失败 ${failure.describe()}（已收 ${collected}B）")

                if (!policy.shouldRetry(attempt, failure.kind)) break
                if (failure.kind.requiresRestart) store.clearPart(url, declared)
                val delay = policy.delayBefore(attempt + 1)
                log("fetch: ${delay}ms 后重试（${policy.describe()}）")
                if (delay > 0) runCatching { Thread.sleep(delay) }
            }
        }

        if (staleBytes != null) {
            log("fetch: 网络不可用，启用过期缓存兜底 ${staleBytes.size}B（最后错误：$lastFailure）")
            return Outcome(
                bytes = staleBytes,
                md5 = JarIntegrity.md5Hex(staleBytes),
                fromCache = true,
                verdict = CacheVerdict.STALE,
                usedStale = true,
                attempts = attempt,
                resumedFrom = 0L,
                elapsedMs = System.currentTimeMillis() - startedAt,
            )
        }

        throw java.io.IOException(
            "jar 下发失败：${delivery.fileName} 已试 $attempt 次。最后错误：$lastFailure" +
                "（半成品 ${store.partBytes(url, declared)}B 已保留，下次切源会续传）",
        )
    }

    /** 逐块搬运。不用 readBytes()：那样中途断流会把已收到的部分全丢掉，续传就没断点可用。 */
    private fun copy(input: java.io.InputStream, sink: TransferSink) {
        val buf = ByteArray(CHUNK)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (n == 0) continue
            sink.append(buf, 0, n)
        }
    }
}
