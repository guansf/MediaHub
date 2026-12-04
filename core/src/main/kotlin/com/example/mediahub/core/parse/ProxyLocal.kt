package com.example.mediahub.core.parse

import com.example.mediahub.core.shim.ShimHttp
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * proxyLocal 本地反代通道的纯策略层。
 *
 * 这一层解决的是 TVBox 生态里一个很具体的问题：爬虫拿到的播放地址常带防盗链
 * （UA / Referer / Cookie 校验），而播放器直接请求会被 403；m3u8 里的分片和
 * key 又多是相对路径，直接交给播放器会拼到错误的 host 上。
 *
 * 生态做法是把地址改写到 App 内的本地 HTTP 服务：
 *
 * ```
 * http://127.0.0.1:<port>/proxy?go=live&type=m3u8&ua=...&referer=...&url=<encoded>
 * ```
 *
 * 本地服务带走 query 里的头去请求真实源，再把 m3u8 里的每一行 URI **继续改写成
 * 反代地址**（否则分片会拼到 127.0.0.1 上）。这里只做字符串与 URL 层面的决策：
 * 参数解析、地址构造、m3u8 改写、目标校验 —— 这些是 JVM 单测能锁死的部分。
 * 真正发请求的是 app 层的回环服务。
 *
 * 为什么要独立成 core：这几段逻辑在 TVBox 里写在一个 340 行的 Java 类里，
 * 没有任何单测，相对路径拼错、key 被当成分片、header 重复都是靠真机踩出来的。
 * 拆到纯 JVM 层后，同一个 playwright 式的演练不必上真机就能验证。
 */
object ProxyLocal {

    /** 一条反代请求。headers 已是合并去重后的结果，key 为标准 header 名。 */
    data class Request(
        val type: String,
        val url: String,
        val headers: Map<String, String>,
    )

    /**
     * 从 `/proxy?...` 的 query 串解析请求，支持两种写法：
     *
     * - 本工程自用：`?go=live&type=m3u8|media|key&url=...`（参数名带语义，便于排查）
     * - catvod/TVBox 生态：`?do=m3u8|media|key&url=...&seg=1`（jar 里写死的就是这个）
     *
     * 必须两种都认：spider jar 的 `playerContent` 返回的地址是它自己拼的，格式改不了；
     * 而直播/分享页解析那几条链路用的是第一种。解析不出 type 或 url 时返回 null。
     */
    @JvmStatic
    fun parseQuery(query: String): Request? {
        if (query.isBlank()) return null
        val params = LinkedHashMap<String, String>()
        for (part in query.split('&')) {
            if (part.isBlank()) continue
            val eq = part.indexOf('=')
            val key = decode(if (eq < 0) part else part.substring(0, eq))
            val value = decode(if (eq < 0) "" else part.substring(eq + 1))
            params[key] = value
        }
        // catvod 用 do 表示「要什么」：m3u8 需要改写字幕/分片，key 与 media(ts) 一律二进制透传
        val catvodDo = params["do"]?.takeIf { it.isNotBlank() }
        if (catvodDo != null) {
            val type = when (catvodDo.lowercase()) {
                "m3u8" -> "m3u8"
                "key" -> "key"
                else -> "media"
            }
            val url = params["url"]?.takeIf { it.isNotBlank() } ?: return null
            return Request(type = type, url = url, headers = headersOf(params))
        }
        if (!params["go"].equals("live", ignoreCase = true)) return null
        val type = params["type"]?.takeIf { it.isNotBlank() } ?: return null
        val url = params["url"]?.takeIf { it.isNotBlank() } ?: return null
        return Request(type = type, url = url, headers = headersOf(params))
    }

    /**
     * query 里既认 TVBox 的短名（ua/referer），也认标准 header 名。
     * 标准名后写，可覆盖短名（大小写不敏感）。
     */
    private fun headersOf(params: Map<String, String>): Map<String, String> {
        val short = linkedMapOf(
            "ua" to "User-Agent",
            "referer" to "Referer",
            "origin" to "Origin",
            "cookie" to "Cookie",
            "range" to "Range",
            "accept" to "Accept",
            "accept-language" to "Accept-Language",
        )
        val headers = LinkedHashMap<String, String>()
        for ((shortKey, header) in short) {
            params[shortKey]?.takeIf { it.isNotBlank() }?.let { headers[header] = it }
        }
        for (header in short.values) {
            params.entries.firstOrNull { it.key.equals(header, ignoreCase = true) }
                ?.value?.takeIf { it.isNotBlank() }?.let { headers[header] = it }
        }
        return headers
    }

    /** 构造反代地址。base 是 `http://127.0.0.1:<port>/proxy`，末尾的 ?/& 会被规整掉。 */
    @JvmStatic
    fun proxyUrl(base: String, type: String, target: String, headers: Map<String, String>): String {
        val cleanBase = base.trim().trimEnd('?', '&')
        require(cleanBase.isNotBlank()) { "反代服务地址为空" }
        val parts = ArrayList<String>()
        parts += "go=live"
        parts += "type=${encode(type)}"
        val hq = headerQuery(headers)
        if (hq.isNotBlank()) parts += hq
        parts += "url=${encode(target)}"
        return "$cleanBase?${parts.joinToString("&")}"
    }

    /**
     * 把请求头编进 query。顺序固定，且同名只写一次 —— TVBox 原实现用
     * `sb.indexOf("&ua=")` 防重复，这里用收集集合判断，语义相同但不会因为
     * 大小写或位置差异漏掉。
     */
    @JvmStatic
    fun headerQuery(headers: Map<String, String>): String {
        // 先归一化大小写（后写覆盖），否则调用方传了 user-agent 与 User-Agent 两份时
        // 会取到先写的那个，和 mergeHeaders 的语义打架
        val normalized = mergeHeaders(headers)
        val out = ArrayList<String>()
        for ((short, standard) in HEADER_NAMES) {
            if (out.any { it.startsWith("$short=") }) continue
            val value = normalized.entries.firstOrNull { it.key.equals(standard, ignoreCase = true) }?.value
            if (!value.isNullOrBlank()) out += "$short=${encode(value)}"
        }
        return out.joinToString("&")
    }

    /** 目标类型判定只按 URL 形态；key 必须由调用方在 EXT-X-KEY 的上下文里指定。 */
    @JvmStatic
    fun detectType(url: String): String {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return if (path.endsWith(".m3u8") || path.endsWith(".m3u")) "m3u8" else "media"
    }

    /**
     * 改写 m3u8：普通分片行、`#EXT-X-STREAM-INF` 的下一行、`URI="..."` 属性都要改。
     *
     * 关键约束（每一条都对应真实踩过的坑）：
     * - `#EXT-X-KEY` / `#EXT-X-SESSION-KEY` 的 URI 必须标成 `key`，标成分片会让播放器
     *   拿解密密钥当视频流，表现为「能解析但播不出来」；
     * - `#EXT-X-STREAM-INF` 的下一行是多码率子清单，要标成 `m3u8` 继续递归改写；
     * - `data:` / `blob:` 是内联数据，改写后反而取不到，原样放行；
     * - 开头的 UTF-8 BOM 会让第一行 `#EXTM3U` 匹配失败，必须去掉。
     */
    @JvmStatic
    fun rewriteM3u8(content: String, baseUrl: String, proxyBase: String, headers: Map<String, String>): String {
        val text = content.removePrefix("\ufeff")
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val out = StringBuilder()
        var nextIsVariant = false
        for (line in lines) {
            val item = line.trim()
            when {
                item.isEmpty() -> out.append(line).append('\n')
                item.startsWith("#") -> {
                    out.append(rewriteUriAttrs(line, baseUrl, proxyBase, headers)).append('\n')
                    nextIsVariant = item.startsWith("#EXT-X-STREAM-INF")
                }
                else -> {
                    val type = if (nextIsVariant) "m3u8" else detectType(item)
                    out.append(joinProxy(baseUrl, item, type, proxyBase, headers)).append('\n')
                    nextIsVariant = false
                }
            }
        }
        return out.toString()
    }

    /** 改写 `#EXT-X-KEY URI="..."` / `#EXT-X-MAP URI="..."` / I-FRAME 的 URI 属性。 */
    private fun rewriteUriAttrs(line: String, base: String, proxyBase: String, headers: Map<String, String>): String {
        val matcher = URI_ATTR.matcher(line)
        val buffer = StringBuffer()
        while (matcher.find()) {
            val raw = matcher.group(1) ?: continue
            val upper = line.uppercase()
            val type = when {
                upper.startsWith("#EXT-X-KEY") || upper.startsWith("#EXT-X-SESSION-KEY") -> "key"
                detectType(raw) == "m3u8" || upper.startsWith("#EXT-X-I-FRAME-STREAM-INF") -> "m3u8"
                else -> "media"
            }
            val replacement = "URI=\"" + joinProxy(base, raw, type, proxyBase, headers) + "\""
            matcher.appendReplacement(buffer, java.util.regex.Matcher.quoteReplacement(replacement))
        }
        matcher.appendTail(buffer)
        return buffer.toString()
    }

    /** 把一个 URI 引用解析成绝对地址并改写成反代地址。 */
    @JvmStatic
    fun joinProxy(base: String, ref: String, type: String, proxyBase: String, headers: Map<String, String>): String {
        val trimmed = ref.trim()
        if (trimmed.isEmpty()) return trimmed
        if (trimmed.startsWith("data:", ignoreCase = true) || trimmed.startsWith("blob:", ignoreCase = true)) {
            return trimmed
        }
        val absolute = resolve(base, trimmed)
        return proxyUrl(proxyBase, type, validateTarget(absolute), headers)
    }

    /**
     * 相对地址解析，对齐 TVBox 的四种形态：
     * 绝对 URL / `//host/path`（协议相对）/ `://host/path`（省略协议名）/ 常规相对路径。
     * URI 构造函数对空格等非法字符会抛异常，失败时退回字符级拼接，不让一条脏数据
     * 毁掉整个 m3u8。
     */
    @JvmStatic
    fun resolve(base: String, ref: String): String {
        val t = ref.trim()
        if (t.startsWith("http://", ignoreCase = true) || t.startsWith("https://", ignoreCase = true)) return t
        if (t.startsWith("data:", ignoreCase = true) || t.startsWith("blob:", ignoreCase = true)) return t
        val baseUri = runCatching { URI(base.trim()) }.getOrNull()
        val scheme = baseUri?.scheme ?: "https"
        if (t.startsWith("://")) return scheme + t
        if (t.startsWith("//")) return "$scheme:$t"
        return try {
            baseUri?.resolve(URI(t))?.toString() ?: fallbackJoin(base, t)
        } catch (_: Exception) {
            fallbackJoin(base, t)
        }
    }

    private fun fallbackJoin(base: String, ref: String): String {
        if (ref.startsWith("/")) {
            val schemeEnd = base.indexOf("://")
            if (schemeEnd < 0) return ref
            return base.substring(0, schemeEnd + 3) + base.substring(schemeEnd + 3).substringBefore('/') + ref
        }
        return base.trimEnd('/') + "/" + ref
    }

    /**
     * 目标校验：反代服务会按 query 里的 url 去发请求，必须掐死非 http(s) 协议，
     * 否则 `file:///...` 或 `data:` 会变成读本地文件的通道。只监听回环地址不能替代
     * 这一层 —— 同机其它 App 也能访问回环端口。
     */
    @JvmStatic
    fun validateTarget(url: String): String {
        val t = url.trim()
        val schemeEnd = t.indexOf("://")
        if (schemeEnd <= 0) throw IllegalArgumentException("反代目标缺少协议：$t")
        val scheme = t.substring(0, schemeEnd).lowercase()
        if (scheme != "http" && scheme != "https") {
            throw IllegalArgumentException("反代目标协议 $scheme 不被允许（只放行 http/https）")
        }
        val host = t.substring(schemeEnd + 3).substringBefore('/').substringBefore('?').substringBefore('#')
        if (host.isBlank()) throw IllegalArgumentException("反代目标缺少域名：$t")
        return t
    }

    /** 合并头：调用方传入的短名/标准名先归一化，再交给统一的合并策略。 */
    @JvmStatic
    fun mergeHeaders(vararg sources: Map<String, String>?): Map<String, String> =
        ShimHttp.mergeHeaders(*sources)

    private fun encode(s: String): String = URLEncoder.encode(s, "UTF-8")
    private fun decode(s: String): String = try {
        URLDecoder.decode(s, "UTF-8")
    } catch (_: Exception) {
        s
    }

    private val HEADER_NAMES = listOf(
        "ua" to "User-Agent",
        "referer" to "Referer",
        "origin" to "Origin",
        "cookie" to "Cookie",
        "range" to "Range",
        "accept" to "Accept",
        "accept-language" to "Accept-Language",
    )
    private val URI_ATTR = java.util.regex.Pattern.compile("URI=\"([^\"]+)\"")
}
