package com.example.mediahub.core.history

import com.example.mediahub.core.config.Json

/** 观看类型。回看单独一类：它既不是直播也不是剧集，续播语义不同。 */
enum class WatchKind { LIVE, VOD, CATCHUP }

/**
 * 一条观看记录。
 *
 * [key] 与 `PlaybackRouter.progressKey(url)` 对齐，这样「继续观看」和播放页的进度恢复
 * 指向同一份数据，不会出现列表显示 12:30、点进去却从头播的情况。
 */
data class WatchRecord(
    val key: String,
    val title: String,
    val url: String,
    val kind: WatchKind,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long,
    /**
     * 点播条目的站点 id，空表示不知道（直播、旧记录）。
     *
     * 「继续观看」只有播放地址，没有剧集清单；有了 id 才能在起播后重新拉一次详情，
     * 把清单补进播放器让播完自动接下一集。老版本存下的记录没有这个字段，按空处理。
     */
    val vodId: String = "",
    /**
     * 海报 URL。起播时跟着播放请求一起落盘，这样「继续观看」直接拿它显示，
     * 不必拿「剧名 · 第 N 集」去首页片单里碰运气匹配——那多半匹配不上。
     * 老记录没有这个字段，按空串处理由 UI 兜底。
     */
    val pic: String = "",
) {
    /** 进度百分比 0..100；时长未知（直播）返回 null，UI 不要画进度条。 */
    fun percent(): Int? {
        if (durationMs <= 0L) return null
        return ((positionMs * 100) / durationMs).toInt().coerceIn(0, 100)
    }

    /** 值得续播：看了一会儿、而且没看完。 */
    fun resumable(): Boolean =
        durationMs > 0L && positionMs >= 1_000L && positionMs < durationMs * 0.97

    /** 列表里的进度文案，例如「12:30 / 45:00」；直播给「直播」。 */
    fun progressLabel(): String =
        if (durationMs <= 0L) "直播" else "${clock(positionMs)} / ${clock(durationMs)}"

    private fun clock(ms: Long): String {
        val total = ms / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }
}

/**
 * 观看记录表：同一条目重复观看要覆盖而不是堆叠，超出上限裁掉最旧的。
 *
 * 为什么不用 Set：顺序本身是信息（「最近看的」必须排第一），而 Set 不保证顺序。
 */
class WatchHistory(private val maxEntries: Int = 30) {

    private val items = mutableListOf<WatchRecord>()

    fun upsert(record: WatchRecord) {
        items.removeAll { it.key == record.key }
        items.add(0, record)
        while (items.size > maxEntries) {
            items.removeAt(items.lastIndex)
        }
    }

    fun all(): List<WatchRecord> = items.toList()

    fun size(): Int = items.size

    /** 最近一条；给了 [kind] 就只在该类型里找。 */
    fun latest(kind: WatchKind? = null): WatchRecord? =
        if (kind == null) items.firstOrNull() else items.firstOrNull { it.kind == kind }

    fun recent(limit: Int): List<WatchRecord> = items.take(limit.coerceAtLeast(0))

    /** 可续播的记录，按最近优先。直播没有时长，天然被过滤掉。 */
    fun resumable(limit: Int = 10): List<WatchRecord> =
        items.filter { it.resumable() }.take(limit.coerceAtLeast(0))

    fun remove(key: String) {
        items.removeAll { it.key == key }
    }

    /**
     * 给老记录补海报。历史里没存 pic 的旧条目，由首页异步搜到后回填，
     * 补一次就持久化，下次不用再搜。
     */
    fun updatePic(key: String, pic: String) {
        if (pic.isBlank()) return
        val idx = items.indexOfFirst { it.key == key }
        if (idx >= 0) items[idx] = items[idx].copy(pic = pic)
    }

    fun clear() = items.clear()

    fun encode(): String = items.joinToString(",", prefix = "[", postfix = "]") { r ->
        buildString {
            append("{")
            append("\"key\":\"").append(esc(r.key)).append("\",")
            append("\"title\":\"").append(esc(r.title)).append("\",")
            append("\"url\":\"").append(esc(r.url)).append("\",")
            append("\"kind\":\"").append(r.kind.name).append("\",")
            append("\"pos\":").append(r.positionMs).append(",")
            append("\"dur\":").append(r.durationMs).append(",")
            append("\"vod\":\"").append(esc(r.vodId)).append("\",")
            append("\"pic\":\"").append(esc(r.pic)).append("\",")
            append("\"at\":").append(r.updatedAt)
            append("}")
        }
    }

    companion object {
        /**
         * 容错解析：整段坏掉就返回空表，单条坏掉只丢那一条。
         * 观看记录是附加信息，绝不能因为它把播放页搞崩。
         */
        fun decode(json: String, maxEntries: Int = 30): WatchHistory {
            val history = WatchHistory(maxEntries)
            if (json.isBlank()) return history
            val parsed = try {
                Json.parse(json)
            } catch (_: Exception) {
                null
            }
            val list = Json.asArray(parsed)
            // upsert 是头插，JSON 里第一条是最新的；从尾部往前读，最后落位的才是最新的那条
            list.asReversed().forEach { item ->
                val obj = Json.asObject(item)
                val url = Json.str(obj["url"])
                if (url.isBlank()) return@forEach
                val kind = when (Json.str(obj["kind"]).uppercase()) {
                    "VOD" -> WatchKind.VOD
                    "CATCHUP" -> WatchKind.CATCHUP
                    else -> WatchKind.LIVE
                }
                history.upsert(
                    WatchRecord(
                        key = Json.str(obj["key"]).ifBlank { url },
                        title = Json.str(obj["title"]).ifBlank { url },
                        url = url,
                        kind = kind,
                        positionMs = num(obj["pos"]),
                        durationMs = num(obj["dur"]),
                        updatedAt = num(obj["at"]),
                        vodId = Json.str(obj["vod"]),
                        pic = Json.str(obj["pic"]),
                    )
                )
            }
            return history
        }

        private fun num(value: Any?): Long = when (value) {
            is Number -> value.toLong()
            is String -> value.toLongOrNull() ?: 0L
            else -> 0L
        }

        private fun esc(text: String): String = text
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
    }
}
