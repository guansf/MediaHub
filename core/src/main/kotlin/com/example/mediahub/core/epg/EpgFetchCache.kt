package com.example.mediahub.core.epg

/**
 * EPG 响应缓存：按展开后的 URL 缓存原始响应文本，避免二次进入重复请求。
 *
 * 与 jar 缓存策略保持一致的做法：
 * - 带 TTL，过期后重新拉取；
 * - `ttlMs < 0` 表示强制重验（忽略命中），便于手动刷新；
 * - 过期但拉取失败时可取回 [stale] 做离线兜底。
 *
 * 纯内存实现，不碰网络与磁盘，可在 JVM 单测完整覆盖；平台层只需在
 * 拿到响应后调用 [put]，请求前调用 [get]。
 */
class EpgFetchCache(private val defaultTtlMs: Long = DEFAULT_TTL_MS) {

    private data class Entry(val body: String, val savedAt: Long, val ttlMs: Long)

    private val store = mutableMapOf<String, Entry>()

    /** 命中（且未过期）返回响应体；否则 null。ttlMs<0 强制重验。 */
    @JvmOverloads
    fun get(url: String, ttlMs: Long = defaultTtlMs, now: Long = System.currentTimeMillis()): String? {
        if (ttlMs < 0) return null
        val entry = store[url] ?: return null
        return if (now - entry.savedAt < entry.ttlMs) entry.body else null
    }

    /** 写入响应体。ttlMs<0 时用构造时的默认 TTL。 */
    @JvmOverloads
    fun put(url: String, body: String, ttlMs: Long = defaultTtlMs, now: Long = System.currentTimeMillis()) {
        store[url] = Entry(body, now, if (ttlMs < 0) defaultTtlMs else ttlMs)
    }

    /** 取过期缓存做离线兜底；不检查 TTL，只要曾存过就返回。 */
    fun stale(url: String): String? = store[url]?.body

    fun invalidate(url: String) {
        store.remove(url)
    }

    fun clear() = store.clear()

    val size: Int get() = store.size

    companion object {
        const val DEFAULT_TTL_MS = 30L * 60 * 1000
    }
}
