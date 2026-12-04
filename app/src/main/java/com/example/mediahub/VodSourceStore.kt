package com.example.mediahub

import android.content.Context

/**
 * 点播真实源的地址落盘，和 [LiveSourceStore] 对称。
 *
 * 只存地址，不存配置原文：原文由 core 的 `AppConfigCache` 在 [AppState.loadRealSource]
 * 时落盘，网络不通会自动用上次那份兜底。这里再存一份原文只会两份缓存打架。
 *
 * 复用历史键 `mediahub_vod / real_url`：老版本点播页已经把地址写在这里，
 * 换成本 Store 后已存的地址照旧能读到，不需要用户重新敲一遍。
 *
 * 读失败退回空串，绝不因为一次坏写入把启动流程搞崩。
 */
class VodSourceStore private constructor(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 当前点播真实源地址，空串表示未设置（走内置演示源）。 */
    fun url(): String = prefs.getString(KEY_URL, "").orEmpty()

    /**
     * 用户给这份源起的名字，空串表示没填。
     *
     * 只影响界面标题，不参与加载：名字填错了不该让配置读不出来。
     */
    fun customName(): String = prefs.getString(KEY_NAME, "").orEmpty()

    fun hasCustom(): Boolean = url().isNotBlank()

    fun save(url: String, name: String = customName()) {
        prefs.edit()
            .putString(KEY_URL, url.trim())
            .putString(KEY_NAME, name.trim())
            .apply()
    }

    /**
     * 只改名字。
     *
     * 名字要在「点加载」之前落盘：加载时 AppState 会读它来定标题，
     * 加载完再写就只能等下一次点击才生效了。
     */
    fun saveName(name: String) {
        prefs.edit().putString(KEY_NAME, name.trim()).apply()
    }

    /** 清除真实源，回到内置演示源。名字一起清：留着下次换源会张冠李戴。 */
    fun clear() {
        prefs.edit().remove(KEY_URL).remove(KEY_NAME).apply()
    }

    companion object {
        private const val PREFS = "mediahub_vod"
        private const val KEY_URL = "real_url"
        private const val KEY_NAME = "display_name"

        @Volatile
        private var instance: VodSourceStore? = null

        fun get(context: Context): VodSourceStore =
            instance ?: synchronized(this) {
                instance ?: VodSourceStore(context).also { instance = it }
            }
    }
}
