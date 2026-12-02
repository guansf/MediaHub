package com.example.mediahub.core.shim

/**
 * okhttp3 垫片的纯策略层。真正发请求的是 app 层的 AndroidHttp，
 * 这里只做「请求是否合法、头怎么合并、超时怎么换算」—— 这些才是容易出错且
 * 能在 JVM 单测里锁死的部分。
 */
object ShimHttp {

    @JvmStatic
    fun validateUrl(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) throw IllegalArgumentException("请求地址为空")
        val schemeEnd = trimmed.indexOf("://")
        if (schemeEnd <= 0) throw IllegalArgumentException("请求地址缺少协议：$trimmed")
        val scheme = trimmed.substring(0, schemeEnd).lowercase()
        if (scheme != "http" && scheme != "https") {
            throw IllegalArgumentException("不支持的协议 $scheme（垫片只放行 http/https）")
        }
        val host = trimmed.substring(schemeEnd + 3).substringBefore('/').substringBefore('?')
        if (host.isEmpty()) throw IllegalArgumentException("请求地址缺少域名：$trimmed")
        return trimmed
    }

    /** 头名大小写不敏感，后写的覆盖先写的；值保留原样（Referer 大小写敏感的情况很常见）。 */
    @JvmStatic
    fun mergeHeaders(vararg sources: Map<String, String>?): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (source in sources) {
            if (source == null) continue
            for ((k, v) in source) {
                val existing = out.keys.firstOrNull { it.equals(k, ignoreCase = true) }
                if (existing != null) out.remove(existing)
                out[k] = v
            }
        }
        return out
    }

    /**
     * okhttp 的 `timeout(long, TimeUnit)` 换算成毫秒并夹到合理区间。
     * 不夹的话调用方传 `TimeUnit.DAYS` 会算出 8.64e7 ms，
     * HttpURLConnection 直接溢出成负数，表现为「连接立刻失败」。
     */
    @JvmStatic
    fun timeoutMs(value: Long, unit: String): Int {
        val factor = when (unit.trim().uppercase()) {
            "NANOSECONDS" -> 1e-6
            "MICROSECONDS" -> 1e-3
            "MILLISECONDS" -> 1.0
            "SECONDS" -> 1000.0
            "MINUTES" -> 60_000.0
            "HOURS" -> 3_600_000.0
            "DAYS" -> 86_400_000.0
            else -> 1.0
        }
        val raw = value * factor
        if (raw <= 0) return 15_000
        return raw.toLong().coerceIn(1L, 120_000L).toInt()
    }

    @JvmStatic
    fun describe(code: Int, bodyBytes: Int): String =
        "HTTP $code ${if (code in 200..299) "ok" else "error"} body=${bodyBytes}B"
}
