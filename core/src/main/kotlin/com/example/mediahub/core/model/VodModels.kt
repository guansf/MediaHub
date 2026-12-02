package com.example.mediahub.core.model

/**
 * 点播数据模型。爬虫只产出这些结构，UI 层不认识任何站点私有格式。
 */
data class Vod(
    val id: String,
    val name: String,
    val category: String,
    val desc: String = "",
    val year: String = "",
    val pic: String = "",
)

/** 一条播放线路，如「线路1」「VIP」。 */
data class VodLine(
    val flag: String,
    val episodes: List<Episode>,
)

data class Episode(
    val name: String,
    val url: String,
)

/** playerContent 的返回，对应 TVBox 的 playResult JSON。 */
data class PlayerContent(
    val url: String,
    val parse: Int = 0,
    val headers: Map<String, String> = emptyMap(),
    val title: String = "",
) {
    val needParse: Boolean get() = parse == 1
}
