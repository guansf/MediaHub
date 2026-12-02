package com.example.mediahub.core.dynamic

import java.security.MessageDigest

/**
 * jar 下发的本地缓存。
 *
 * 为什么必须做：csp 源此前每切一次就重下一次 jar —— 切回演示源再切回来、切线路、重进页面，
 * 一个几 MB 的 jar 在家用网络上要几百毫秒起，弱网直接超时，而它一周都未必变一次。
 *
 * 判定规则的核心是一句话：**配置给了 md5，md5 就是版本号，不用再看时间**。
 * 内容寻址比 TTL 强，因为 TTL 只是猜「大概没变」，md5 能确定「要的就是这份字节」。
 * TTL 只在配置没给 md5（或给的 hash 非法）时兜底。
 */
data class JarCacheEntry(
    /** 下载时的地址。主备线路同一份 jar 时地址不同，所以它只用于「没 md5」时的判定与排查。 */
    val url: String,
    /** 配置声明的 md5，空表示配置没给。 */
    val declaredMd5: String,
    /** 实际内容的 md5，缓存判定的真正依据。 */
    val actualMd5: String,
    val fileName: String,
    val size: Long,
    /** 落盘时间（epoch ms），算 TTL 用。 */
    val fetchedAtMs: Long,
    val etag: String = "",
    val lastModified: String = "",
)

enum class CacheVerdict(val label: String) {
    /** 可直接用，不必联网。 */
    FRESH("fresh"),

    /** 过期了，先联网取新的；取不到时还能兜底用（离线可用性靠它）。 */
    STALE("stale"),

    /** 不可用（没有，或与配置要求的版本不符），必须联网。 */
    MISS("miss"),
}

/**
 * 一次缓存判定。带 reason 是硬要求：缓存这种事出问题时表现是「用了旧 jar」或
 * 「明明有缓存却还在下载」，没日志就只能靠猜。
 */
data class CacheDecision(val verdict: CacheVerdict, val reason: String) {
    /** 能不能拿来加载（FRESH 与 STALE 都可以，STALE 要等网络失败后才降级用）。 */
    val usable: Boolean get() = verdict != CacheVerdict.MISS

    /** 是不是还得走一次网络。 */
    val needsNetwork: Boolean get() = verdict != CacheVerdict.FRESH

    /** 网络全挂时是否允许用过期缓存。 */
    val usableAsFallback: Boolean get() = verdict == CacheVerdict.STALE

    fun describe(): String = "${verdict.label}($reason)"
}

object JarCachePolicy {

    /** 默认 12 小时：TVBox 生态的 spider jar 更新周期通常是天级，太短等于没缓存。 */
    const val DEFAULT_TTL_MS: Long = 12 * 60 * 60 * 1000L

    /**
     * 判定缓存是否可用。
     *
     * 四种结局，每一种都要能说清原因：
     * 1. 没有 entry → miss
     * 2. 配置给了 md5：与实际内容 md5 一致 → fresh（TTL 无关）；不一致 → miss
     *    （配置要求另一份字节，缓存再新也不能用，否则会加载到旧爬虫）
     * 3. 配置没给 md5：地址变了 → miss（拿别的站点的 jar 去跑当前站点，
     *    表现是「能出内容但全错」，比失败难查得多）
     * 4. 配置没给 md5、地址也对：TTL 内 → fresh，超时 → stale
     */
    fun evaluate(
        entry: JarCacheEntry?,
        url: String,
        declaredMd5: String,
        nowMs: Long,
        ttlMs: Long = DEFAULT_TTL_MS,
    ): CacheDecision {
        if (entry == null) return CacheDecision(CacheVerdict.MISS, "无缓存")

        val want = declaredMd5.trim().lowercase()
        if (want.isNotEmpty()) {
            if (!entry.actualMd5.equals(want, ignoreCase = true)) {
                return CacheDecision(
                    CacheVerdict.MISS,
                    "配置 md5 变了: 缓存=${entry.actualMd5.take(8)} 配置=$want 期望=${want.take(8)}",
                )
            }
            // 内容对得上，但调用方要求强制重验（ttl<0）时仍要联网：
            // 「配置 md5 命中」只说明缓存的字节是对的，不代表用户不想刷新
            if (ttlMs < 0) {
                return CacheDecision(
                    CacheVerdict.STALE,
                    "强制重验（ttl<0），md5 命中但跳过缓存, age=${human(entry.fetchedAtMs, nowMs)}",
                )
            }
            return CacheDecision(CacheVerdict.FRESH, "配置 md5 命中, age=${human(entry.fetchedAtMs, nowMs)}")
        }

        if (entry.url != url) {
            return CacheDecision(CacheVerdict.MISS, "地址变了且配置未给 md5，无法确认是同一份")
        }

        val limit = ttlMs
        // 负数是一个显式的开关：忽略 TTL，一律联网重验（但保留 stale 兜底）。
        // 「强制重下」如果用 ttl=0 表达，会和「age == ttl 算新鲜」的边界规则打架，
        // 结果是想强制的时候不生效 —— 这种歧义不如换个语义明确的值。
        if (limit < 0) {
            return CacheDecision(CacheVerdict.STALE, "强制重验（ttl<0），age=${human(entry.fetchedAtMs, nowMs)}")
        }

        val age = (nowMs - entry.fetchedAtMs).coerceAtLeast(0)
        return if (age <= limit) {
            CacheDecision(CacheVerdict.FRESH, "ttl 内, age=${human(entry.fetchedAtMs, nowMs)} / 上限 ${human(0, limit)}")
        } else {
            CacheDecision(CacheVerdict.STALE, "已过期, age=${human(entry.fetchedAtMs, nowMs)} / 上限 ${human(0, limit)}")
        }
    }

    /** 人读时长：日志里写 3721000ms 没人算得出来，写 1.0h 就一眼能判。 */
    fun human(fromMs: Long, toMs: Long): String {
        val ms = (toMs - fromMs).coerceAtLeast(0)
        return when {
            ms < 1000 -> "${ms}ms"
            ms < 60_000 -> "%.1fs".format(ms / 1000.0)
            ms < 3_600_000 -> "%.1fm".format(ms / 60_000.0)
            else -> "%.1fh".format(ms / 3_600_000.0)
        }
    }
}

/**
 * 缓存文件名。
 *
 * 分两种寻址方式，因为它们的失效条件不同：
 * - 配置给了 md5：按内容寻址（`md5-<hash>`）。主备两条 CDN 线路指向同一份 jar 时共享一份缓存，
 *   换线路不必重下，这是常态而非特例。
 * - 配置没给 md5：只能按地址寻址（`url-<sha1>`），因为没有别的身份标识。
 *
 * 半成品（.part）则一律按地址，理由见 [ResumePlanner]：字节流必须来自同一个地址才能续。
 */
object JarCacheKeys {

    fun keyOf(url: String, declaredMd5: String): String {
        val md5 = declaredMd5.trim().lowercase()
        if (md5.length == 32 && md5.all { it.isDigit() || it in 'a'..'f' }) return "md5-$md5"
        return "url-" + sha1Hex(url).take(16)
    }

    fun sha1Hex(text: String): String =
        MessageDigest.getInstance("SHA-1").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}

/**
 * meta 文件的编解码。
 *
 * 用 `k=v` 而不是 JSON：这一层要能在 JVM 单测里跑、也不值得为几个字段引序列化依赖。
 * 但**必须**处理值里的换行与反斜杠 —— url 里出现换行的概率是 0，但 spider 字段解析出来的
 * 东西没人能保证干净，一个换行就会让整份 meta 解不出来，缓存于是永远 miss（而且不报错）。
 */
object JarCacheCodec {

    private const val VERSION = "v1"

    fun encode(entry: JarCacheEntry): String = buildString {
        appendLine("version=$VERSION")
        appendLine("url=${esc(entry.url)}")
        appendLine("declaredMd5=${esc(entry.declaredMd5)}")
        appendLine("actualMd5=${esc(entry.actualMd5)}")
        appendLine("fileName=${esc(entry.fileName)}")
        appendLine("size=${entry.size}")
        appendLine("fetchedAtMs=${entry.fetchedAtMs}")
        appendLine("etag=${esc(entry.etag)}")
        appendLine("lastModified=${esc(entry.lastModified)}")
    }

    /** 解析失败一律返回 null（当成没有缓存），绝不让一份坏 meta 把整条链路卡死。 */
    fun decode(text: String): JarCacheEntry? {
        if (text.isBlank()) return null
        val map = HashMap<String, String>()
        text.lineSequence().forEach { line ->
            val idx = line.indexOf('=')
            if (idx > 0) map[line.substring(0, idx).trim()] = unesc(line.substring(idx + 1))
        }
        if (map["version"] != VERSION) return null
        val url = map["url"] ?: return null
        val actualMd5 = map["actualMd5"] ?: return null
        return JarCacheEntry(
            url = url,
            declaredMd5 = map["declaredMd5"].orEmpty(),
            actualMd5 = actualMd5,
            fileName = map["fileName"].orEmpty().ifBlank { "spider.jar" },
            size = map["size"]?.toLongOrNull() ?: 0L,
            fetchedAtMs = map["fetchedAtMs"]?.toLongOrNull() ?: 0L,
            etag = map["etag"].orEmpty(),
            lastModified = map["lastModified"].orEmpty(),
        )
    }

    /**
     * 半成品的元数据（`*.part.meta`）。
     *
     * 与完成态分开编解码，不硬塞进同一个类：半成品没有 md5（内容还没下完），
     * 但有进度与校验器，字段集合根本不同。混在一起会写出「用 0 长度做 md5」这类错逻辑。
     */
    fun encodePartial(p: PartialTransfer): String = buildString {
        appendLine("version=$VERSION")
        appendLine("url=${esc(p.url)}")
        appendLine("declaredMd5=${esc(p.declaredMd5)}")
        appendLine("downloadedBytes=${p.downloadedBytes}")
        appendLine("totalBytes=${p.totalBytes}")
        appendLine("etag=${esc(p.etag)}")
        appendLine("lastModified=${esc(p.lastModified)}")
    }

    fun decodePartial(text: String): PartialTransfer? {
        if (text.isBlank()) return null
        val map = HashMap<String, String>()
        text.lineSequence().forEach { line ->
            val idx = line.indexOf('=')
            if (idx > 0) map[line.substring(0, idx).trim()] = unesc(line.substring(idx + 1))
        }
        if (map["version"] != VERSION) return null
        val url = map["url"] ?: return null
        return PartialTransfer(
            url = url,
            declaredMd5 = map["declaredMd5"].orEmpty(),
            downloadedBytes = map["downloadedBytes"]?.toLongOrNull() ?: return null,
            totalBytes = map["totalBytes"]?.toLongOrNull() ?: -1L,
            etag = map["etag"].orEmpty(),
            lastModified = map["lastModified"].orEmpty(),
        )
    }

    private fun esc(v: String): String =
        v.replace("\\", "\\\\").replace("\r", "\\r").replace("\n", "\\n")

    private fun unesc(v: String): String {
        if (!v.contains('\\')) return v
        val sb = StringBuilder(v.length)
        var i = 0
        while (i < v.length) {
            val c = v[i]
            if (c == '\\' && i + 1 < v.length) {
                when (v[i + 1]) {
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    '\\' -> { sb.append('\\'); i += 2 }
                    else -> { sb.append(c); i++ }
                }
            } else {
                sb.append(c); i++
            }
        }
        return sb.toString()
    }
}
