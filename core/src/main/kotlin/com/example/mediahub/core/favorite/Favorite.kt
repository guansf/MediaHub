package com.example.mediahub.core.favorite

import com.example.mediahub.core.config.Json
import com.example.mediahub.core.model.Vod

/**
 * 一条收藏（追剧）。
 *
 * [siteId] 必须参与标识：采集站的 `vod_id` 都是小整数，不同站的 `id=1` 是两部完全不同的剧。
 * 只按 `vodId` 存会串——换了源之后收藏夹里点开的是另一部片，而且不报错。
 * 所以 [key] 是 `站点::vodId`，去重、删除、判断是否已收藏全用它。
 *
 * [lastEpisode] / [lastUrl] 是「追剧」与「收藏」的区别所在：只有记住上次看到哪一集、
 * 那条可播地址是什么，收藏夹才能给出一键续看。进度本身不重复存，
 * 仍由观看记录（`WatchHistoryStore` / `PlaybackRouter.progressKey`）持有——两处各存一份必然会不一致。
 */
data class Favorite(
    val siteId: String,
    val vodId: String,
    val title: String,
    val category: String = "",
    val year: String = "",
    val addedAt: Long = 0L,
    val lastEpisode: String = "",
    val lastUrl: String = "",
) {
    val key: String get() = keyOf(siteId, vodId)

    /** 看过一部分：有续看地址就说明点开过。 */
    val hasProgress: Boolean get() = lastUrl.isNotBlank()

    companion object {
        fun keyOf(siteId: String, vodId: String): String = "$siteId::$vodId"

        /**
         * 从片单条目造收藏。`addedAt` 允许调用方传：单测需要可控时间，
         * 而 UI 侧直接给 `System.currentTimeMillis()`。
         */
        fun from(vod: Vod, siteId: String, now: Long = System.currentTimeMillis()): Favorite =
            Favorite(
                siteId = siteId,
                vodId = vod.id,
                title = vod.name,
                category = vod.category,
                year = vod.year,
                addedAt = now,
            )
    }
}

/**
 * 收藏表。与 [com.example.mediahub.core.history.WatchHistory] 同样的取舍：
 * 顺序本身是信息（最近收藏的在最前），所以用 List 不用 Set；重复收藏覆盖而不是堆叠。
 */
class FavoriteList(private val maxEntries: Int = 200) {

    private val items = mutableListOf<Favorite>()

    fun upsert(favorite: Favorite) {
        items.removeAll { it.key == favorite.key }
        items.add(0, favorite)
        while (items.size > maxEntries) {
            items.removeAt(items.lastIndex)
        }
    }

    /** 切换收藏，返回切换后的状态（true = 已收藏）。 */
    fun toggle(favorite: Favorite): Boolean {
        if (contains(favorite.siteId, favorite.vodId)) {
            remove(favorite.siteId, favorite.vodId)
            return false
        }
        upsert(favorite)
        return true
    }

    fun contains(siteId: String, vodId: String): Boolean =
        items.any { it.siteId == siteId && it.vodId == vodId }

    fun find(siteId: String, vodId: String): Favorite? =
        items.firstOrNull { it.siteId == siteId && it.vodId == vodId }

    fun remove(siteId: String, vodId: String) {
        val key = Favorite.keyOf(siteId, vodId)
        items.removeAll { it.key == key }
    }

    /**
     * 记下「看到哪一集」。没收藏过就什么都不做 —— 这个方法只服务追剧，
     * 不该顺手把随便点开的片塞进收藏夹。
     */
    fun noteEpisode(siteId: String, vodId: String, episode: String, url: String): Boolean {
        val index = items.indexOfFirst { it.siteId == siteId && it.vodId == vodId }
        if (index < 0) return false
        items[index] = items[index].copy(lastEpisode = episode, lastUrl = url)
        return true
    }

    /** 按站点过滤：收藏属于具体站点，换源之后别的站的条目点了必然查不到。 */
    fun onSite(siteId: String): List<Favorite> = items.filter { it.siteId == siteId }

    fun all(): List<Favorite> = items.toList()

    fun size(): Int = items.size

    fun clear() = items.clear()

    fun encode(): String = items.joinToString(",", prefix = "[", postfix = "]") { f ->
        buildString {
            append("{")
            append("\"site\":\"").append(esc(f.siteId)).append("\",")
            append("\"vod\":\"").append(esc(f.vodId)).append("\",")
            append("\"title\":\"").append(esc(f.title)).append("\",")
            append("\"cat\":\"").append(esc(f.category)).append("\",")
            append("\"year\":\"").append(esc(f.year)).append("\",")
            append("\"at\":").append(f.addedAt).append(",")
            append("\"ep\":\"").append(esc(f.lastEpisode)).append("\",")
            append("\"url\":\"").append(esc(f.lastUrl)).append("\"")
            append("}")
        }
    }

    companion object {
        /**
         * 容错解析：整段坏掉返回空表，单条坏掉只丢那一条。
         * 收藏是附加信息，绝不能因为它让点播页打不开。
         */
        fun decode(json: String, maxEntries: Int = 200): FavoriteList {
            val list = FavoriteList(maxEntries)
            if (json.isBlank()) return list
            val parsed = try {
                Json.parse(json)
            } catch (_: Exception) {
                null
            }
            // upsert 是头插，JSON 里第一条是最新的；从尾部往前读，最后落位的才是最新那条
            Json.asArray(parsed).asReversed().forEach { item ->
                val obj = Json.asObject(item)
                val vodId = Json.str(obj["vod"])
                val title = Json.str(obj["title"])
                if (vodId.isBlank() || title.isBlank()) return@forEach
                list.upsert(
                    Favorite(
                        siteId = Json.str(obj["site"]),
                        vodId = vodId,
                        title = title,
                        category = Json.str(obj["cat"]),
                        year = Json.str(obj["year"]),
                        addedAt = num(obj["at"]),
                        lastEpisode = Json.str(obj["ep"]),
                        lastUrl = Json.str(obj["url"]),
                    )
                )
            }
            return list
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
