package com.example.mediahub.core.dynamic

import java.io.IOException

/**
 * 下载失败的原因分类。
 *
 * 分类的意义不是「好看」，而是决定**下一步做什么**：能不能重试、重试要不要换 offset、
 * 要不要把已下载的字节作废。这四件事混在一起做，结果就是「下载偶尔成功偶尔失败」这种
 * 最难查的缺陷 —— 用户只看到片单时有时无。
 */
enum class TransferFailKind(val label: String) {
    /** 连不上、DNS 失败、tls 握手失败、连接被重置。换一次机会通常就好。 */
    NETWORK("网络"),

    /** 读超时 / 连接超时。弱网下最常见，重试收益最大。 */
    TIMEOUT("超时"),

    /** 5xx。CDN 边缘节点偶发，退避后重试常命中健康节点。 */
    SERVER("服务端错误"),

    /** 4xx。地址错了或没权限，重试一百次也一样，必须立刻停。 */
    CLIENT("请求被拒"),

    /** 响应体为空（常是 CDN 返回 0 字节或代理吞了包）。 */
    EMPTY("空内容"),

    /** md5 / 结构校验不过。**能重试，但必须从头下**：续传只会把坏字节拼进好字节里。 */
    INTEGRITY("完整性校验"),

    UNKNOWN("未知"),
    ;

    /**
     * 能不能重试。
     *
     * [UNKNOWN] 也算可重试，这一条是刻意的：jar 下发过程中真正致命的是 4xx（地址/权限错）
     * 与内容校验不通过，而「认不出来的异常」绝大多数是链路抖动（TLS 重协商、代理掐连接、
     * 服务端 RST）。把它判成不可重试，会让一次偶发失败直接变成「这个源废了」。
     */
    val retryable: Boolean
        get() = this != CLIENT

    /** 重试前必须丢弃已下载的字节（只有内容本身不可信时才这样）。 */
    val requiresRestart: Boolean
        get() = this == INTEGRITY
}

/** 一次下载失败的完整描述。带 httpCode 是因为日志里「HTTP 503」和「超时」的排查路径完全不同。 */
data class TransferFailure(
    val kind: TransferFailKind,
    val message: String,
    val httpCode: Int? = null,
) {
    fun describe(): String = if (httpCode != null) "${kind.label}(HTTP $httpCode) $message" else "${kind.label} $message"
}

object TransferFailures {

    /**
     * 归类。
     *
     * 408 / 429 虽然也在 4xx 里，但它们是「暂时别来」，与 403 / 404 的「别来了」完全不同，
     * 所以按可重试处理 —— 这一条在真实 CDN 上差别很大（限流时退避一下就能过）。
     */
    fun classify(httpCode: Int?, throwable: Throwable? = null): TransferFailure {
        if (httpCode != null) {
            when {
                httpCode == 408 || httpCode == 429 ->
                    return TransferFailure(TransferFailKind.TIMEOUT, "限流/请求超时", httpCode)
                httpCode in 400..499 ->
                    return TransferFailure(TransferFailKind.CLIENT, "HTTP $httpCode", httpCode)
                httpCode in 500..599 ->
                    return TransferFailure(TransferFailKind.SERVER, "HTTP $httpCode", httpCode)
                httpCode == 204 ->
                    return TransferFailure(TransferFailKind.EMPTY, "HTTP 204 无内容", httpCode)
                httpCode !in 200..299 ->
                    return TransferFailure(TransferFailKind.UNKNOWN, "HTTP $httpCode", httpCode)
            }
        }
        val t = throwable
        val text = (t?.message.orEmpty() + " " + (t?.javaClass?.simpleName ?: "")).lowercase()
        return when {
            t is java.net.SocketTimeoutException || "timeout" in text || "timed out" in text ->
                TransferFailure(TransferFailKind.TIMEOUT, t?.message.orEmpty(), httpCode)
            t is java.net.UnknownHostException || "unknownhost" in text || "unable to resolve" in text ->
                TransferFailure(TransferFailKind.NETWORK, t?.message.orEmpty(), httpCode)
            t is java.net.ConnectException || "connection reset" in text || "broken pipe" in text ||
                // 连不上：Android 的 HttpURLConnection 抛的是 ConnectException，
                // 但平台层包一层之后类型信息就没了，只剩 "Failed to connect to ..." 这句文案
                "failed to connect" in text || "connection refused" in text || "econnrefused" in text ||
                // 截断的响应体：服务端在 Content-Length 之前关掉了连接。
                // HttpURLConnection 报的是 "unexpected end of stream"，只匹配 "eof" 抓不到它 ——
                // 这个疏忽会让「断流」被判成不可重试，断点续传于是永远轮不到
                "end of stream" in text || "unexpected end" in text || "eof" in text ||
                "premature" in text || "stream closed" in text || "connection closed" in text ||
                "connection shut" in text ->
                TransferFailure(TransferFailKind.NETWORK, t?.message.orEmpty(), httpCode)
            t is IOException ->
                TransferFailure(TransferFailKind.NETWORK, t?.message.orEmpty(), httpCode)
            else -> TransferFailure(TransferFailKind.UNKNOWN, t?.message.orEmpty(), httpCode)
        }
    }
}

/**
 * 重试策略：指数退避 + 上限 + 抖动。
 *
 * 三点讲究：
 * - **指数退避**：第一次失败立刻重试基本必然再失败（对端刚挂），等一会儿成功率高得多。
 * - **上限**：弱网下第 4 次放弃，让用户看到失败，而不是转圈半分钟。
 * - **抖动**：多站点共用同一个 CDN 时，固定等待会让所有客户端在同一秒回头敲门，
 *   本来只宕了一秒的节点会被打成真的宕机。
 */
data class RetryPolicy(
    val maxAttempts: Int = 3,
    val baseDelayMs: Long = 700,
    val maxDelayMs: Long = 6_000,
    val jitterRatio: Double = 0.25,
) {
    /** 第 [attempt] 次尝试之前该等多久（attempt 从 2 开始有意义）。 */
    fun delayBefore(attempt: Int, random: Double = Math.random()): Long {
        if (attempt <= 1) return 0
        val exp = (attempt - 2).coerceIn(0, 16)
        val raw = (baseDelayMs * (1L shl exp)).coerceAtMost(maxDelayMs)
        val jitter = (raw * jitterRatio.coerceIn(0.0, 1.0) * random.coerceIn(0.0, 1.0)).toLong()
        return (raw + jitter).coerceAtMost(maxDelayMs)
    }

    fun shouldRetry(attempt: Int, kind: TransferFailKind): Boolean =
        attempt < maxAttempts && kind.retryable

    fun describe(): String = "最多 ${maxAttempts} 次, 退避 ${baseDelayMs}ms 起, 上限 ${maxDelayMs}ms"
}

/** `Content-Range: bytes 1200-3451/3452` 的解析结果。 */
data class ContentRange(val start: Long, val end: Long, val total: Long) {
    companion object {
        /** 允许 `bytes a-b/c`（c 也可以为 `*`）。格式不对返回 null，绝不返回猜出来的数字。 */
        fun parse(raw: String?): ContentRange? {
            val v = raw?.trim().orEmpty()
            if (!v.startsWith("bytes", ignoreCase = true)) return null
            val body = v.substringAfter(' ', "").trim().ifEmpty { return null }
            val rangePart = body.substringBefore('/').trim()
            if (rangePart == "*" || rangePart.isEmpty()) return null
            val total = body.substringAfter('/', "").trim().let { t ->
                if (t == "*" || t.isEmpty()) -1L else t.toLongOrNull() ?: return null
            }
            val a = rangePart.substringBefore('-').trim().toLongOrNull() ?: return null
            val b = rangePart.substringAfter('-', "").trim().toLongOrNull() ?: return null
            if (a < 0 || b < a) return null
            return ContentRange(a, b, total)
        }
    }
}

/** 半成品的落盘记录（`*.part.meta`）。续传全部依据它。 */
data class PartialTransfer(
    /** 这份字节流来自哪个地址。换了地址就不能续 —— 两个 CDN 的字节不是同一份。 */
    val url: String,
    /** 当时配置声明的 md5。配置换了版本就不能续，否则拼出「前半旧 + 后半新」的废文件。 */
    val declaredMd5: String,
    val downloadedBytes: Long,
    /** 服务端声明的总长，-1 表示未知。 */
    val totalBytes: Long = -1,
    val etag: String = "",
    val lastModified: String = "",
)

/** 续传决策：从哪个偏移开始、带什么校验器。 */
data class ResumePlan(
    val offset: Long,
    /** `If-Range` 的值。服务端内容变了会因此返回 200 全量而不是 206，我们据此丢弃半成品。 */
    val ifRange: String,
    val reason: String,
) {
    val isRestart: Boolean get() = offset <= 0L
    val reusedBytes: Long get() = offset
}

/**
 * 断点续传的规划。
 *
 * 这里有一处**必须写清楚、否则一定出问题**的细节：续传的判据不能只有「本地有半成品」。
 * 服务端的文件可能在两次请求之间被换掉了（TVBox 生态里 jar 换版本就是常态），
 * 如果直接把新响应的后半段接在旧半成品后面，得到的是「前半旧 + 后半新」的拼接文件 ——
 * md5 必然不对，而且现象是偶发的校验失败，极难定位。
 *
 * 所以两道锁：
 * 1. 请求带 `If-Range`（用 ETag 优先，退化为 Last-Modified）。服务端换了文件会老老实实回 200。
 * 2. 回来以后再用 [validateResponse] 核一次 `Content-Range` 起点是否等于本地字节数。
 */
object ResumePlanner {

    /** 本地没有可用半成品时的最小规划。 */
    fun restart(reason: String): ResumePlan = ResumePlan(0L, "", reason)

    fun plan(
        partial: PartialTransfer?,
        url: String,
        declaredMd5: String,
        serverEtag: String = "",
        serverLastModified: String = "",
    ): ResumePlan {
        if (partial == null) return restart("无半成品")
        if (partial.downloadedBytes <= 0L) return restart("半成品为空")

        // md5 不一致（包括一边为空）必须从头下：拿不到「这是同一份字节」的证据
        val md5Same = partial.declaredMd5.equals(declaredMd5, ignoreCase = true)
        if (!md5Same) {
            return restart(
                "配置 md5 变了（半成品=${partial.declaredMd5.ifBlank { "无" }.take(8)} " +
                    "配置=${declaredMd5.ifBlank { "无" }.take(8)}）",
            )
        }

        // 地址变了这件事本身不构成拒绝理由 —— 只要 md5 一致。
        // 理由很实际：主备 CDN 是同一份 jar 的两个地址，进程重启后回环端口也会变，
        // 此时按地址把半成品作废等于白续。真正防「新旧内容拼接」的是下面两道锁：
        // 请求带 If-Range，回来再核 Content-Range 起点；内容一变服务端回 200，validateResponse 会拒绝。
        // 只有在「没有 md5 可核对」时，地址才是唯一身份，这时才必须拒绝。
        val crossUrl = !partial.url.equals(url, ignoreCase = true)
        if (crossUrl && declaredMd5.isBlank()) {
            return restart("地址变了且无 md5 可核对（半成品来自 ${partial.url.takeLast(32)}）")
        }
        if (partial.totalBytes > 0 && partial.downloadedBytes >= partial.totalBytes) {
            // 已经下满了却没校验通过：内容不可信，重头下
            return restart("半成品已达总长 ${partial.totalBytes}B 但未完成校验")
        }
        if (serverEtag.isNotBlank() && partial.etag.isNotBlank() &&
            !serverEtag.equals(partial.etag, ignoreCase = true)
        ) {
            return restart("服务端 ETag 变了（${partial.etag.take(12)} -> ${serverEtag.take(12)}）")
        }
        if (serverLastModified.isNotBlank() && partial.lastModified.isNotBlank() &&
            serverLastModified != partial.lastModified
        ) {
            return restart("服务端 Last-Modified 变了")
        }

        val validator = partial.etag.ifBlank { partial.lastModified }
        return ResumePlan(
            offset = partial.downloadedBytes,
            ifRange = validator,
            reason = "续传自 ${partial.downloadedBytes}B" +
                (if (partial.totalBytes > 0) "/${partial.totalBytes}B" else "") +
                (if (crossUrl) " [跨地址续传，md5 一致]" else "") +
                (if (validator.isNotBlank()) " ifRange=${validator.take(16)}" else "（服务端未给校验器）"),
        )
    }

    /**
     * 校验一次响应能不能接到半成品后面。
     *
     * 返回 null 表示「能接」，返回字符串表示「不能接，原因如下，请丢弃半成品重来」。
     * 三种情况必须拒绝：
     * - 请求了 offset 却拿到 200：服务端不支持 Range 或文件换了，body 是全量而非追加段。
     * - 206 但 `Content-Range` 起点对不上：中间有代理改写了范围，接上去就是错位。
     * - 206 但 `Content-Range` 缺失：没有可信的位置信息，宁可从零开始。
     */
    fun validateResponse(plan: ResumePlan, httpCode: Int, contentRange: ContentRange?): String? {
        if (plan.offset <= 0L) return null
        if (httpCode == 200) return "服务端返回 200 全量而非 206 分段"
        if (httpCode != 206) return "续传期望 206，实际 $httpCode"
        if (contentRange == null) return "206 响应缺少可解析的 Content-Range"
        if (contentRange.start != plan.offset) {
            return "Content-Range 起点 ${contentRange.start}B 与本地 ${plan.offset}B 不一致"
        }
        return null
    }
}
