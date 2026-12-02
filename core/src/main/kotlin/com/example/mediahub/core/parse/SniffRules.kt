package com.example.mediahub.core.parse

import java.net.URI

/**
 * WebView 嗅探的纯规则层（可 JVM 单测，不依赖 android.webkit）。
 *
 * 对齐 TVBox 的真正做法：PlayFragment 把 parse 返回的网页交给 WebView 加载，
 * 在 shouldInterceptRequest 里对每个子资源 URL 调 checkVideoFormat，命中视频格式即停。
 * 判据来源是 DefaultConfig.snifferMatch（视频后缀 / 若干特殊模式）加上
 * checkIsVideoFormat 的两个前置排除（url=http 中转、.html 页面）。
 *
 * 这里把判据抽成纯函数，平台层只负责「拿到 WebView 请求过的 URL 列表」，
 * 是否算视频、选哪条、头怎么合并，全在这一层决定 —— 于是能离线单测，
 * 而不是像 TVBox 那样只能在真机上看日志碰运气。
 */
object SniffRules {

    /** 无 UA 时给一个通用桌面 UA：很多站点的 m3u8 只对非移动 UA 放行。 */
    const val DEFAULT_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    /** 视频后缀，取 TVBox snifferMatch 的并集并补上常见 ts/webm。 */
    private val VIDEO_EXTS = listOf(
        "m3u8", "mp4", "flv", "avi", "mkv", "rmvb", "rm", "wmv", "mpg", "mpeg",
        "m4v", "m4a", "mp3", "aac", "mpd", "ts", "webm", "mov",
    )

    /** 静态资源后缀：命中即排除，避免把 js/css/图片当视频（WebView 会加载大量这类请求）。 */
    private val STATIC_EXTS = listOf(
        "js", "css", "png", "jpg", "jpeg", "gif", "webp", "bmp", "ico", "svg",
        "woff", "woff2", "ttf", "eot", "map", "json",
    )

    /** 广告 / 统计域名（对齐 AdBlocker 的意图，收敛成可枚举的纯域名表）。 */
    private val AD_HOSTS = listOf(
        "google-analytics.com", "googletagmanager.com", "doubleclick.net",
        "googlesyndication.com", "googleadservices.com", "admob.com",
        "facebook.net", "connect.facebook.net", "scorecardresearch.com",
        "quantserve.com", "cnzz.com", "umeng.com", "baidu.com/hm.gif",
        "hm.baidu.com", "51.la", "algolia.com", "hotjar.com",
    )

    /** TVBox DefaultConfig.snifferMatch 里几个非后缀的特殊放行模式。 */
    private val SPECIAL_PATTERNS = listOf(
        "/m3u8?pt=m3u8",
        "video/tos",
        "default.ixigua.com/",
        "dycdn-tos.pstatp",
        "/player/m3u8play.php?url=",
        "/playlist/m3u8/?vid=",
        "type=m3u8&",
        "/download.aspx?",
        "/api/up_api.php?",
        ".66yk.cn/",
        "netease.com/file/",
    )

    /**
     * 判断一条 WebView 请求过的 URL 是否是可播视频地址。
     *
     * 顺序很关键：先排除中转页 / 静态资源 / 广告，再看后缀或特殊模式。
     * 反过来的话 `https://site/player.html?url=http://cdn/x.m3u8` 这种
     * 「解析中转页」会因为结尾的 .m3u8 被误判成视频，播出来必然是网页。
     */
    fun isVideoUrl(url: String): Boolean {
        val lower = url.trim().lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        // 解析中转页：真实地址以明文形式躺在 query 里（player.html?url=http://...）。
        // 只排除明文 url=http(s):// —— 编码形式 url=https%3A%2F%2F 是真实播放地址
        // 的合法 query（如 m3u8play.php?url=），不能被这条规则误杀。
        if ("url=http://" in lower || "url=https://" in lower) return false
        if (isStatic(lower)) return false
        if (isAd(url)) return false

        // 去掉 query / fragment 后看路径后缀，这是最可靠的直链判据
        val path = lower.substringBefore("?").substringBefore("#")
        if (VIDEO_EXTS.any { path.endsWith(".$it") }) return true
        // 兼容 *.m3u8?token=... 这类「后缀后紧跟 query」的写法（path 已去 query，上面已覆盖）
        if (SPECIAL_PATTERNS.any { it in lower }) return true
        return false
    }

    /** 静态资源：用路径段判，避免 query 里出现 .js 就把视频误杀。 */
    private fun isStatic(lower: String): Boolean {
        val path = lower.substringBefore("?").substringBefore("#")
        return STATIC_EXTS.any { path.endsWith(".$it") } || path.endsWith("/favicon.ico")
    }

    /** 广告 / 统计域名。大小写不敏感，子串匹配覆盖 m.baidu.com/hm.gif 这类路径。 */
    fun isAd(url: String): Boolean {
        val lower = url.lowercase()
        return AD_HOSTS.any { it in lower }
    }

    /**
     * 相对地址解析：WebView 页面里 <video src="/live/x.m3u8"> 很常见，
     * DOM 抓到的 src 往往是相对路径，必须补齐 host 才能交给播放器。
     */
    fun resolve(base: String, ref: String): String {
        val r = ref.trim()
        if (r.isEmpty()) return base
        if (r.startsWith("http://") || r.startsWith("https://")) return r
        if (base.isEmpty()) return r
        return runCatching { URI(base).resolve(r).toString() }.getOrDefault(r)
    }

    /**
     * 嗅探候选取优。
     *
     * 过滤掉非视频 / 广告后按分数降序：
     * - HLS(.m3u8) 优先于 mp4（同一页面里 m3u8 通常是主源）
     * - 明确视频后缀优先于仅靠特殊模式命中的
     * - shouldInterceptRequest 抓到的（真实网络请求）优先于 JS 从 DOM 读的（可能失效）
     * - 带请求头的优先（能带 Referer 才能播）
     */
    fun pickBest(hits: List<SniffHit>, pageUrl: String = ""): SniffHit? =
        hits.asSequence()
            .map { hit -> hit.copy(url = resolve(pageUrl, hit.url)) }
            .filter { isVideoUrl(it.url) }
            .sortedByDescending { score(it) }
            .firstOrNull()

    private fun score(hit: SniffHit): Int {
        val lower = hit.url.lowercase()
        val path = lower.substringBefore("?").substringBefore("#")
        var s = 0
        if (path.endsWith(".m3u8") || "m3u8" in lower) s += 40
        else if (VIDEO_EXTS.any { path.endsWith(".$it") }) s += 30
        else s += 20 // 仅靠特殊模式命中
        if (hit.from == SniffSource.INTERCEPT) s += 8
        if (hit.headers.isNotEmpty()) s += 4
        if (hit.mime.contains("video") || hit.mime.contains("mpegurl")) s += 2
        return s
    }

    /**
     * 合并请求头：待解析内容自带的头 + WebView 嗅探到的头 + Cookie。
     *
     * 平台层的头优先于内容自带的（更接近真实播放器请求），
     * Cookie 单独从 CookieManager 取，补齐到没有 Cookie 的一侧。
     */
    fun mergeHeaders(
        base: Map<String, String>,
        hit: SniffHit,
        cookie: String = "",
    ): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        // 先按大小写不敏感归一：避免 "user-agent" 与 "User-Agent" 并存
        fun putNormalized(key: String, value: String) {
            if (value.isBlank()) return
            out.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.let { out.remove(it.key) }
            out[key] = value
        }
        base.forEach { (k, v) -> putNormalized(k, v) }
        hit.headers.forEach { (k, v) -> putNormalized(k, v) }
        if (cookie.isNotBlank()) putNormalized("Cookie", cookie)
        if (out.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
            out["User-Agent"] = DEFAULT_UA
        }
        return out
    }
}

/** 嗅探命中来自哪条通道。intercept 是网络请求拦截，其余是 JS 从 DOM 读到的。 */
enum class SniffSource {
    INTERCEPT,
    VIDEO_TAG,
    SOURCE_TAG,
    JS_PLAYER,
}

/** 一条候选播放地址。 */
data class SniffHit(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val from: SniffSource = SniffSource.INTERCEPT,
    val mime: String = "",
)

/** 一次嗅探的原始采集结果。core 只消费 hits，平台层填 finalUrl/elapsedMs 供日志取证。 */
data class SniffOutcome(
    val hits: List<SniffHit> = emptyList(),
    val finalUrl: String = "",
    val elapsedMs: Long = 0,
)

/**
 * 平台嗅探桥：core 定义契约，Android 用 WebView 实现，桌面端可用别的引擎。
 * 同步语义：实现方内部把「异步加载 + 拦截」用 CountDownLatch 转成同步返回。
 */
interface SniffBridge {
    fun sniff(url: String, headers: Map<String, String>, timeoutMs: Long): SniffOutcome
}
