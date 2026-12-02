package com.example.mediahub.core.parse

import com.example.mediahub.core.model.PlayerContent

/**
 * Mock VIP 解析器：演示「待解析地址 → 可播直链」这一步。
 * 真实项目里这里会请求解析接口或起 WebView 嗅探，本工程用本地视频替代，
 * 保证 VIP 解析链路完全离线可验证。
 */
class MockParseResolver : ParseResolver {
    override val name = "Mock VIP 解析器"
    override val mode = ParseMode.JSON_API

    private val localVideo = "android.resource://com.example.mediahub/raw/testclip"

    /** 既能处理 parse=1 的内容，也能处理 VIP 线路（即使 parse=0）。 */
    override fun canHandle(content: PlayerContent, flag: String): Boolean =
        content.needParse || "VIP" in flag

    override fun resolve(content: PlayerContent, flag: String): ParseResult = ParseResult(
        url = localVideo,
        headers = mapOf(
            "User-Agent" to "Mozilla/5.0 (MediaHub MVP)",
            "Referer" to "https://vip.example.com/",
        ),
        mode = mode,
        via = name,
    )
}
