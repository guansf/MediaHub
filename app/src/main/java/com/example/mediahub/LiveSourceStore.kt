package com.example.mediahub

import android.content.Context

/**
 * 自定义直播订阅源的落盘。
 *
 * 默认源是 [MockData.mockPlaylist] 写死的假频道（全部指向内置 testclip），
 * 只能验证管道、看不到真电视。这里让用户填自己的 m3u/txt/json 订阅地址，
 * 拉取后交给 [PlaylistParser] 归一成频道列表。
 *
 * 存两样：
 * - [url]：用户填的订阅地址，非空即表示「用自定义源」
 * - [raw]：上次成功拉取的原文，网络不通时兜底（和 AppConfigCache 同一思路）
 *
 * 读失败退回空串，绝不因为一次坏写入把首页搞崩。
 */
class LiveSourceStore private constructor(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 当前自定义订阅地址，空串表示未设置（走内置演示源）。 */
    fun url(): String = prefs.getString(KEY_URL, "").orEmpty()

    /** 上次成功拉取的订阅原文，供离线兜底。 */
    fun raw(): String = prefs.getString(KEY_RAW, "").orEmpty()

    fun hasCustom(): Boolean = url().isNotBlank()

    fun save(url: String, raw: String) {
        prefs.edit()
            .putString(KEY_URL, url.trim())
            .putString(KEY_RAW, raw)
            .apply()
    }

    /** 只更新缓存原文（离线兜底刷新），地址不变。 */
    fun saveRaw(raw: String) {
        prefs.edit().putString(KEY_RAW, raw).apply()
    }

    /** 清除自定义源，回到内置演示源。 */
    fun clear() {
        prefs.edit().remove(KEY_URL).remove(KEY_RAW).apply()
    }

    companion object {
        private const val PREFS = "mediahub_live_source"
        private const val KEY_URL = "url"
        private const val KEY_RAW = "raw"

        @Volatile
        private var instance: LiveSourceStore? = null

        fun get(context: Context): LiveSourceStore =
            instance ?: synchronized(this) {
                instance ?: LiveSourceStore(context).also { instance = it }
            }
    }
}
