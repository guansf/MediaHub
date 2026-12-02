package com.example.mediahub.core.model

/**
 * 统一频道模型。外部订阅源（M3U / TXT / JSON）只作为输入，内部只保留这一种结构。
 */
data class Channel(
    val id: String,
    val name: String,
    val group: String,
    val urls: List<String>,
    val logo: String? = null,
    /** 回看规则。有值且能拼出 URL 时，节目单条目才显示回看入口。 */
    val catchup: CatchupRule? = null,
) {
    val primaryUrl: String get() = urls.firstOrNull().orEmpty()
}

/**
 * 回看规则，对齐 TVBoxOS 的 catchup 配置。
 * - source：占位符模板，支持 {utc}/{utcend}/{(b)格式}/{(e)格式}
 * - replace：`正则,替换` 两段式，把直播地址改成回看地址
 * - regex：仅当直播 URL 命中该正则时才允许回看
 * - type=default：source 直接作为完整回看地址返回，不做拼接
 */
data class CatchupRule(
    val source: String = "",
    val replace: String = "",
    val regex: String = "",
    val type: String = "",
)

/** 节目单条目，时间为 epoch 毫秒。 */
data class Program(
    val channelId: String,
    val title: String,
    val start: Long,
    val end: Long,
)

/** 播放器层唯一输入。平台自行决定用 Media3 还是 mpv 解码。 */
data class PlayResult(
    val url: String,
    val title: String,
    val headers: Map<String, String> = emptyMap(),
    val isLive: Boolean = true,
    val catchupUrl: String? = null,
)
