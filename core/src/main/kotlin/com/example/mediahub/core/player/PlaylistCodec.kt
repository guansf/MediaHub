package com.example.mediahub.core.player

import com.example.mediahub.core.config.Json

/** 一条线路在某集里的原始地址（还没经过 playerContent 解析）。 */
data class EpisodeLine(val flag: String, val url: String)

/** 一集：名称 + 各线路的原始地址。 */
data class EpisodeRef(val name: String, val lines: List<EpisodeLine>)

/**
 * 整部剧的剧集清单。
 *
 * 为什么要带着它进播放器：自动连播发生在「播放器播完最后一帧」那一刻，
 * 此时详情页可能已经销毁，没法再回来问下一集的地址。所以进播放页时把
 * 剧集骨架（集名 + 各线路原始 url）一起带过去，播放结束时由播放器自己解析下一集。
 *
 * 只带原始 url、不带解析结果：一集要调 playerContent + 解析，几十集一次性解析
 * 意味着几十次网络请求，进播放页会明显变慢；按需解析只多花下一集那一跳。
 */
data class VodPlaylist(
    val title: String,
    val episodes: List<EpisodeRef>,
)

/**
 * [VodPlaylist] 的 JSON 编解码，格式沿用 [CandidateCodec] 的手写风格，不引第三方序列化。
 */
object PlaylistCodec {

    fun encode(playlist: VodPlaylist): String = buildString {
        append('{')
        append("\"title\":").append(quote(playlist.title)).append(',')
        append("\"episodes\":[")
        playlist.episodes.forEachIndexed { index, episode ->
            if (index > 0) append(',')
            append('{')
            append("\"name\":").append(quote(episode.name)).append(',')
            append("\"lines\":[")
            episode.lines.forEachIndexed { lineIndex, line ->
                if (lineIndex > 0) append(',')
                append('{')
                append("\"flag\":").append(quote(line.flag)).append(',')
                append("\"url\":").append(quote(line.url))
                append('}')
            }
            append("]}")
        }
        append("]}")
    }

    /** 解析失败返回 null，调用方按「没有剧集清单」处理，绝不让播放因此崩掉。 */
    fun decode(raw: String): VodPlaylist? {
        if (raw.isBlank()) return null
        val root = try {
            Json.parse(raw)
        } catch (_: Exception) {
            return null
        }
        val obj = Json.asObject(root)
        val episodes = Json.asArray(obj["episodes"]).mapNotNull { item ->
            val ep = Json.asObject(item)
            val name = Json.str(ep["name"])
            val lines = Json.asArray(ep["lines"]).mapNotNull { lineItem ->
                val line = Json.asObject(lineItem)
                val url = Json.str(line["url"])
                if (url.isEmpty()) return@mapNotNull null
                EpisodeLine(flag = Json.str(line["flag"]), url = url)
            }
            // 注意不能因为 lines 为空就把这一集丢掉：集索引必须和剧集顺序一一对应，
            // 丢一集会让后面所有「第几集」整体错位，自动连播就会跳到错误的集数。
            if (name.isEmpty()) return@mapNotNull null
            EpisodeRef(name = name, lines = lines)
        }
        if (episodes.isEmpty()) return null
        return VodPlaylist(title = Json.str(obj["title"]), episodes = episodes)
    }

    private fun quote(s: String): String = buildString {
        append('"')
        for (ch in s) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
        append('"')
    }
}
