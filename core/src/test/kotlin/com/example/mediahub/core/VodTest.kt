package com.example.mediahub.core

import com.example.mediahub.core.vod.MockSpider
import com.example.mediahub.core.vod.PlayUrlParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class VodTest {

    @Test
    fun `TVBox play url format parses lines and episodes`() {
        val lines = PlayUrlParser.parseLines(
            playFrom = "线路1\$\$\$VIP线路",
            playUrl = "第1集\$url1#第2集\$url2\$\$\$第1集\$vip1",
        )
        assertEquals(2, lines.size)
        assertEquals("VIP线路", lines[1].flag)
        assertEquals(2, lines[0].episodes.size)
        assertEquals("第2集", lines[0].episodes[1].name)
        assertEquals("url2", lines[0].episodes[1].url)
        assertEquals("vip1", lines[1].episodes[0].url)
    }

    @Test
    fun `mock spider serves catalog detail and play chain`() {
        val spider = MockSpider()
        assertEquals(4, spider.homeContent().size)
        assertEquals(1, spider.categoryContent("电视剧").size)

        val detail = assertNotNull(spider.detailContent("t1"))
        assertEquals(2, detail.lines.size)
        assertEquals("第2集", detail.lines[0].episodes[1].name)

        val play = spider.playerContent(detail.lines[0].flag, detail.lines[0].episodes[0].url)
        assertEquals(0, play.parse)
        assertTrue(play.url.contains("testclip"))
    }

    @Test
    fun `search returns matching vods`() {
        val results = MockSpider().searchContent("四季")
        assertEquals(1, results.size)
        assertEquals("t1", results.first().id)
    }
}
