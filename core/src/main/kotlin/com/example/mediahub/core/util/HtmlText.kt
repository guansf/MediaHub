package com.example.mediahub.core.util

/**
 * HTML 片段归一化。
 * 采集站和动态爬虫返回的简介普遍是 `<p>&nbsp;...` 这类片段，UI 直接显示会带标签残留。
 * 抽成公共工具，避免每个 spider 各写一份正则。
 */
object HtmlText {

    private val TAG = Regex("<[^>]*>")
    private val SPACE = Regex("\\s+")

    fun clean(raw: String): String {
        if (raw.isEmpty()) return ""
        return raw
            .replace(TAG, "")
            .replace("&nbsp;", " ").replace("&amp;", "&")
            .replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'")
            .replace(SPACE, " ")
            .trim()
    }
}
