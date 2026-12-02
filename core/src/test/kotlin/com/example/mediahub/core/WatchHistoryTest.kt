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
}
