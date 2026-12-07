package com.example.mediahub.core

import com.example.mediahub.core.history.WatchHistory
import com.example.mediahub.core.history.WatchKind
import com.example.mediahub.core.history.WatchRecord
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WatchHistoryTest {

    private fun record(
        url: String = "http://live.example.com/cctv1.m3u8",
        title: String = "CCTV1综合",
        kind: WatchKind = WatchKind.LIVE,
        pos: Long = 0L,
        dur: Long = 0L,
        at: Long = 1_000L,
    ) = WatchRecord(
        key = "p_" + url.hashCode().toString(16),
        title = title,
        url = url,
        kind = kind,
        positionMs = pos,
        durationMs = dur,
        updatedAt = at,
    )

    @Test
    fun `same url overwrites instead of stacking`() {
        val history = WatchHistory()
        history.upsert(record(pos = 1000, dur = 10000))
        history.upsert(record(pos = 5000, dur = 10000))
        assertEquals(1, history.size())
        assertEquals(5000, history.latest()!!.positionMs)
    }

    @Test
    fun `latest record moves to front`() {
        val history = WatchHistory()
        history.upsert(record(url = "http://a/1.m3u8", title = "A"))
        history.upsert(record(url = "http://a/2.m3u8", title = "B"))
        assertEquals("B", history.latest()!!.title)
        assertEquals(listOf("B", "A"), history.all().map { it.title })
    }

    @Test
    fun `capacity trims oldest`() {
        val history = WatchHistory(maxEntries = 3)
        (1..5).forEach { history.upsert(record(url = "http://a/$it.m3u8", title = "第${it}集")) }
        assertEquals(3, history.size())
        assertEquals(listOf("第5集", "第4集", "第3集"), history.all().map { it.title })
    }

    @Test
    fun `latest filters by kind`() {
        val history = WatchHistory()
        history.upsert(record(url = "http://a/vod.m3u8", title = "剧集", kind = WatchKind.VOD))
        history.upsert(record(url = "http://a/live.m3u8", title = "直播台", kind = WatchKind.LIVE))
        assertEquals("直播台", history.latest()!!.title)
        assertEquals("剧集", history.latest(WatchKind.VOD)!!.title)
        assertNull(history.latest(WatchKind.CATCHUP), "没有回看记录时不应返回别的类型")
    }

    @Test
    fun `resumable requires watched part and not finished`() {
        assertTrue(record(pos = 30_000, dur = 1_800_000).resumable())
        assertTrue(!record(pos = 500, dur = 1_800_000).resumable(), "刚点开就退出不该续播")
        assertTrue(!record(pos = 1_790_000, dur = 1_800_000).resumable(), "已播完不该续播")
        assertTrue(!record(pos = 30_000, dur = 0).resumable(), "直播没有时长，不续播")
    }

    @Test
    fun `percent and label`() {
        val r = record(pos = 750_000, dur = 1_500_000)
        assertEquals(50, r.percent())
        assertEquals("12:30 / 25:00", r.progressLabel())
        assertNull(record(pos = 1000, dur = 0).percent())
        assertEquals("直播", record(dur = 0).progressLabel())
    }

    @Test
    fun `encode decode round trip keeps order and fields`() {
        val history = WatchHistory()
        history.upsert(record(url = "http://a/2.m3u8", title = "第二集 \"引号\"", kind = WatchKind.VOD, pos = 120_000, dur = 2_400_000, at = 2000))
        history.upsert(record(url = "http://a/1.m3u8", title = "第一集", kind = WatchKind.VOD, pos = 60_000, dur = 2_400_000, at = 3000))

        val restored = WatchHistory.decode(history.encode())
        assertEquals(listOf("第一集", "第二集 \"引号\""), restored.all().map { it.title })
        assertEquals(60_000, restored.all()[0].positionMs)
        assertEquals(WatchKind.VOD, restored.all()[0].kind)
        assertEquals("http://a/1.m3u8", restored.all()[0].url)
    }

    @Test
    fun `broken json degrades to empty instead of throwing`() {
        assertEquals(0, WatchHistory.decode("").size())
        assertEquals(0, WatchHistory.decode("not json").size())
        assertEquals(0, WatchHistory.decode("""[{"url":]""").size())
    }

    @Test
    fun `entries without url are skipped`() {
        val json = """[{"key":"x","title":"没有地址","pos":1000},{"url":"http://a/ok.m3u8","title":"有地址"}]"""
        val restored = WatchHistory.decode(json)
        assertEquals(1, restored.size())
        assertEquals("有地址", restored.latest()!!.title)
    }

    @Test
    fun `remove and clear`() {
        val history = WatchHistory()
        history.upsert(record(url = "http://a/1.m3u8"))
        history.upsert(record(url = "http://a/2.m3u8"))
        history.remove(record(url = "http://a/1.m3u8").key)
        assertEquals(1, history.size())
        history.clear()
        assertEquals(0, history.size())
        assertNull(history.latest())
    }

    // ---- 首页「继续观看」的取数：按剧去重 + 放开条数 ----

    private fun vodRecord(
        title: String,
        vodId: String = "",
        url: String = title,
        pos: Long = 60_000L,
        dur: Long = 2_700_000L,
        kind: WatchKind = WatchKind.VOD,
    ) = WatchRecord(
        key = url,
        title = title,
        url = url,
        kind = kind,
        positionMs = pos,
        durationMs = dur,
        updatedAt = 1_000L,
        vodId = vodId,
    )

    @Test
    fun `同一部剧的多集只留最近一集`() {
        val history = WatchHistory()
        // upsert 头插：先看第 1 集，再看第 2 集，第 2 集在最前
        history.upsert(vodRecord("庆余年 · 第1集", vodId = "88", url = "ep1"))
        history.upsert(vodRecord("庆余年 · 第2集", vodId = "88", url = "ep2"))

        val picked = history.resumableBySeries(limit = 10)
        assertEquals(1, picked.size, "同一部剧的几集不能各占一条")
        assertEquals("庆余年 · 第2集", picked.first().title, "留下的是最近看的那一集")
    }

    @Test
    fun `老记录没有 vodId 时按剧名去重`() {
        val history = WatchHistory()
        history.upsert(vodRecord("狂飙 · 第1集", url = "a1"))
        history.upsert(vodRecord("狂飙 · 第2集", url = "a2"))
        history.upsert(vodRecord("漫长的季节 · 第4集", url = "b4"))

        assertEquals(
            listOf("漫长的季节 · 第4集", "狂飙 · 第2集"),
            history.resumableBySeries(limit = 10).map { it.title },
        )
    }

    @Test
    fun `不同剧全部保留且不再被截到三条`() {
        val history = WatchHistory()
        repeat(6) { i -> history.upsert(vodRecord("片子$i", vodId = "id$i", url = "u$i")) }

        val picked = history.resumableBySeries(limit = 10)
        assertEquals(6, picked.size)
        assertEquals("片子5", picked.first().title, "最近看的排最前")
    }

    @Test
    fun `超出上限按最近优先截断`() {
        val history = WatchHistory()
        repeat(15) { i -> history.upsert(vodRecord("片子$i", vodId = "id$i", url = "u$i")) }
        assertEquals(10, history.resumableBySeries(limit = 10).size)
    }

    @Test
    fun `看完的和刚点开的都不进继续观看`() {
        val history = WatchHistory()
        history.upsert(vodRecord("看完了", vodId = "a", pos = 2_700_000L, url = "u1"))
        history.upsert(vodRecord("刚点开", vodId = "b", pos = 500L, url = "u2"))
        history.upsert(vodRecord("看了一半", vodId = "c", pos = 1_200_000L, url = "u3"))
        history.upsert(vodRecord("直播", kind = WatchKind.LIVE, pos = 0L, dur = 0L, url = "u4"))

        assertEquals(listOf("看了一半"), history.resumableBySeries(limit = 10).map { it.title })
    }

    @Test
    fun `seriesKey 优先 vodId 再退回标题`() {
        assertEquals(
            vodRecord("某剧 · 第1集", vodId = "42", url = "x").seriesKey(),
            vodRecord("某剧 · 第9集", vodId = "42", url = "y").seriesKey(),
            "同 vodId 的两集必须同 key",
        )
        assertEquals(
            vodRecord("某剧 · 第1集", url = "x").seriesKey(),
            vodRecord("某剧 · 第9集", url = "y").seriesKey(),
            "老记录没有 vodId，退回标题前缀",
        )
        assertTrue(
            vodRecord("某剧", url = "x").seriesKey() != vodRecord("别的剧", url = "y").seriesKey(),
        )
    }
}
