package com.example.mediahub.core.parse

import com.example.mediahub.core.model.PlayerContent

/** 解析后的最终播放结果。播放器只认这个结构，不关心用了哪种解析器。 */
data class ParseResult(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val mode: ParseMode,
    val via: String, // 命中的解析器名，便于日志取证
)

/**
 * 解析器接口。对齐 TVBox 的 initParse 分流：
 * - parse=0 或普通线路 → DIRECT，直接用 playerContent 返回的 url
 * - parse=1 或 VIP 线路 → 交给解析器（JSON/WebView/JAR/聚合）
 */
interface ParseResolver {
    val name: String
    val mode: ParseMode

    /** 该解析器是否接受这条内容。多个解析器按注册顺序尝试，第一个 canHandle 胜出。 */
    fun canHandle(content: PlayerContent, flag: String): Boolean

    /** 把待解析地址转成可播直链。真实实现可访问 JSON 接口或启动 WebView 嗅探。 */
    fun resolve(content: PlayerContent, flag: String): ParseResult
}
