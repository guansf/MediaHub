package com.example.mediahub.core

import com.example.mediahub.core.history.WatchHistory
import com.example.mediahub.core.history.WatchKind
import com.example.mediahub.core.history.WatchRecord
import com.example.mediahub.core.model.Episode
import com.example.mediahub.core.model.Vod
import com.example.mediahub.core.model.VodLine
import com.example.mediahub.core.player.EpisodeRef
import com.example.mediahub.core.player.PlaylistBuilder
import com.example.mediahub.core.player.PlaylistCache
import com.example.mediahub.core.player.PlaylistMatcher
import com.example.mediahub.core.player.VodPlaylist
import com.example.mediahub.core.vod.VodDetail
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 自动连播的「找清单 / 找集数」这一层。
 *
 * 线上出过一次「播到最后一帧停在播放结束」：从首页续播时缓存的清单是另一部剧，
 * 单槽缓存被覆盖后匹配不上，引擎静默放弃。这组用例盯的就是那几个匹配口径。
 */
class PlaylistAutoNextTest {

    private fun list(title: String, vararg names: String) = VodPlaylist(
        title = title,
        episodes = names.map { EpisodeRef(it, emptyList()) },
    )

    @Test
    fun `cache picks the longest matching title`() {
        val cached = listOf("凡人修仙传", "凡人修仙传2", "晚酌的流派5：秋・冬篇")
        // 续播标题带集名，两部剧名的前缀都要能匹配上时，取更具体的那个
        assertEquals(
            "凡人修仙传2",
            PlaylistCache.pickTitle(cached, "凡人修仙传2 · 第03集"),
        )
        assertEquals(
            "凡人修仙传",
            PlaylistCache.pickTitle(cached, "凡人修仙传 · 第01集"),
        )
        assertNull(PlaylistCache.pickTitle(cached, "三体 · 第01集"))
    }

    @Test
    fun `cache touch keeps newest first and trims to slots`() {
        val slots = PlaylistCache.touch(listOf("A", "B", "C"), "B", slots = 3)
        assertEquals(listOf("B", "A", "C"), slots)
        val overflow = PlaylistCache.touch(listOf("A", "B", "C"), "D", slots = 3)
        assertEquals(listOf("D", "A", "B"), overflow)
        assertEquals(3, overflow.size)
    }

    @Test
    fun `matcher resolves episode index by longest name`() {
        val playlist = list("凡人修仙传", "第1集", "第11集", "第2集")
        // 「第1集」是「第11集」的前缀，不按长度择优选就会点第 11 集跳到第 1 集
        assertEquals(1, PlaylistMatcher.indexOf(playlist, "凡人修仙传 · 第11集"))
        assertEquals(0, PlaylistMatcher.indexOf(playlist, "凡人修仙传 · 第1集"))
        assertEquals(2, PlaylistMatcher.indexOf(playlist, "凡人修仙传 · 第2集"))
    }

    @Test
    fun `matcher refuses cross drama titles`() {
        val playlist = list("凡人修仙传", "第01集")
        assertEquals(-1, PlaylistMatcher.indexOf(playlist, "斗罗大陆 · 第01集"))
        assertEquals(-1, PlaylistMatcher.indexOf(playlist, ""))
    }

    @Test
    fun `builder keeps index alignment when a line misses an episode`() {
        val detail = VodDetail(
            vod = Vod(id = "1", name = "凡人修仙传", category = "国产剧"),
            lines = listOf(
                VodLine("优酷", (1..3).map { Episode("第0${it}集", "youku/$it") }),
                // 第二条线路只给了 1 集：后面两集缺失，占位要保留，集索引不能整体前移
                VodLine("奇艺", listOf(Episode("第01集", "iqiyi/1"))),
            ),
        )
        val playlist = PlaylistBuilder.from(detail)
        assertEquals("凡人修仙传", playlist.title)
        assertEquals(3, playlist.episodes.size)
        // 第 2 集只有优酷有，奇艺那一集缺失 → 只留一条线路，但集索引不能变
        assertEquals(1, playlist.episodes[1].lines.size)
        assertEquals("第02集", playlist.episodes[1].name)
        assertEquals("第03集", playlist.episodes[2].name)
        assertEquals(0, playlist.episodes[1].lines.count { it.flag == "奇艺" })
    }

    @Test
    fun `watch record keeps vod id through encode and decode`() {
        val history = WatchHistory()
        history.upsert(
            WatchRecord(
                key = "p_1",
                title = "凡人修仙传 · 第01集",
                url = "http://example.com/1.m3u8",
                kind = WatchKind.VOD,
                positionMs = 1_000L,
                durationMs = 2_000L,
                updatedAt = 10L,
                vodId = "165184",
            )
        )
        val restored = WatchHistory.decode(history.encode()).latest()
        assertEquals("165184", restored?.vodId)
    }

    @Test
    fun `old records without vod id still decode`() {
        val legacy = """[{"key":"p_1","title":"老记录","url":"http://example.com/a.m3u8",""" +
            """"kind":"VOD","pos":1,"dur":2,"at":3}]"""
        val restored = WatchHistory.decode(legacy).latest()
        assertEquals("老记录", restored?.title)
        assertTrue(restored?.vodId.orEmpty().isEmpty())
    }
}
