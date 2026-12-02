package com.example.mediahub.core

import com.example.mediahub.core.live.CatchupResolver
import com.example.mediahub.core.live.PlaylistParser
import com.example.mediahub.core.model.CatchupRule
import com.example.mediahub.core.model.Program
import com.example.mediahub.core.player.InMemoryProgressStore
import com.example.mediahub.core.player.PlaybackRouter
import com.example.mediahub.core.player.SourceType
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CatchupTest {

    private fun time(value: String): Long =
        SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("GMT+8")
        }.parse(value)!!.time

    private val program = Program(
        channelId = "CCTV1",
        title = "新闻联播",
        start = time("20261129200000"),
        end = time("20261129210000"),
    )

    @Test
    fun `default PLTV rule appends playseek with TVOD replace`() {
        val rule = CatchupRule() // 无 source，走默认
        val url = CatchupResolver.buildUrl("http://live.example.com/PLTV/ch1.m3u8", program, rule)
        assertEquals(
            "http://live.example.com/TVOD/ch1.m3u8?playseek=20261129200000-20261129210000",
            url,
        )
    }

    @Test
    fun `default rule rejects url without PLTV`() {
        assertNull(CatchupResolver.buildUrl("http://live.example.com/ch1.m3u8", program, CatchupRule()))
    }

    @Test
    fun `custom source expands utc and utcend tokens`() {
        val rule = CatchupRule(source = "http://replay.example.com/?s={utc}&e={utcend}")
        val url = CatchupResolver.buildUrl("http://live.example.com/ch1.m3u8", program, rule)
        val expectedStart = program.start / 1000
        val expectedEnd = program.end / 1000
        assertEquals("http://replay.example.com/?s=$expectedStart&e=$expectedEnd", url)
    }

    @Test
    fun `custom source expands begin and end format tokens`() {
        val rule = CatchupRule(source = "?playseek={(b)yyyyMMddHHmmss}-{(e)HHmmss}")
        val url = CatchupResolver.buildUrl("http://live.example.com/ch1.m3u8", program, rule)
        assertEquals("http://live.example.com/ch1.m3u8?playseek=20261129200000-210000", url)
    }

    @Test
    fun `type default returns source directly`() {
        val rule = CatchupRule(
            type = "default",
            source = "http://replay.example.com/{(b)yyyyMMdd}.m3u8",
        )
        val url = CatchupResolver.buildUrl("http://live.example.com/ch1.m3u8", program, rule)
        assertEquals("http://replay.example.com/20261129.m3u8", url)
    }

    @Test
    fun `append with existing query uses ampersand`() {
        val rule = CatchupRule(source = "?playseek={utc}")
        val url = CatchupResolver.buildUrl("http://live.example.com/ch1.m3u8?token=abc", program, rule)
        assertEquals("http://live.example.com/ch1.m3u8?token=abc&playseek=${program.start / 1000}", url)
    }

    @Test
    fun `canCatchup respects program end time and regex`() {
        val now = time("20261129213000")
        val rule = CatchupRule(source = "?s={utc}", regex = "/PLTV/")
        assertTrue(CatchupResolver.canCatchup("http://x/PLTV/ch1", rule, program.end, now))
        assertFalse(CatchupResolver.canCatchup("http://x/ch1", rule, program.end, now))
        // 节目还没结束，不允许回看
        assertFalse(CatchupResolver.canCatchup("http://x/PLTV/ch1", rule, program.end, time("20261129200000")))
    }

    @Test
    fun `playback router detects HLS progressive and unknown`() {
        assertEquals(SourceType.HLS, PlaybackRouter.detect("http://x/live.m3u8?token=1"))
        assertEquals(SourceType.PROGRESSIVE, PlaybackRouter.detect("http://x/movie.mp4"))
        assertEquals(SourceType.UNKNOWN, PlaybackRouter.detect("rtmp://x/live"))
        assertEquals(SourceType.PROGRESSIVE, PlaybackRouter.detect("android.resource://com.example.mediahub/raw/testclip"))
    }

    @Test
    fun `real Apple m3u8 url routes to HLS`() {
        val url = "https://devstreaming-cdn.apple.com/videos/streaming/examples/img_bipbop_adv_example_fmp4/master.m3u8"
        assertEquals(SourceType.HLS, PlaybackRouter.detect(url))
    }

    @Test
    fun `HLS playlist sample parses with real stream and local control`() {
        val channels = PlaylistParser.parse(MockData.mockPlaylistHls())
        assertEquals(2, channels.size)
        assertEquals("真流测试", channels.first().group)
        assertTrue(channels.first().primaryUrl.endsWith(".m3u8"))
        assertEquals(SourceType.HLS, PlaybackRouter.detect(channels.first().primaryUrl))
        assertEquals(SourceType.PROGRESSIVE, PlaybackRouter.detect(channels[1].primaryUrl))
    }

    @Test
    fun `progress store resumes only valid position`() {
        val store = InMemoryProgressStore()
        val key = PlaybackRouter.progressKey("http://x/movie.mp4")
        assertNull(store.load(key))

        store.save(key, 5000, 60000)
        assertTrue(store.load(key)!!.resumable())

        store.save(key, 200, 60000) // 太短不续播
        assertFalse(store.load(key)!!.resumable())

        store.save(key, 60000, 60000) // 播完不续播
        assertFalse(store.load(key)!!.resumable())

        store.clear(key)
        assertNull(store.load(key))
    }

    @Test
    fun `progress key stable across same url`() {
        assertEquals(
            PlaybackRouter.progressKey("http://x/movie.mp4"),
            PlaybackRouter.progressKey("http://x/movie.mp4"),
        )
        assertTrue(
            PlaybackRouter.progressKey("http://x/movie.mp4") !=
                PlaybackRouter.progressKey("http://x/other.mp4"),
        )
    }
}
