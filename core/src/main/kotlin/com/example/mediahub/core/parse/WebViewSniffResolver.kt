package com.example.mediahub.core.parse

import com.example.mediahub.core.model.PlayerContent

/**
 * WebView 嗅探解析器：把「parse 返回的网页地址」转成可播直链。
 *
 * 对齐 TVBox initParse 的 type=0 分支：解析接口返回 `parse=1` 且 url 是个网页时，
 * 用 WebView 加载它，嗅探其中真正发起的视频请求。这里 core 只做编排：
 * 委托平台 [bridge] 采集候选，再用 [SniffRules] 选优、合并头，产出统一的 [ParseResult]。
 */
class WebViewSniffResolver(
    private val bridge: SniffBridge,
    override val name: String = "WebView 嗅探",
    private val vipFlags: Set<String> = setOf("VIP"),
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) : ParseResolver {

    override val mode: ParseMode = ParseMode.WEBVIEW_SNIFF

    /** 注意：non-parse 的普通地址不该被 WebView 嗅探接手，那是 DIRECT 的职责。 */
    override fun canHandle(content: PlayerContent, flag: String): Boolean =
        content.needParse || vipFlags.any { it in flag }

    override fun resolve(content: PlayerContent, flag: String): ParseResult {
        val outcome = bridge.sniff(content.url, content.headers, timeoutMs)
        val best = SniffRules.pickBest(outcome.hits, pageUrl = content.url)
            ?: throw IllegalStateException(
                "webview sniff 未发现视频地址: page=${content.url} hits=${outcome.hits.size}",
            )
        // finalUrl 是页面重定向后的地址，相对 src 要以它为 base 补齐
        val base = outcome.finalUrl.ifBlank { content.url }
        val resolved = SniffRules.resolve(base, best.url)
        val cookie = outcome.hits.firstOrNull { it.url == best.url }?.headers
            ?.entries?.firstOrNull { it.key.equals("Cookie", ignoreCase = true) }?.value ?: ""
        return ParseResult(
            url = resolved,
            headers = SniffRules.mergeHeaders(content.headers, best, cookie),
            mode = mode,
            via = name,
        )
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 8_000L
    }
}
