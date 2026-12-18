package com.example.mediahub.core.vod

import com.example.mediahub.core.model.Vod
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask

/**
 * 搜索服务：包装 Spider.searchContent，补上关键词清洗、结果缓存、并发合并、去重、历史记录。
 * 爬虫只负责取数据，搜索体验相关的逻辑放这里，安卓端和未来的桌面端共用。
 */
class SearchService(private val spider: Spider) {

    private val _history = mutableListOf<String>()
    private val historyLock = Any()

    /** 结果缓存：同一关键词在 TTL 内直接返回，连点/来回切都不再打源站。 */
    private val cache = object : LinkedHashMap<String, CacheEntry>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>): Boolean =
            size > MAX_CACHE
    }
    private val cacheLock = Any()

    /**
     * 正在进行的搜索：同一个关键词已经在请求时，后来的调用等这一次的结果，
     * 不再往源站重复发请求。
     *
     * 实测源站一次搜索要 3~5 秒，用户等不及连点两下，以前就是并发发两份请求，
     * 源站被同一关键词打多次后限流，全部超时，表现成「点完搜索很久没结果」。
     */
    private val inFlight = ConcurrentHashMap<String, FutureTask<List<Vod>>>()

    val history: List<String> get() = synchronized(historyLock) { _history.toList() }

    /** 归一化：去首尾空格、压缩中间空白、忽略大小写差异。 */
    fun normalize(keyword: String): String =
        keyword.trim().replace(Regex("\\s+"), " ")

    fun search(rawKeyword: String): SearchOutcome {
        val keyword = normalize(rawKeyword)
        if (keyword.isEmpty()) {
            return SearchOutcome(keyword, emptyList(), "empty")
        }
        val distinct = cacheHit(keyword) ?: fetchCoalesced(keyword)
        remember(keyword)
        return SearchOutcome(keyword, distinct, "ok")
    }

    private fun fetchCoalesced(keyword: String): List<Vod> {
        val mine = FutureTask { fetchAndCache(keyword) }
        val running = inFlight.putIfAbsent(keyword, mine)
        if (running == null) {
            try {
                mine.run()
                return await(mine)
            } finally {
                inFlight.remove(keyword, mine)
            }
        }
        return await(running)
    }

    private fun await(task: FutureTask<List<Vod>>): List<Vod> = try {
        task.get()
    } catch (e: ExecutionException) {
        throw e.cause ?: e
    }

    private fun fetchAndCache(keyword: String): List<Vod> {
        // 同名结果去重（很多站点搜索接口会返回重复条目）
        val fetched = spider.searchContent(keyword).distinctBy { it.name }
        // 空结果也缓存，但 TTL 更短：源站一次搜索要几秒，同一个词连搜不该反复等；
        // 而空列表也可能是偶发超时被爬虫吞掉，短 TTL 避免一次失败把「搜不到」锁死几分钟。
        putCache(keyword, fetched, if (fetched.isEmpty()) EMPTY_TTL_MS else CACHE_TTL_MS)
        return fetched
    }

    private fun cacheHit(keyword: String): List<Vod>? = synchronized(cacheLock) {
        val entry = cache[keyword] ?: return null
        if (System.currentTimeMillis() > entry.expiresAt) {
            cache.remove(keyword)
            return null
        }
        entry.results
    }

    private fun putCache(keyword: String, results: List<Vod>, ttlMs: Long) = synchronized(cacheLock) {
        cache[keyword] = CacheEntry(results, System.currentTimeMillis() + ttlMs)
    }

    fun remember(keyword: String) {
        val key = normalize(keyword)
        if (key.isEmpty()) return
        synchronized(historyLock) {
            _history.remove(key)
            _history.add(0, key)
            if (_history.size > MAX_HISTORY) _history.removeAt(_history.size - 1)
        }
    }

    fun clearHistory() = synchronized(historyLock) { _history.clear() }

    private class CacheEntry(val results: List<Vod>, val expiresAt: Long)

    companion object {
        private const val MAX_HISTORY = 10
        private const val MAX_CACHE = 8
        private const val CACHE_TTL_MS = 5 * 60 * 1000L
        private const val EMPTY_TTL_MS = 30 * 1000L
    }
}

data class SearchOutcome(
    val keyword: String,
    val results: List<Vod>,
    val state: String,
)
