package com.example.mediahub.core.live

import com.example.mediahub.core.config.Json
import com.example.mediahub.core.model.CatchupRule
import com.example.mediahub.core.model.Channel

/**
 * 直播订阅源解析。M3U / TXT / JSON 三种外部格式统一归一为内部 Channel 模型。
 *
 * 对齐 TVBoxOS 的 TxtSubscribe.parseToJsonArray 判定顺序：JSON 优先，其次 M3U，其余按 TXT。
 * 同名频道的多条地址合并为一路多线路，供 UI/播放器做线路回退。
 */
object PlaylistParser {

    private const val DEFAULT_GROUP = "直播"

    /** 自动识别格式并解析。调用方只需拿到统一的 Channel 列表。 */
    fun parse(text: String): List<Channel> {
        val t = text.trim()
        return when {
            t.startsWith("[") || t.startsWith("{") -> parseJson(t)
            t.startsWith("#EXTM3U", ignoreCase = true) -> parseM3u(t)
            else -> parseTxt(t)
        }
    }

    /** M3U：支持 #EXTINF 的 group-title / tvg-logo / tvg-name 属性。 */
    fun parseM3u(text: String): List<Channel> {
        val lines = text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#EXTM3U") }
            .toList()

        val channels = mutableListOf<Channel>()
        var pendingName: String? = null
        var pendingGroup = DEFAULT_GROUP
        var pendingLogo: String? = null
        var pendingCatchup: CatchupRule? = null

        for (line in lines) {
            when {
                line.startsWith("#EXTINF") -> {
                    pendingGroup = attr(line, "group-title") ?: DEFAULT_GROUP
                    pendingLogo = attr(line, "tvg-logo")
                    pendingName = attr(line, "tvg-name")
                        ?: line.substringAfterLast(",", "").trim().ifEmpty { null }
                    val source = attr(line, "catchup-source")
                    pendingCatchup = if (source != null) {
                        CatchupRule(
                            type = attr(line, "catchup") ?: "",
                            source = source,
                            replace = attr(line, "catchup-replace") ?: "",
                            regex = attr(line, "catchup-regex") ?: "",
                        )
                    } else if (attr(line, "catchup") == "default") {
                        CatchupRule() // URL 含 /PLTV/ 时走默认 playseek
                    } else null
                }

                line.startsWith("#") -> Unit

                else -> {
                    val name = pendingName ?: line.substringAfterLast("/").substringBefore("?")
                    upsert(channels, name, pendingGroup, listOf(line), pendingLogo, pendingCatchup)
                    pendingName = null
                    pendingGroup = DEFAULT_GROUP
                    pendingLogo = null
                    pendingCatchup = null
                }
            }
        }
        return channels
    }

    /**
     * TXT：影视仓常见格式。
     *  - 分组行：`分组名,#genre#`（兼容 `#genre#分组名`）
     *  - 频道行：`频道名,地址1#地址2#地址3`
     *  - `#` 开头的其他行视为注释/设置，跳过
     */
    fun parseTxt(text: String): List<Channel> {
        val channels = mutableListOf<Channel>()
        var group = DEFAULT_GROUP

        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue

            if (line.contains("#genre#")) {
                val candidate = line.substringBefore("#genre#").trim().trimEnd(',')
                    .ifEmpty { line.substringAfter("#genre#").trim().trimEnd(',') }
                if (candidate.isNotEmpty()) group = candidate
                continue
            }
            if (line.startsWith("#")) continue

            val parts = line.split(",", limit = 2)
            if (parts.size < 2) continue
            val name = parts[0].trim()
            val urls = parts[1].split("#").map { it.trim() }
                .filter { isPlayable(it) }.distinct()
            if (name.isEmpty() || urls.isEmpty()) continue
            upsert(channels, name, group, urls, null)
        }
        return channels
    }

    /**
     * JSON：TVBoxOS 归一化后的分组结构。
     *  `[{"group":"央视频道","channels":[{"name":"CCTV1","urls":["..."],"logo":"..."}]}]`
     * 兼容 `channel` 键、`name` 代替 `group` 的写法。
     */
    fun parseJson(text: String): List<Channel> {
        val groups = Json.asArray(Json.parse(text))
        val channels = mutableListOf<Channel>()

        for (groupElement in groups) {
            val groupObj = Json.asObject(groupElement)
            val groupName = Json.str(groupObj["group"])
                .ifEmpty { Json.str(groupObj["name"]) }
                .ifEmpty { DEFAULT_GROUP }
            val channelList = Json.asArray(groupObj["channels"] ?: groupObj["channel"])

            for (channelElement in channelList) {
                val channelObj = Json.asObject(channelElement)
                val name = Json.str(channelObj["name"])
                    .ifEmpty { Json.str(channelObj["tvg-name"]) }
                if (name.isEmpty()) continue

                val urls = Json.asArray(channelObj["urls"]).map { Json.str(it).trim() }
                    .filter { isPlayable(it) }.distinct()
                if (urls.isEmpty()) continue

                val logo = Json.str(channelObj["logo"]).ifEmpty { null }
                upsert(channels, name, groupName, urls, logo)
            }
        }
        return channels
    }

    /** 本地 android.resource 需要放行，mock 播放链路依赖它。 */
    private fun isPlayable(url: String): Boolean =
        url.startsWith("http") || url.startsWith("rtp") || url.startsWith("rtsp") ||
            url.startsWith("rtmp") || url.startsWith("android.resource") || url.startsWith("file")

    /** 同名频道合并多线路，避免 TXT/JSON 里重复行把列表撑爆。 */
    private fun upsert(
        channels: MutableList<Channel>,
        name: String,
        group: String,
        urls: List<String>,
        logo: String?,
        catchup: CatchupRule? = null,
    ) {
        val idx = channels.indexOfFirst { it.name == name }
        if (idx >= 0) {
            val old = channels[idx]
            channels[idx] = old.copy(
                urls = (old.urls + urls).distinct(),
                logo = old.logo ?: logo,
                catchup = old.catchup ?: catchup,
            )
        } else {
            channels.add(Channel(id = name, name = name, group = group, urls = urls, logo = logo, catchup = catchup))
        }
    }

    private fun attr(line: String, key: String): String? {
        val marker = "$key=\""
        val start = line.indexOf(marker)
        if (start < 0) return null
        val from = start + marker.length
        val end = line.indexOf('"', from)
        return if (end > from) line.substring(from, end) else null
    }
}
