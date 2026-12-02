package com.example.mediahub.core

import com.example.mediahub.core.model.PlayerContent
import com.example.mediahub.core.parse.MockParseResolver
import com.example.mediahub.core.parse.ParseDispatcher
import com.example.mediahub.core.parse.ParseMode
import com.example.mediahub.core.vod.MockSpider
import com.example.mediahub.core.vod.SearchService
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SearchParseTest {

    private val spider = MockSpider()

    @Test
    fun `search service normalizes keyword and keeps history`() {
        val service = SearchService(spider)
        val outcome = service.search("  花朵  ")
        assertEquals("花朵", outcome.keyword)
        assertEquals("ok", outcome.state)
        assertEquals(1, outcome.results.size)
        assertEquals("m1", outcome.results.first().id)
        assertEquals(listOf("花朵"), service.history)

        val empty = service.search("   ")
        assertEquals("empty", empty.state)
        assertTrue(empty.results.isEmpty())
        assertEquals(listOf("花朵"), service.history) // 空关键词不进历史
    }

    @Test
    fun `search matches category and deduplicates`() {
        val service = SearchService(spider)
        val byCategory = service.search("电影")
        assertEquals(2, byCategory.results.size)
        assertTrue(byCategory.results.all { it.category == "电影" })
    }

    @Test
    fun `direct line skips resolver`() {
        val dispatcher = ParseDispatcher()
        val content = PlayerContent(url = "direct://video", parse = 0)
        assertFalse(dispatcher.needParse(content, "线路1"))
        val result = dispatcher.dispatch(content, "线路1")
        assertEquals(ParseMode.DIRECT, result.mode)
        assertEquals("direct://video", result.url)
        assertEquals("direct", result.via)
    }

    @Test
    fun `VIP line triggers parse and resolver returns playable url`() {
        val dispatcher = ParseDispatcher()
        // 即使 parse=0，命中 VIP flag 也要解析
        val content = PlayerContent(url = "https://vip.example.com/parse?ep=e1", parse = 0)
        assertTrue(dispatcher.needParse(content, "VIP线路"))
        val result = dispatcher.dispatch(content, "VIP线路")
        assertEquals(ParseMode.JSON_API, result.mode)
        assertTrue(result.url.contains("testclip"))
        assertEquals("Mock VIP 解析器", result.via)
        assertEquals("https://vip.example.com/", result.headers["Referer"])
    }

    @Test
    fun `mock spider VIP line returns parse flag for resolver`() {
        val detail = spider.detailContent("t1")!!
        val vipLine = detail.lines.first { "VIP" in it.flag }
        val content = spider.playerContent(vipLine.flag, vipLine.episodes[0].url)
        assertEquals(1, content.parse)
        assertTrue(content.url.contains("vip.example.com"))

        val resolved = ParseDispatcher().dispatch(content, vipLine.flag)
        assertTrue(resolved.url.contains("testclip"))
        assertEquals(MockParseResolver().name, resolved.via)
    }
}
