package com.example.mediahub.core.parse

import com.example.mediahub.core.model.PlayerContent
import com.example.mediahub.core.net.HttpGet

/**
 * 分享页解析器：从「播放地址其实是个网页」的页面 HTML 里直接抠出视频直链。
 *
 * 真实采集站的一条典型线路是 `https://host/share/<hash>`，`vod_play_server=no`、
 * `playerContent.parse=0`，既不含 VIP 标识也不是视频后缀。按 TVBox 的规则它会被
 * 当成直链交给播放器，结果是拿 HTML 当视频播。而这个页面的 HTML 里明文嵌着：
 *
 *   const url = "/20261117/45775_c29b6bce/index.m3u8?sign=...";
 *
 * 这条地址既不会作为独立网络请求发出（shouldInterceptRequest 抓不到），也不在
 * `playerSrc` / `window.player` 这些常见全局变量里（JS 注入也扫不到）。所以走
 * HTTP GET 页面源码 + 字面量提取，比 WebView 嗅探更直接、更省资源。
 *
 * 判据刻意保守：只接受明确是「页面形态」的 URL，避免抢走真正的直链和普通 VIP
 * 解析接口。提取到的候选统一过 [SniffRules] 校验与相对地址补齐。
 */
class SharePageParseResolver(
    private val http: HttpGet,
    override val name: String = "分享页解析",
    private val vipFlags: Set<String> = setOf("VIP"),
) : ParseResolver {

    override val mode: ParseMode = ParseMode.SHARE_PAGE

    /**
     * 只接手「看起来是网页」的地址：http(s) 且路径不像视频直链。
     * 真正的 .m3u8/.mp4 直链必须放行给 DIRECT，带 VIP 标识的仍交给解析接口优先。
     */
    override fun canHandle(content: PlayerContent, flag: String): Boolean {
        val url = content.url.trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) return false
        if (SniffRules.isVideoUrl(url)) return false
        return isSharePageShape(url)
    }

    override fun resolve(content: PlayerContent, flag: String): ParseResult {
        val pageUrl = content.url.trim()
        val html = try {
            http.get(pageUrl, content.headers)
        } catch (e: Exception) {
            throw IllegalStateException("分享页 GET 失败: ${e.message}", e)
        }
        if (html.isBlank()) throw IllegalStateException("分享页返回空内容: $pageUrl")

        val candidates = SharePageRules.extract(html)
        if (candidates.isEmpty()) {
            throw IllegalStateException("分享页未发现视频地址: $pageUrl html=${html.take(120)}")
        }
        // 相对地址以页面最终 URL 为 base；候选已按可信度排序，取第一个能过的
        val best = candidates
            .map { SniffRules.resolve(pageUrl, it) }
            .firstOrNull { SniffRules.isVideoUrl(it) }
            ?: throw IllegalStateException("分享页候选均非视频地址: $pageUrl")

        val headers = LinkedHashMap(content.headers)
        if (headers.keys.none { it.equals("Referer", ignoreCase = true) }) {
            headers["Referer"] = pageUrl
        }
        if (headers.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
            headers["User-Agent"] = SniffRules.DEFAULT_UA
        }
        return ParseResult(url = best, headers = headers, mode = mode, via = name)
    }

    companion object {
        /**
         * 页面形态特征：命中任一即认为值得 GET 源码试试。
         * - /share/ 路径（真实采集站的分享页）
         * - 常见播放器页面后缀或查询形态
         * - 纯 hash 结尾的路径
         */
        fun isSharePageShape(url: String): Boolean {
            val lower = url.lowercase()
            val path = lower.substringBefore("?").substringBefore("#")
            if (path.contains("/share/")) return true
            if (path.endsWith(".html") || path.endsWith(".htm") || path.endsWith(".php")) return true
            if (path.endsWith("/")) return true
            // 末段是 16~64 位十六进制 hash（分享页常见形态 /share/<hash>）
            val last = path.substringAfterLast("/")
            if (last.length in 16..64 && last.all { it.isDigit() || it in 'a'..'f' }) return true
            return false
        }
    }
}

/**
 * 从 HTML 源码提取视频地址的纯规则层，可 JVM 单测。
 *
 * 匹配顺序按可信度：JS 变量字面量（真实站主路径）→ <video>/<source> 标签 → 通用 URL 扫描。
 * 每条候选都要过 [SharePageRules.looksLikeVideo] 才收，避免把页面里的图片、接口地址
 * 或注释误当成视频。
 */
object SharePageRules {

    /** JS 里给播放地址赋值的常见写法：`const url = "..."`, `player.src="..."`, `window.playUrl='...'`。 */
    private val JS_ASSIGN = Regex(
        """(?:const|let|var)\s+(?:url|playUrl|videoUrl|m3u8)\s*=\s*["']([^"']+)["']""" +
            """|(?:(?:player|video|jwplayer)\s*\.\s*src\s*=\s*["']([^"']+)["'])""" +
            """|window\s*\.\s*(?:playerSrc|videoUrl|playUrl)\s*=\s*["']([^"']+)["']""",
        RegexOption.IGNORE_CASE,
    )

    /** 标签属性：`<video src="...">` / `<source src="...">`。 */
    private val TAG_SRC = Regex(
        """<(?:video|source)\b[^>]*\bsrc\s*=\s*["']([^"']+)["']""",
        RegexOption.IGNORE_CASE,
    )

    /** 兜底扫描：页面里出现的完整 http(s) 视频 URL。 */
    private val ANY_VIDEO_URL = Regex(
        """https?://[^\s"'<>\\]+?\.(?:m3u8|mp4|flv|ts)(?:\?[^\s"'<>\\]*)?""",
        RegexOption.IGNORE_CASE,
    )

    fun extract(html: String): List<String> {
        val out = LinkedHashSet<String>()
        JS_ASSIGN.findAll(html).forEach { m ->
            (1..3).mapNotNull { m.groupValues.getOrNull(it) }.firstOrNull { it.isNotBlank() }
                ?.let { out.add(it) }
        }
        TAG_SRC.findAll(html).forEach { m -> out.add(m.groupValues[1]) }
        ANY_VIDEO_URL.findAll(html).forEach { m -> out.add(m.value) }
        // 关键过滤：JS 里 `var url = '/api/search'` 这类赋值很常见，
        // 不过视频后缀就当候选会让解析拿到接口地址而不是视频。
        return out.filter { looksLikeVideo(it) }
    }

    /** 粗判据：URL 或相对路径带视频后缀（含 query），交给 SniffRules 做最终校验。 */
    fun looksLikeVideo(candidate: String): Boolean {
        val path = candidate.trim().lowercase().substringBefore("?").substringBefore("#")
        return listOf("m3u8", "mp4", "flv", "ts").any { path.endsWith(".$it") }
    }
}
