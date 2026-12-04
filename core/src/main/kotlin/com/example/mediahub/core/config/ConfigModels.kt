package com.example.mediahub.core.config

/**
 * 配置模型。对齐 TVBox 配置协议，但用 Kotlin 类型替代裸 Map。
 * 自有 v2 协议用这些结构，TVBox JSON 由 adapter 转进来。
 */

/** 一条线路（仓库）：多仓文件 urls 数组里的一项。 */
data class ConfigLine(
    val name: String,
    val url: String,
)

/** 站点：单仓配置 sites 数组里的一项。 */
data class Site(
    val key: String,
    val name: String,
    val type: Int,
    val api: String,
    val ext: String = "",
    val searchable: Boolean = true,
    val filterable: Boolean = false,
    val playerType: Int = 0,
    /** 脚本签名信封（`keyid=<id>;<base64>`）。声明了就一定验，验不过拒绝执行。 */
    val signature: String = "",
)

/** 单个仓库的配置内容。 */
data class AppConfig(
    val sites: List<Site>,
    /**
     * 配置自报的名字（顶层 `name` / `title`）。
     *
     * 大多数订阅不写，界面就按地址推导（`SourceTitle`）；写了就以它为准 ——
     * 这是配置作者给这份源起的名字，比从域名猜的准。
     */
    val title: String = "",
    val spider: String = "",
    val parses: List<String> = emptyList(),
    val flags: List<String> = emptyList(),
    val lives: List<String> = emptyList(),
    /** 配置下发的密钥集合（已解析的 JSON 值）。每条都必须带根钥签名，否则拒绝安装。 */
    val keySet: Any? = null,
)

/** 配置来源类型：多仓集合 / 单仓。 */
enum class ConfigKind { COLLECTION, SINGLE }

/** 一次配置加载的结果，带来源、线路列表与生效配置。 */
data class ConfigState(
    val kind: ConfigKind,
    val sourceUrl: String,
    val lines: List<ConfigLine>,
    val activeLine: ConfigLine?,
    val config: AppConfig,
    /**
     * 这份配置是网络拿到的，还是从上次落盘的缓存兜底拿到的。
     *
     * 需要让界面能说出来：断网时用户看到的站点列表其实是旧的，
     * 不说清楚会误以为「网络正常但片单就是空的」。
     */
    val fromCache: Boolean = false,
) {
    val lineCount: Int get() = lines.size
}
