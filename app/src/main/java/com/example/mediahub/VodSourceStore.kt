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

    fun hasCustom(): Boolean = url().isNotBlank()

    fun save(url: String) {
        prefs.edit().putString(KEY_URL, url.trim()).apply()
    }

    /** 清除真实源，回到内置演示源。 */
    fun clear() {
        prefs.edit().remove(KEY_URL).apply()
    }

    companion object {
        private const val PREFS = "mediahub_vod"
        private const val KEY_URL = "real_url"

        @Volatile
        private var instance: VodSourceStore? = null

        fun get(context: Context): VodSourceStore =
            instance ?: synchronized(this) {
                instance ?: VodSourceStore(context).also { instance = it }
            }
    }
}
