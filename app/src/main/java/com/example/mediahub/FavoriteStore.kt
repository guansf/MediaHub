package com.example.mediahub

import android.content.Context
import com.example.mediahub.core.favorite.Favorite
import com.example.mediahub.core.favorite.FavoriteList
import com.example.mediahub.core.model.Vod

/**
 * 收藏的落盘实现。
 *
 * 与 [WatchHistoryStore] 同一套做法：SharedPreferences + 整段 JSON 一把写入，
 * 读失败退回空表。收藏量大不了多少（上限 200 条，字段短），用文件要自己管半写损坏，
 * 不划算。
 *
 * 为什么不和观看记录合表：两者生命周期完全不同 —— 观看记录可以随手清掉（看过就算了），
 * 收藏是用户主动表达「留着」。合成一张表之后，一个「清空观看记录」的按钮会顺手删掉收藏。
 */
class FavoriteStore private constructor(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private var list: FavoriteList = FavoriteList.decode(prefs.getString(KEY_ENTRIES, "").orEmpty())

    /** 进程活着时以内存为准，避免每次读都反序列化一遍。 */
    fun all(): List<Favorite> = list.all()

    fun onSite(siteId: String): List<Favorite> = list.onSite(siteId)

    fun size(): Int = list.size()

    fun isFavorite(siteId: String, vodId: String): Boolean = list.contains(siteId, vodId)

    /** 切换收藏，返回切换后的状态。 */
    fun toggle(vod: Vod, siteId: String): Boolean {
        val next = if (list.contains(siteId, vod.id)) {
            list.remove(siteId, vod.id)
            false
        } else {
            list.upsert(Favorite.from(vod, siteId))
            true
        }
        persist()
        return next
    }

    fun remove(siteId: String, vodId: String) {
        list.remove(siteId, vodId)
        persist()
    }

    /** 记下看到哪一集（仅对已收藏生效，返回是否命中）。 */
    fun noteEpisode(siteId: String, vodId: String, episode: String, url: String): Boolean {
        val hit = list.noteEpisode(siteId, vodId, episode, url)
        if (hit) persist()
        return hit
    }

    fun clear() {
        list.clear()
        prefs.edit().remove(KEY_ENTRIES).apply()
    }

    private fun persist() {
        prefs.edit().putString(KEY_ENTRIES, list.encode()).apply()
    }

    companion object {
        private const val PREFS = "mediahub_favorites"
        private const val KEY_ENTRIES = "entries"

        @Volatile
        private var instance: FavoriteStore? = null

        fun get(context: Context): FavoriteStore =
            instance ?: synchronized(this) {
                instance ?: FavoriteStore(context).also { instance = it }
            }
    }
}
