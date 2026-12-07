package com.example.mediahub

import android.content.Context
import com.example.mediahub.core.history.WatchHistory
import com.example.mediahub.core.history.WatchKind
import com.example.mediahub.core.history.WatchRecord
import com.example.mediahub.core.player.PlaybackRouter

/**
 * 观看记录的落盘实现。
 *
 * 存 SharedPreferences 而不是文件：记录最多 30 条、只在 onStop 写一次，
 * 用文件反而要自己管并发与半写损坏。整段 JSON 一把写入，读失败就退回空表。
 */
class WatchHistoryStore private constructor(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private var history: WatchHistory = WatchHistory.decode(prefs.getString(KEY_ENTRIES, "").orEmpty())

    /** 进程活着时以内存为准，避免每次读都反序列化一遍。 */
    fun record(
        title: String,
        url: String,
        kind: WatchKind,
        positionMs: Long,
        durationMs: Long,
        vodId: String = "",
        pic: String = "",
    ) {
        if (url.isBlank()) return
        history.upsert(
            WatchRecord(
                // 与播放页的续播键保持一致，避免「列表显示 12:30、点进去从头播」
                key = PlaybackRouter.progressKey(url),
                title = title.ifBlank { url },
                url = url,
                kind = kind,
                positionMs = positionMs.coerceAtLeast(0L),
                durationMs = durationMs.coerceAtLeast(0L),
                updatedAt = System.currentTimeMillis(),
                vodId = vodId,
                pic = pic,
            )
        )
        prefs.edit().putString(KEY_ENTRIES, history.encode()).apply()
    }

    /** 老记录补海报后写回磁盘，避免每次回首页都重搜一遍。 */
    fun updatePic(key: String, pic: String) {
        if (pic.isBlank()) return
        history.updatePic(key, pic)
        prefs.edit().putString(KEY_ENTRIES, history.encode()).apply()
    }

    fun latest(kind: WatchKind? = null): WatchRecord? = history.latest(kind)

    fun all(): List<WatchRecord> = history.all()

    /**
     * 首页「继续观看」用：只要点播、同一部剧只留最近一集、最近优先。
     *
     * 回看记录也可能带时长（同样 resumable），先按全集数取再按类型过滤，
     * 免得它们先把名额占满。
     */
    fun resumableVod(limit: Int): List<WatchRecord> =
        history.resumableBySeries(limit = history.size())
            .filter { it.kind == WatchKind.VOD }
            .take(limit.coerceAtLeast(0))

    fun clear() {
        history.clear()
        prefs.edit().remove(KEY_ENTRIES).apply()
    }

    companion object {
        private const val PREFS = "mediahub_history"
        private const val KEY_ENTRIES = "entries"

        @Volatile
        private var instance: WatchHistoryStore? = null

        fun get(context: Context): WatchHistoryStore =
            instance ?: synchronized(this) {
                instance ?: WatchHistoryStore(context).also { instance = it }
            }
    }
}
