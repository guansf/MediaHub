package com.example.mediahub.core.parse

import com.example.mediahub.core.model.PlayerContent

/**
 * 解析调度器：统一决定一条播放内容要不要解析、交给谁解析。
 * 对齐 TVBox 的两个触发条件：
 *   1. playerContent 返回 parse=1
 *   2. 线路 flag 命中 VIP 标识（flags 配置里的值）
 *   3. 地址是「页面形态」——真实采集站不少线路是分享页（vod_play_server=no、
 *      parse=0、flag 不含 VIP），拿它当直链必然播不出来，必须先抠出 HTML 里的地址。
 */
class ParseDispatcher(
    private val resolvers: List<ParseResolver> = listOf(MockParseResolver()),
    private val vipFlags: Set<String> = setOf("VIP"),
) {
    val resolverNames: List<String> get() = resolvers.map { it.name }

    fun needParse(content: PlayerContent, flag: String): Boolean {
        if (content.needParse || vipFlags.any { it in flag }) return true
        val url = content.url.trim()
        val isHttp = url.startsWith("http://") || url.startsWith("https://")
        return isHttp && SharePageParseResolver.isSharePageShape(url) && !SniffRules.isVideoUrl(url)
    }

    /**
     * 依次尝试所有 canHandle 的解析器，取第一个成功的。
     *
     * 不能只取第一个就返回：真实站配了 parse 接口时，`JsonApiParseResolver` 总是
     * canHandle=true，但接口可能返回空/报错/HTML 而非视频地址；这时应降级到分享页
     * 解析或 WebView 嗅探。全失败时抛出最后一次异常，由调用方记入「该线路解析失败」
     * 并尝试下一条线路 —— 而不是静默返回本地测试视频冒充成功。
     */
    fun dispatch(content: PlayerContent, flag: String): ParseResult {
        if (!needParse(content, flag)) {
            return ParseResult(
                url = content.url,
                headers = content.headers,
                mode = ParseMode.DIRECT,
                via = "direct",
            )
        }
        var lastError: Exception? = null
        for (resolver in resolvers) {
            if (!resolver.canHandle(content, flag)) continue
            try {
                return resolver.resolve(content, flag)
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("no resolver can handle flag=$flag parse=${content.parse}")
    }
}
