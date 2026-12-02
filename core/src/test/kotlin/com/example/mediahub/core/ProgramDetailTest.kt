package com.example.mediahub.core

import com.example.mediahub.core.live.ProgramDetailBuilder
import com.example.mediahub.core.model.Channel
import com.example.mediahub.core.model.Program
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProgramDetailTest {

    private val channel = Channel(
        id = "CCTV1",
        name = "CCTV1综合",
        group = "央视频道",
        urls = listOf("http://live.example.com/PLTV/cctv1.m3u8"),
        catchup = null,
    )

    private val plain = Channel(
        id = "Hunan",
        name = "湖南卫视",
        group = "卫视频道",
        urls = listOf("http://live.example.com/hunan.m3u8"),
    )

    private fun programs(startBase: Long = 1_000_000L): List<Program> = listOf(
        Program("CCTV1", "早间新闻", startBase, startBase + 3_600_000L),
        Program("CCTV1", "午间新闻", startBase + 3_600_000L, startBase + 7_200_000L),
        Program("CCTV1", "新闻联播", startBase + 7_200_000L, startBase + 9_000_000L),
    )

    @Test
    fun `live program is marked and indexed`() {
        val base = 1_000_000L
        val now = base + 3_700_000L // 落在第二档
        val detail = ProgramDetailBuilder.build(channel, programs(base), now, dayOffset = 0)

        assertEquals(3, detail.lines.size)
        assertEquals(1, detail.liveIndex)
        assertTrue(detail.lines[1].isLive)
        assertFalse(detail.lines[0].isLive)
        assertFalse(detail.lines[2].isLive)
        assertEquals("正在播出：午间新闻", detail.headline())
        assertEquals("午间新闻", detail.liveLine?.title)
    }

    @Test
    fun `start boundary counts as live but end boundary does not`() {
        val base = 1_000_000L
        val list = programs(base)

        val atStart = ProgramDetailBuilder.build(channel, list, base + 3_600_000L, 0)
        assertEquals(1, atStart.liveIndex, "now == start 应算直播中")

        val atEnd = ProgramDetailBuilder.build(channel, list, base + 7_200_000L, 0)
        assertEquals(2, atEnd.liveIndex, "now == end 应算下一档开始，不能算上一档")
    }

    @Test
    fun `non-today has no live marker`() {
        val base = 1_000_000L
        val detail = ProgramDetailBuilder.build(channel, programs(base), base + 3_700_000L, dayOffset = 1)
        assertNull(detail.liveIndex)
        detail.lines.forEach { assertFalse(it.isLive) }
        assertEquals("当日共 3 档节目", detail.headline())
        assertNull(detail.progress(base + 3_700_000L))
    }

    @Test
    fun `catchup only for finished programs on catchup-capable channel`() {
        val base = 1_000_000L
        val now = base + 3_700_000L
        val detail = ProgramDetailBuilder.build(channel, programs(base), now, 0)

        // 第一档已结束 + URL 含 /PLTV/ → 可回看
        assertTrue(detail.lines[0].canCatchup)
        // 第二档正在播、第三档未开始 → 不可回看
        assertFalse(detail.lines[1].canCatchup)
        assertFalse(detail.lines[2].canCatchup)
    }

    @Test
    fun `channel without catchup capability never offers catchup`() {
        val base = 1_000_000L
        val detail = ProgramDetailBuilder.build(plain, programs(base), base + 3_700_000L, 0)
        detail.lines.forEach { assertFalse(it.canCatchup) }
    }

    @Test
    fun `empty schedule degrades gracefully`() {
        val detail = ProgramDetailBuilder.build(channel, emptyList(), 1_000_000L, 0)
        assertTrue(detail.isEmpty)
        assertNull(detail.liveIndex)
        assertNull(detail.liveLine)
        assertNull(detail.progress(1_000_000L))
        assertEquals("当日暂无节目单", detail.headline())
    }

    @Test
    fun `progress is clamped into zero one`() {
        val base = 1_000_000L
        val start = base + 3_600_000L
        val end = base + 7_200_000L

        val mid = ProgramDetailBuilder.build(channel, programs(base), (start + end) / 2, 0)
        assertEquals(0.5f, mid.progress((start + end) / 2))

        // 极端时间也不越界
        val atStart = ProgramDetailBuilder.build(channel, programs(base), start, 0)
        assertEquals(0f, atStart.progress(start))
    }

    @Test
    fun `live index helper matches builder`() {
        val base = 1_000_000L
        val list = programs(base)
        assertEquals(0, ProgramDetailBuilder.liveIndex(list, base + 1L, 0))
        assertNull(ProgramDetailBuilder.liveIndex(list, base + 1L, 1))
        assertNull(ProgramDetailBuilder.liveIndex(emptyList(), base, 0))
    }
}
