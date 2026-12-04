package com.example.mediahub.core

import com.example.mediahub.core.config.ConfigKind
import com.example.mediahub.core.config.ConfigRepository
import com.example.mediahub.core.config.Json
import com.example.mediahub.core.config.MockConfigSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConfigTest {

    @Test
    fun `JSON parser handles nested config structures`() {
        val obj = Json.asObject(Json.parse(MockConfigSource.LINE_A_CONFIG))
        val sites = Json.asArray(obj["sites"])
        assertEquals(3, sites.size)
        val first = Json.asObject(sites[0])
        assertEquals("a_movie", Json.str(first["key"]))
        assertEquals(1, Json.int(first["type"]))
        assertTrue(Json.bool(first["searchable"]))
        assertEquals("VIP", Json.str(Json.asArray(obj["flags"])[0]))
    }

    @Test
    fun `root with urls but no sites is recognized as collection`() {
        val repo = ConfigRepository(::mockFetch)
        val state = repo.load(MockConfigSource.ROOT_URL)
        assertEquals(ConfigKind.COLLECTION, state.kind)
        assertEquals(3, state.lineCount)
        assertEquals("主线A", state.activeLine?.name)
        assertEquals("A站电影", state.config.sites.first().name)
        assertEquals(3, state.config.sites.size)
        assertEquals(listOf("VIP"), state.config.flags)
    }

    @Test
    fun `switching lines reloads config with visible site changes`() {
        val repo = ConfigRepository(::mockFetch)
        repo.load(MockConfigSource.ROOT_URL)

        val b = repo.switchLine(1)
        assertEquals("备用B", b.activeLine?.name)
        assertEquals(2, b.config.sites.size)
        assertEquals("B站精选", b.config.sites.first().name)
        assertEquals(3, b.config.sites.first().type)
        assertEquals("spider.b.js", b.config.spider)
        assertEquals(listOf("VIP", "会员"), b.config.flags)

        val c = repo.switchLineByName("测试C")
        assertEquals("测试C", c.activeLine?.name)
        assertEquals(1, c.config.sites.size)
        assertEquals("C站单点", c.config.sites.first().name)
        assertTrue(c.config.flags.isEmpty())
    }

    @Test
    fun `configs are cached by url md5`() {
        val repo = ConfigRepository(::mockFetch)
        repo.load(MockConfigSource.ROOT_URL)
        assertEquals(1, repo.cachedKeys.size)

        repo.switchLine(1)
        assertEquals(2, repo.cachedKeys.size)

        // 切回 A 应命中缓存，不重复 fetch（fetch 计数不增加由 fetchLog 验证）
        repo.switchLine(0)
        assertEquals(2, repo.cachedKeys.size)
        assertEquals(fetchLog.count { it == MockConfigSource.LINE_A }, 1)

        fetchLog.clear()
    }

    @Test
    fun `single config without urls is recognized as SINGLE`() {
        val repo = ConfigRepository(::mockFetch)
        val state = repo.load(MockConfigSource.SINGLE_URL)
        assertEquals(ConfigKind.SINGLE, state.kind)
        assertTrue(state.lines.isEmpty())
        assertNull(state.activeLine)
        assertEquals("直连单仓", state.config.sites.first().name)
    }

    @Test
    fun `md5 of url is stable and distinct`() {
        val a = ConfigRepository.md5(MockConfigSource.LINE_A)
        val b = ConfigRepository.md5(MockConfigSource.LINE_B)
        assertEquals(32, a.length)
        assertFalse(a == b)
        assertEquals(a, ConfigRepository.md5(MockConfigSource.LINE_A))
    }

    @Test
    fun `config self reported name becomes title`() {
        // 配置顶层写了 name/title 就以它为准：这是作者给这份源起的名字，
        // 比从域名猜的准；没写时留空，由界面按地址推导。
        val withName = ConfigRepository(fetcher = { """{"name":"我的影视仓","sites":[]}""" }).load("http://a.test/tv")
        assertEquals("我的影视仓", withName.config.title)

        val withTitle = ConfigRepository(fetcher = { """{"title":"备用标题","sites":[]}""" }).load("http://b.test/tv")
        assertEquals("备用标题", withTitle.config.title)

        val plain = ConfigRepository(fetcher = { """{"sites":[]}""" }).load("http://c.test/tv")
        assertEquals("", plain.config.title)
    }

    private val fetchLog = mutableListOf<String>()
    private fun mockFetch(url: String): String {
        fetchLog.add(url)
        return MockConfigSource.fetch(url)
    }
}
