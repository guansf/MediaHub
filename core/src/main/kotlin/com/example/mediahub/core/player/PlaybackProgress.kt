package com.example.mediahub.core.player

/**
 * 播放进度存储抽象。core 定义契约，Android 用 SharedPreferences、桌面用配置文件实现。
 */
interface ProgressStore {
    fun save(key: String, positionMs: Long, durationMs: Long)
    fun load(key: String): PlaybackProgress?
    fun clear(key: String)
}

data class PlaybackProgress(
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long = System.currentTimeMillis(),
) {
    /** 播完（剩余不足 3%）或异常短的位置不续播。 */
    fun resumable(): Boolean =
        durationMs > 0 && positionMs > 1000 && positionMs < durationMs * 0.97
}

/** 内存实现，供单测与无平台存储的场景使用。 */
class InMemoryProgressStore : ProgressStore {
    private val map = mutableMapOf<String, PlaybackProgress>()

    override fun save(key: String, positionMs: Long, durationMs: Long) {
        map[key] = PlaybackProgress(positionMs, durationMs)
    }

    override fun load(key: String): PlaybackProgress? = map[key]

    override fun clear(key: String) {
        map.remove(key)
    }
}
