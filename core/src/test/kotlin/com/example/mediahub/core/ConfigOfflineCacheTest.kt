package com.example.mediahub.core

import com.example.mediahub.core.config.ConfigBlobStore
import com.example.mediahub.core.config.ConfigKind
import com.example.mediahub.core.config.ConfigRepository
import com.example.mediahub.core.config.MockConfigSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 配置落盘缓存 + 离线兜底。
 *
 * 重点是 `fromCache` 这个标记：界面要靠它说出「你现在看到的是旧配置」。
 * 只把数据兜回来但不说明来路，断网时会变成「站点都在，但片单永远加载不出来」的黑洞。
 */
class ConfigOfflineCacheTest {

    /** 内存版落盘存储：既能验证读写，又能模拟「进程重启后缓存还在」。 */
    private class MemoryStore : ConfigBlobStore {
        val files = mutableMapOf<String, String>()
        var writes = 0
        var failWrite = false

        override fun read(key: String): String? = files[key]

        override fun write(key: String, text: String) {
            if (failWrite) throw IllegalStateException("disk full")
            writes++
            files[key] = text
        }

        override fun remove(key: String) {
            files.remove(key)
        }
    }

    private fun ok(url: String): String = MockConfigSource.fetch(url)

    private fun offline(url: String): String = throw java.io.IOException("network unreachable: $url")

    @Test
    fun `首次加载联网成功并落盘`() {
        val store = MemoryStore()
        val repo = ConfigRepository(::ok, store)
        val state = repo.load(MockConfigSource.SINGLE_URL)

        assertFalse(state.fromCache)
        assertTrue(store.writes >= 1, "成功加载必须落盘，否则下次断网没有兜底")
        assertEquals(state.config.sites.size, repo.activeConfig.sites.size)
    }

    @Test
    fun `断网时用落盘缓存兜底并标记来源`() {
        val store = MemoryStore()
        // 第一次：联网成功，写入缓存
        ConfigRepository(::ok, store).load(MockConfigSource.SINGLE_URL)
        // 第二次：换一个「新进程」的仓库（内存缓存为空），网络全断
        val repo = ConfigRepository(::offline, store)
        val state = repo.load(MockConfigSource.SINGLE_URL)

        assertTrue(state.fromCache, "从缓存兜底时 fromCache 必须为 true")
        assertTrue(state.config.sites.isNotEmpty(), "兜底要给出可用的站点列表")
        assertEquals("直连单仓", state.config.sites.first().name)
    }

    @Test
    fun `断网且无缓存时如实抛错`() {
        val store = MemoryStore()
        val repo = ConfigRepository(::offline, store)
        assertFailsWith<java.io.IOException> {
            repo.load(MockConfigSource.SINGLE_URL)
        }
    }

    @Test
    fun `没有落盘存储时行为不变`() {
        val repo = ConfigRepository(::ok)
        val state = repo.load(MockConfigSource.SINGLE_URL)
        assertFalse(state.fromCache)
        assertEquals(ConfigKind.SINGLE, state.kind)
    }

    @Test
    fun `多仓集合断网时线路也走缓存`() {
        val store = MemoryStore()
        ConfigRepository(::ok, store).load(MockConfigSource.ROOT_URL)

        val log = mutableListOf<String>()
        val repo = ConfigRepository({ url ->
            log.add(url)
            offline(url)
        }, store)
        val state = repo.load(MockConfigSource.ROOT_URL)

        assertTrue(state.fromCache)
        assertEquals(ConfigKind.COLLECTION, state.kind)
        assertNotNull(state.activeLine)
        assertTrue(state.config.sites.isNotEmpty(), "线路配置也要能从缓存恢复")
        // 集合本身必须先试一次网络才知道真的离线，这一次是必要的；
        // 不能容忍的是线路再逐个去连 —— 每条各等一次超时，用户要白等十几秒 × 线路数
        assertEquals(
            listOf(MockConfigSource.ROOT_URL),
            log,
            "集合已判定离线后，线路不该再逐个联网等超时",
        )
    }

    @Test
    fun `落盘失败不影响本次加载`() {
        val store = MemoryStore().apply { failWrite = true }
        val repo = ConfigRepository(::ok, store)
        val state = repo.load(MockConfigSource.SINGLE_URL)

        assertFalse(state.fromCache, "写缓存失败不算加载失败")
        assertTrue(state.config.sites.isNotEmpty())
        assertEquals(0, store.writes)
    }

    @Test
    fun `清掉缓存后不再兜底`() {
        val store = MemoryStore()
        ConfigRepository(::ok, store).load(MockConfigSource.SINGLE_URL)
        store.remove(ConfigRepository.md5(MockConfigSource.SINGLE_URL))

        val repo = ConfigRepository(::offline, store)
        assertFailsWith<java.io.IOException> {
            repo.load(MockConfigSource.SINGLE_URL)
        }
    }

    @Test
    fun `联网成功时不吃旧缓存`() {
        val store = MemoryStore()
        store.files[ConfigRepository.md5(MockConfigSource.SINGLE_URL)] = """{"sites":[{"key":"stale","api":"http://stale"}]}"""
        val repo = ConfigRepository(::ok, store)
        val state = repo.load(MockConfigSource.SINGLE_URL)

        assertFalse(state.fromCache)
        assertEquals("直连单仓", state.config.sites.first().name, "网络可用时以网络为准，不能被旧缓存顶掉")
    }
}
