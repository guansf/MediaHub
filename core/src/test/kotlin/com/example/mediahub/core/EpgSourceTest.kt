package com.example.mediahub.core

import com.example.mediahub.core.epg.EpgRepository
import com.example.mediahub.core.model.Channel
import java.util.Calendar
import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class EpgSourceTest {

    private val tz = TimeZone.getTimeZone("GMT+8")

    private fun todayAt(hour: Int, minute: Int = 0): Long = Calendar.getInstance(tz).apply {
        set(Calendar.HOUR_OF_DAY, hour)
        set(Calendar.MINUTE, minute)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun channel(name: String = "CCTV-1 综合") =
        Channel(id = "ch1", name = name, group = "央视", urls = listOf("http://live/cctv1.m3u8"))

    @Test
    fun jsonObjectShapeParses() {
        val start = todayAt(20, 0)
        val end = todayAt(21, 0)
        val json = """
            {
              "CCTV1": [
                {"start": $start, "end": $end, "title": "新闻联播"},
                {"start": $end, "end": ${end + 3600_000}, "title": "焦点访谈"}
              ]
            }
        """.trimIndent()
        val repo = EpgRepository()
        repo.load(json)
        val programs = repo.programsFor(channel())
        assertEquals(2, programs.size)
        assertEquals("新闻联播", programs[0].title)
        assertEquals(start, programs[0].start)
        assertEquals("焦点访谈", programs[1].title)
    }

    @Test
    fun jsonArrayShapeParses() {
        val start = todayAt(19, 0)
        val json = """
            [
              {"channel": "湖南卫视", "programs": [
                {"start": $start, "end": ${start + 1800_000}, "title": "晚间资讯"}
              ]}
            ]
        """.trimIndent()
        val repo = EpgRepository()
        repo.load(json)
        // 湖南卫视 经 ChannelNormalizer 归一为 HUNANTV
        val programs = repo.programsFor(channel("湖南卫视"))
        assertEquals(1, programs.size)
        assertEquals("晚间资讯", programs.first().title)
    }

    @Test
    fun jsonAcceptsEpochSeconds() {
        val startSec = todayAt(8, 0) / 1000
        val json = """{"CCTV1":[{"start": $startSec, "end": ${startSec + 3600}, "title": "早间新闻"}]}"""
        val repo = EpgRepository()
        repo.load(json)
        val p = repo.programsFor(channel()).first()
        assertEquals(todayAt(8, 0), p.start)
        assertEquals(todayAt(9, 0), p.end)
    }

    @Test
    fun jsonMissingEndFallsBackToDefaultDuration() {
        val start = todayAt(10, 0)
        val json = """{"CCTV1":[{"start": $start, "title": "未知时长节目"}]}"""
        val repo = EpgRepository()
        repo.load(json)
        val p = repo.programsFor(channel()).first()
        assertEquals(30 * 60 * 1000L, p.end - p.start)
    }

    @Test
    fun jsonStringTimeFormatsParse() {
        val json = """
            {"CCTV1":[
              {"start": "2026-11-29 20:00", "end": "2026-11-29 21:00", "title": "A"},
              {"start": "20261129210000", "end": "20261129220000", "title": "B"}
            ]}
        """.trimIndent()
        val repo = EpgRepository()
        repo.load(json)
        val programs = repo.programsFor(channel())
        assertEquals(2, programs.size)
        assertEquals("A", programs[0].title)
        assertEquals("B", programs[1].title)
        // 两条时间必须能被正确解析成 20:00 与 21:00 起（相差一小时）
        assertEquals(3600_000L, programs[1].start - programs[0].start)
    }

    @Test
    fun loadAutoDetectsXmlAndJson() {
        val start = todayAt(12, 0)
        val jsonRepo = EpgRepository().apply {
            load("""{"CCTV1":[{"start": $start, "end": ${start + 600_000}, "title": "午间新闻"}]}""")
        }
        assertTrue(jsonRepo.hasSchedule)
        assertEquals("午间新闻", jsonRepo.programsFor(channel()).first().title)

        val xmlRepo = EpgRepository().apply { load(MockData.mockEpgXml()) }
        assertTrue(xmlRepo.hasSchedule)
        assertTrue(xmlRepo.programsFor(channel()).isNotEmpty())
    }

    @Test
    fun multiDaySlicesByDayOffset() {
        val startToday = todayAt(20, 0)
        val startTomorrow = startToday + 24 * 3600 * 1000
        val json = """
            {"CCTV1":[
              {"start": $startToday, "end": ${startToday + 3600_000}, "title": "今天节目"},
              {"start": $startTomorrow, "end": ${startTomorrow + 3600_000}, "title": "明天节目"}
            ]}
        """.trimIndent()
        val repo = EpgRepository()
        repo.load(json)
        assertEquals(2, repo.availableDays().size)

        val today = repo.programsFor(channel(), 0)
        val tomorrow = repo.programsFor(channel(), 1)
        assertEquals(listOf("今天节目"), today.map { it.title })
        assertEquals(listOf("明天节目"), tomorrow.map { it.title })
        assertTrue(repo.programsFor(channel(), 5).isEmpty())
    }

    @Test
    fun currentOrNextPicksLiveProgramThenUpcoming() {
        val start = todayAt(0, 0)
        val repo = EpgRepository()
        repo.load(
            """
            {"CCTV1":[
              {"start": $start, "end": ${start + 3600_000}, "title": "节目1"},
              {"start": ${start + 3600_000}, "end": ${start + 7200_000}, "title": "节目2"}
            ]}
            """.trimIndent()
        )
        val live = assertNotNull(repo.currentOrNext(channel(), now = start + 1800_000))
        assertEquals("节目1", live.title)
        val upcoming = assertNotNull(repo.currentOrNext(channel(), now = start + 5400_000))
        assertEquals("节目2", upcoming.title)
    }

    @Test
    fun unknownChannelReturnsEmptyAndNoCrash() {
        val repo = EpgRepository()
        repo.load("""{"CCTV1":[{"start": ${todayAt(9, 0)}, "title": "x"}]}""")
        assertTrue(repo.programsFor(channel("某个不存在的频道")).isEmpty())
    }

    @Test
    fun malformedJsonDoesNotThrow() {
        val repo = EpgRepository().apply { load("{ this is not json ,,, ") }
        assertTrue(repo.availableDays().isEmpty())
    }
}
