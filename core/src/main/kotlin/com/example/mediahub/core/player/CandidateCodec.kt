package com.example.mediahub.core.player

import com.example.mediahub.core.config.Json
import com.example.mediahub.core.parse.ParseMode

/**
 * [PlayCandidate] 列表的 JSON 编解码。
 *
 * 用途：安卓端详情页选好一集后，把「同一集的多条线路」一起传给播放页，
 * 播放页才能做失败自动换线。Activity 之间只能传基础类型，
 * 而候选带 Map<String,String> 请求头，所以需要一个稳定的字符串格式。
 *
 * headers 用 `k1=v1|k2=v2` 表示（TVBox 生态的惯例写法），不额外引第三方序列化库。
 */
object CandidateCodec {

    fun encode(list: List<PlayCandidate>): String =
        list.joinToString(separator = ",", prefix = "[", postfix = "]") { c ->
            buildString {
                append('{')
                append("\"title\":").append(quote(c.title)).append(',')
                append("\"url\":").append(quote(c.url)).append(',')
                append("\"line\":").append(quote(c.lineFlag)).append(',')
                append("\"headers\":").append(quote(encodeHeaders(c.headers))).append(',')
                append("\"mode\":").append(c.parseMode.tvboxType).append(',')
                append("\"via\":").append(quote(c.via)).append(',')
                append("\"quality\":").append(c.quality.rank)
                append('}')
            }
        }

    fun decode(json: String): List<PlayCandidate> {
        if (json.isBlank()) return emptyList()
        val root = try {
            Json.parse(json)
        } catch (_: Exception) {
            return emptyList()
        }
        return Json.asArray(root).mapNotNull { item ->
            val obj = Json.asObject(item)
            val url = Json.str(obj["url"])
            if (url.isEmpty()) return@mapNotNull null
            val line = Json.str(obj["line"])
            val rank = Json.int(obj["quality"])
            PlayCandidate(
                title = Json.str(obj["title"]),
                url = url,
                lineFlag = line,
                headers = decodeHeaders(Json.str(obj["headers"])),
                parseMode = ParseMode.fromTvbox(Json.int(obj["mode"])),
                via = Json.str(obj["via"]),
                // 带 quality 字段就按它来（UNKNOWN 的 rank 也是 0，不能靠 0 判断缺失）；
                // 缺字段时才按线路名推断，兼容外部手写的候选列表
                quality = if (obj.containsKey("quality")) {
                    Quality.entries.firstOrNull { it.rank == rank } ?: Quality.detect(line)
                } else {
                    Quality.detect(line)
                },
            )
        }
    }

    fun encodeHeaders(headers: Map<String, String>): String =
        headers.entries.joinToString("|") { "${it.key}=${it.value}" }

    fun decodeHeaders(raw: String): Map<String, String> =
        raw.split("|")
            .filter { it.contains('=') }
            .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }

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
