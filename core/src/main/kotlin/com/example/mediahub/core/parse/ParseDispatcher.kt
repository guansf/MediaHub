package com.example.mediahub.core.parse

import com.example.mediahub.core.model.PlayerContent

/**
 * 解析调度器：统一决定一条播放内容要不要解析、交给谁解析。
 * 对齐 TVBox 的两个触发条件：
 *   1. playerContent 返回 parse=1
 *   2. 线路 flag 命中 VIP 标识（flags 配置里的值）
 */
class ParseDispatcher(
    private val resolvers: List<ParseResolver> = listOf(MockParseResolver()),
    private val vipFlags: Set<String> = setOf("VIP"),
) {
    val resolverNames: List<String> get() = resolvers.map { it.name }

    fun needParse(content: PlayerContent, flag: String): Boolean =
        content.needParse || vipFlags.any { it in flag }

    fun dispatch(content: PlayerContent, flag: String): ParseResult {
        if (!needParse(content, flag)) {
            return ParseResult(
                url = content.url,
                headers = content.headers,
                mode = ParseMode.DIRECT,
                via = "direct",
            )
        }
        val resolver = resolvers.firstOrNull { it.canHandle(content, flag) }
            ?: throw IllegalStateException("no resolver can handle flag=$flag parse=${content.parse}")
        return resolver.resolve(content, flag)
    }
}
