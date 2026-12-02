package com.example.mediahub.core.parse

/**
 * 解析器类型。对齐 TVBox 配置里 parses 的 type 字段。
 * 自有 v2 协议用枚举，TVBox JSON 的 type 数字由 adapter 转成这里的值。
 */
enum class ParseMode(val tvboxType: Int) {
    DIRECT(0),        // 直链，无需解析
    JSON_API(1),      // JSON 接口解析
    WEBVIEW_SNIFF(2), // WebView 嗅探
    JAR(3),           // JAR 扩展解析器
    AGGREGATE(4),     // 聚合解析

    ;

    companion object {
        fun fromTvbox(type: Int): ParseMode =
            entries.firstOrNull { it.tvboxType == type } ?: JSON_API
    }
}
