package com.example.mediahub.core.vod

import com.example.mediahub.core.model.Episode
import com.example.mediahub.core.model.VodLine

/**
 * TVBox 播放列表格式兼容解析。
 * 线路之间用 $$$ 分隔，线路内剧集用 # 分隔，集名与地址用 $ 分隔。
 * 自有 v2 协议用标准数组，这个解析器只作为外部配置输入的 adapter。
 */
object PlayUrlParser {

    fun parseLines(playFrom: String, playUrl: String): List<VodLine> {
        val flags = playFrom.split("\$\$\$")
        val groups = playUrl.split("\$\$\$")
        return flags.zip(groups).map { (flag, group) ->
            VodLine(flag = flag, episodes = parseEpisodes(group))
        }
    }

    fun parseEpisodes(group: String): List<Episode> = group
        .split("#")
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .mapNotNull { segment ->
            val parts = segment.split("$", limit = 2)
            if (parts.size == 2) Episode(name = parts[0], url = parts[1]) else null
        }
}
