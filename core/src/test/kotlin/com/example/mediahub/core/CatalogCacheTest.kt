package com.example.mediahub.core

import com.example.mediahub.core.model.Vod
import com.example.mediahub.core.vod.CatalogCache
import com.example.mediahub.core.vod.CatalogLoad
import com.example.mediahub.core.vod.CatalogOrigin
import com.example.mediahub.core.vod.CatalogSnapshot
import com.example.mediahub.core.vod.CatalogStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CatalogCacheTest {

    /** 内存 store，按 siteId 分槽；顺便记录写入次数，用来断言「空结果没有冲掉旧快照」。 */
    private class MemStore(initial: String? = null, initialSiteId: String = "") : CatalogStore {
        private val slots = mutableMapOf<String, String>()
        val writes = mutableListOf<Pair<String, String>>()

        init {
            if (initial != null) slots[initialSiteId] = initial
        }

        override fun read(siteId: String): String? = slots[siteId]
        override fun write(siteId: String, text: String) {
            writes += siteId to text
            slots[siteId] = text
        }
    }

    private fun vod(id: String, name: String, category: String = "电影") =
        Vod(id = id, name = name, category = category)

    private val site = "REAL:https://api.example.com/provide/vod/"

    // --- 编解码 ---

    @Test
    fun `快照编解码往返，含中文与特殊字符`() {
        val items = listOf(
            vod("1", "流浪地球 2", "科幻片"),
            Vod(
                id = "2",
                name = "他说\"随便看看\"",
                category = "剧情",
                desc = "第一行\n第二行\\反斜杠",
                year = "2024",
                pic = "https://img.example.com/a.jpg",
            ),
        )
        val snap = CatalogSnapshot(site, items, savedAt = 1_733_000_000_000L)
        val back = CatalogSnapshot.decode(snap.encode(), expectSiteId = site)

        assertTrue(back != null, "编解码不该失败")
        assertEquals(site, back.siteId)
        assertEquals(1_733_000_000_000L, back.savedAt)
        assertEquals(2, back.items.size)
        assertEquals("流浪地球 2", back.items[0].name)
        assertEquals("他说\"随便看看\"", back.items[1].name, "引号要能原样回来")
        assertEquals("第一行\n第二行\\反斜杠", back.items[1].desc, "换行与反斜杠要能原样回来")
        assertEquals("https://img.example.com/a.jpg", back.items[1].pic)
    }

    @Test
    fun `缺 id 或 name 的条目直接跳过`() {
        val json = """
            {"siteId":"$site","savedAt":1,"items":[
              {"id":"","name":"没有 id"},
              {"id":"9","name":""},
              {"id":"3","name":"正常"}
            ]}
        """.trimIndent()
        val snap = CatalogSnapshot.decode(json, expectSiteId = site)
        assertTrue(snap != null)
        assertEquals(1, snap.items.size)
        assertEquals("正常", snap.items[0].name)
    }

    @Test
    fun `坏 JSON 返回 null 而不是抛异常`() {
        assertNull(CatalogSnapshot.decode("{截断了", expectSiteId = site))
        assertNull(CatalogSnapshot.decode("", expectSiteId = site))
    }

    @Test
    fun `siteId 对不上的快照视为没有缓存`() {
        val encoded = CatalogSnapshot(site, listOf(vod("1", "某片")), 1_000L).encode()
        assertNull(
            CatalogSnapshot.decode(encoded, expectSiteId = "REAL:https://other.example.com/"),
            "别的站的片单绝不能当成这个站的显示出来",
        )
        // 不传 expectSiteId 时不做校验（自测/排查用）
        assertEquals(1, CatalogSnapshot.decode(encoded)?.items?.size)
    }

    // --- 成功路径 ---

    @Test
    fun `网络成功时落盘并标记来源为 NETWORK`() {
        val store = MemStore()
        var now = 5_000L
        val cache = CatalogCache(store) { now }
        val items = listOf(vod("1", "流浪地球 2"))

        val load = cache.onLoaded(site, items)

        assertEquals(CatalogOrigin.NETWORK, load.origin)
        assertFalse(load.fromCache)
        assertNull(load.error)
        assertEquals(1, load.items.size)
        assertEquals(2, store.writes.size)

        // 落盘时间戳就是当时那一刻
        val snap = CatalogSnapshot.decode(store.writes.first { it.first == site }.second, expectSiteId = site)
        assertEquals(5_000L, snap?.savedAt)

        // 换个时刻失败，年龄按差值算
        now = 3_605_000L
        val fallback = cache.onFailed(site, "timeout")
        assertTrue(fallback.fromCache)
        assertEquals(3_600_000L, fallback.ageMillis)
        assertEquals("1 小时前", fallback.ageLabel())
    }

    @Test
    fun `空结果不落盘但回退旧快照，冷启动不会一片空白`() {
        val store = MemStore()
        var now = 1_000L
        val cache = CatalogCache(store) { now }
        cache.onLoaded(site, listOf(vod("1", "旧片")))
        assertEquals(2, store.writes.size)

        now += 5 * 60_000L
        val load = cache.onLoaded(site, emptyList())

        // 站点「正常返回空列表」也要显示上次能用的片单，
        // 不能因为没抛异常就不查快照——那正是退出重进后热门空白的原因。
        assertEquals(1, load.items.size)
        assertEquals("旧片", load.items[0].name)
        assertEquals(CatalogOrigin.CACHE, load.origin)
        assertTrue(load.fromCache, "来源要标成缓存，界面才能如实标注")
        assertEquals(5 * 60_000L, load.ageMillis)
        assertEquals("站点暂时没有返回片单", load.error)
        assertEquals(1, store.writes.count { it.first == site }, "空结果不该冲掉上一份能用的快照")
        assertFalse(load.failed, "有快照就不算彻底失败")
    }

    @Test
    fun `固定槽供冷启动秒显，不必等 siteId`() {
        val store = MemStore()
        var now = 1_000L
        val cache = CatalogCache(store) { now }
        cache.onLoaded(site, listOf(vod("1", "上次看的片单")))

        now += 3 * 60_000L
        val boot = cache.peekLatest()

        assertTrue(boot != null, "成功拉过片单就该留一份供冷启动显示")
        assertEquals(1, boot.items.size)
        assertEquals("上次看的片单", boot.items[0].name)
        assertTrue(boot.fromCache)
        assertEquals(3 * 60_000L, boot.ageMillis)
        assertNull(boot.error)
        assertEquals(2, store.writes.size, "站点槽 + 固定槽各写一份")
    }

    @Test
    fun `从没成功过时固定槽返回空`() {
        assertNull(CatalogCache(MemStore()) { 1L }.peekLatest())
    }

    @Test
    fun `空结果且没有快照时如实报错`() {
        val load = CatalogCache(MemStore()) { 1L }.onLoaded(site, emptyList())

        assertTrue(load.failed)
        assertEquals(0, load.items.size)
        assertEquals("站点暂时没有返回片单", load.error)
    }

    @Test
    fun `空结果撞上 PoW 验证页时给出明确提示`() {
        var probes = 0
        val cache = CatalogCache(MemStore(), powProbe = { probes++; true }) { 1L }

        val load = cache.onLoaded(site, emptyList())

        assertTrue(load.failed)
        assertEquals(CatalogCache.POW_MESSAGE, load.error)
        assertEquals(1, probes, "每次空片单只消费一次标记，不能在后续刷新里反复误报")
    }

    @Test
    fun `非空片单不消费 PoW 标记`() {
        var probes = 0
        val cache = CatalogCache(MemStore(), powProbe = { probes++; true }) { 1L }

        val load = cache.onLoaded(site, listOf(vod("1", "某片")))

        assertEquals(1, load.items.size)
        assertNull(load.error)
        assertEquals(0, probes, "成功拿到片单时不该动 PoW 标记")
    }

    @Test
    fun `写盘失败不影响本次显示`() {
        val broken = object : CatalogStore {
            override fun read(siteId: String): String? = null
            override fun write(siteId: String, text: String) = throw IllegalStateException("磁盘满")
        }
        val load = CatalogCache(broken) { 1L }.onLoaded(site, listOf(vod("1", "某片")))
        assertEquals(1, load.items.size)
        assertEquals(CatalogOrigin.NETWORK, load.origin)
    }

    // --- 失败与回退 ---

    @Test
    fun `网络失败时回退快照，带上年龄与原因`() {
        val store = MemStore()
        var now = 1_000_000L
        val cache = CatalogCache(store) { now }
        cache.onLoaded(site, listOf(vod("1", "流浪地球 2"), vod("2", "第二部")))

        now += 11 * 60_000L
        val load = cache.onFailed(site, "Unable to resolve host \"api.ffzyapi.com\"")

        assertTrue(load.fromCache)
        assertEquals(CatalogOrigin.CACHE, load.origin)
        assertEquals(2, load.items.size)
        assertEquals(11L * 60_000L, load.ageMillis)
        assertEquals("11 分钟前", load.ageLabel())
        assertEquals("Unable to resolve host \"api.ffzyapi.com\"", load.error, "原因要带出去，界面才能解释为什么是旧列表")
        assertFalse(load.failed, "有快照就不算彻底失败")
    }

    @Test
    fun `没有快照时失败态给出原因，界面据此报错`() {
        val load = CatalogCache(MemStore()) { 1L }.onFailed(site, "timeout")

        assertTrue(load.failed)
        assertFalse(load.fromCache)
        assertEquals(0, load.items.size)
        assertEquals("timeout", load.error)
    }

    @Test
    fun `原因为空时给默认文案`() {
        val load = CatalogCache(MemStore()) { 1L }.onFailed(site, "   ")
        assertTrue(load.failed)
        assertEquals("片单拉取失败", load.error)
    }

    @Test
    fun `快照损坏时按没有缓存处理`() {
        val store = MemStore("{半截", site)
        val load = CatalogCache(store) { 1L }.onFailed(site, "timeout")
        assertTrue(load.failed, "坏快照不能冒充可用缓存")
        assertEquals(0, load.items.size)
    }

    @Test
    fun `读盘抛异常时也按没有缓存处理`() {
        val broken = object : CatalogStore {
            override fun read(siteId: String): String? = throw IllegalStateException("读盘炸了")
            override fun write(siteId: String, text: String) = Unit
        }
        val load = CatalogCache(broken) { 1L }.onFailed(site, "timeout")
        assertTrue(load.failed)
    }

    @Test
    fun `不同站点的缓存互不串用`() {
        val store = MemStore()
        val cache = CatalogCache(store) { 1_000L }
        val other = "REAL:https://b.example.com/api.php/provide/vod/"

        cache.onLoaded(site, listOf(vod("1", "A 站的片")))
        // 换到 B 站，B 站没写过缓存
        assertTrue(cache.onFailed(other, "timeout").failed, "B 站不该捡到 A 站的片单")
    }

    @Test
    fun `年龄分档文案`() {
        fun label(age: Long) = CatalogLoad(
            items = listOf(vod("1", "片")),
            origin = CatalogOrigin.CACHE,
            ageMillis = age,
        ).ageLabel()
        assertEquals("刚刚", label(30_000L))
        assertEquals("59 分钟前", label(59 * 60_000L + 59_000L))
        assertEquals("1 小时前", label(60 * 60_000L))
        assertEquals("23 小时前", label(23 * 3_600_000L))
        assertEquals("2 天前", label(2 * 86_400_000L))
    }
}
