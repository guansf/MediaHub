package com.example.mediahub.core

import com.example.mediahub.core.favorite.Favorite
import com.example.mediahub.core.favorite.FavoriteList
import com.example.mediahub.core.model.Vod
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 收藏 / 追剧的单测。
 *
 * 这一层真正要钉死的不是「能不能存下来」，而是**站点有没有参与标识**：
 * 采集站的 `vod_id` 都是小整数，不同站的 `id=1` 是两部不同的片。只按 vodId 去重的话，
 * 换源之后收藏夹里点开的是另一部剧 —— 不抛异常、不报错，只是安静地播错。
 */
class FavoriteListTest {

    private fun vod(id: String, name: String, category: String = "电影", year: String = "2026") =
        Vod(id = id, name = name, category = category, year = year, desc = "$name 的简介")

    @Test
    fun `收藏往返编码解码保持字段与顺序`() {
        val list = FavoriteList()
        list.upsert(Favorite.from(vod("1", "星际漫游"), "site-a", now = 100L))
        list.upsert(Favorite.from(vod("2", "城市夜色", "动作片", "2025"), "site-a", now = 200L))

        val decoded = FavoriteList.decode(list.encode())
        assertEquals(list.all(), decoded.all(), "字段与顺序都要一致（最新的排最前）")
        assertEquals("城市夜色", decoded.all().first().title)
    }

    @Test
    fun `同一个 vodId 在不同站点是两条收藏`() {
        val list = FavoriteList()
        list.upsert(Favorite.from(vod("1", "星际漫游"), "site-a"))
        list.upsert(Favorite.from(vod("1", "城市夜色"), "site-b"))

        assertEquals(2, list.size(), "站点不同就是不同的片，不能按 vodId 去重")
        assertEquals("星际漫游", list.find("site-a", "1")?.title)
        assertEquals("城市夜色", list.find("site-b", "1")?.title)
        assertEquals(1, list.onSite("site-a").size)
        assertEquals(1, list.onSite("site-b").size)
    }

    @Test
    fun `toggle 两次回到未收藏`() {
        val list = FavoriteList()
        val favorite = Favorite.from(vod("7", "城市夜色"), "demo")

        assertTrue(list.toggle(favorite), "第一次点是收藏")
        assertTrue(list.contains("demo", "7"))
        assertFalse(list.toggle(favorite), "第二次点是取消")
        assertFalse(list.contains("demo", "7"))
        assertEquals(0, list.size())
    }

    @Test
    fun `重复收藏不堆叠且移到最前`() {
        val list = FavoriteList()
        list.upsert(Favorite.from(vod("1", "A"), "demo", now = 1L))
        list.upsert(Favorite.from(vod("2", "B"), "demo", now = 2L))
        list.upsert(Favorite.from(vod("1", "A"), "demo", now = 3L))

        assertEquals(2, list.size(), "同一个 key 只留一条")
        assertEquals("A", list.all().first().title, "再收藏一次应该回到最前")
    }

    @Test
    fun `超出上限裁掉最旧的`() {
        val list = FavoriteList(maxEntries = 3)
        repeat(5) { index -> list.upsert(Favorite.from(vod("$index", "片$index"), "demo", now = index.toLong())) }

        assertEquals(3, list.size())
        assertEquals(listOf("片4", "片3", "片2"), list.all().map { it.title })
    }

    @Test
    fun `坏 JSON 返回空表而不是抛异常`() {
        assertEquals(0, FavoriteList.decode("{不是数组").size())
        assertEquals(0, FavoriteList.decode("").size())
        assertEquals(0, FavoriteList.decode("{}").size())
    }

    @Test
    fun `单条坏记录只丢那一条`() {
        val json = """[
            {"site":"demo","vod":"1","title":"好的","cat":"电影","year":"2026","at":10},
            {"site":"demo","vod":"","title":"缺 id"},
            {"site":"demo","vod":"2","title":""},
            {"site":"demo","vod":"3","title":"也好的","cat":"剧集","year":"2025","at":20}
        ]"""
        val decoded = FavoriteList.decode(json)

        // JSON 里第一条是最新的（与 encode 的写入顺序一致）：好的(10) 比 也好的(20) 早，
        // 但既然它写在前面，就该被当成较新的那条。这里只关心「坏条目跳过、顺序不乱」。
        assertEquals(listOf("好的", "也好的"), decoded.all().map { it.title }, "残缺条目跳过，其余照常")
    }

    @Test
    fun `noteEpisode 只更新已收藏的条目`() {
        val list = FavoriteList()
        list.upsert(Favorite.from(vod("1", "星际漫游"), "demo"))

        assertFalse(list.noteEpisode("demo", "9", "第1集", "http://x/9"), "没收藏过的片不该被顺手记进去")
        assertEquals(1, list.size())

        assertTrue(list.noteEpisode("demo", "1", "第3集", "http://x/1e3"))
        val saved = list.find("demo", "1")!!
        assertEquals("第3集", saved.lastEpisode)
        assertEquals("http://x/1e3", saved.lastUrl)
        assertTrue(saved.hasProgress)
    }

    @Test
    fun `追剧信息能随收藏一起落盘`() {
        val list = FavoriteList()
        list.upsert(Favorite.from(vod("1", "星际漫游"), "demo", now = 5L))
        list.noteEpisode("demo", "1", "第3集", "http://x/1e3")

        val decoded = FavoriteList.decode(list.encode()).find("demo", "1")!!
        assertEquals("第3集", decoded.lastEpisode)
        assertEquals("http://x/1e3", decoded.lastUrl)
        assertEquals(5L, decoded.addedAt)
    }

    @Test
    fun `标题里的引号和换行不会破坏格式`() {
        val weird = vod("1", "他说\"走\"吧\n第二行")
        val list = FavoriteList()
        list.upsert(Favorite.from(weird, "demo"))

        val decoded = FavoriteList.decode(list.encode()).find("demo", "1")
        assertEquals(weird.name, decoded?.title)
    }

    @Test
    fun `取消收藏后查不到`() {
        val list = FavoriteList()
        list.upsert(Favorite.from(vod("1", "星际漫游"), "demo"))
        list.remove("demo", "1")

        assertNull(list.find("demo", "1"))
        assertEquals(0, list.size())
        assertEquals(0, FavoriteList.decode(list.encode()).size(), "落盘内容里也不能残留")
    }
}
