package com.example.mediahub.core

import com.example.mediahub.core.player.EpisodeLine
import com.example.mediahub.core.player.EpisodeRef
import com.example.mediahub.core.player.PlaylistCodec
import com.example.mediahub.core.player.VodPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 剧集清单编解码。这份数据直接决定自动连播「第几集接第几集」，
 * 所以重点覆盖：往返一致、集顺序不能乱、缺线路的集要占位。
 */
class PlaylistCodecTest {

    private fun sample() = VodPlaylist(
        title = "凡人修仙传",
        episodes = listOf(
            EpisodeRef(
                "第01集",
                listOf(
                    EpisodeLine("默认", "https://a.example/1.m3u8"),
                    EpisodeLine("线路2", "https://b.example/1.m3u8?sign=abc&t=1"),
                ),
            ),
            // 这一集只有一条线路：位置必须保留，否则第03集会被当成第02集
            EpisodeRef("第02集", listOf(EpisodeLine("默认", "https://a.example/2.m3u8"))),
            EpisodeRef("第03集", emptyList()),
            EpisodeRef("第04集", listOf(EpisodeLine("VIP", "https://v.example/4.m3u8"))),
        ),
    )

    @Test
    fun `往返解码保持集顺序与线路`() {
        val decoded = PlaylistCodec.decode(PlaylistCodec.encode(sample()))
        assertNotNull(decoded)
        val playlist = requireNotNull(decoded)
        assertEquals("凡人修仙传", playlist.title)
        assertEquals(listOf("第01集", "第02集", "第03集", "第04集"), playlist.episodes.map { it.name })
        assertEquals(2, playlist.episodes[0].lines.size)
        assertEquals("线路2", playlist.episodes[0].lines[1].flag)
        // 带 query 的地址不能被截断
        assertEquals("https://b.example/1.m3u8?sign=abc&t=1", playlist.episodes[0].lines[1].url)
    }

    @Test
    fun `缺线路的集保留占位而不是被丢弃`() {
        val playlist = requireNotNull(PlaylistCodec.decode(PlaylistCodec.encode(sample())))
        assertEquals(4, playlist.episodes.size)
        assertTrue(playlist.episodes[2].lines.isEmpty())
        // 位置没错位：最后一集仍然是第 04 集
        assertEquals("第04集", playlist.episodes[3].name)
    }

    @Test
    fun `特殊字符不会破坏 JSON`() {
        val tricky = VodPlaylist(
            "片\"名\\带转义",
            listOf(EpisodeRef("第1集\t换行\n测试", listOf(EpisodeLine("默\"认", "https://x/1?a=\"b\"")))),
        )
        val playlist = requireNotNull(PlaylistCodec.decode(PlaylistCodec.encode(tricky)))
        assertEquals("片\"名\\带转义", playlist.title)
        assertEquals("第1集\t换行\n测试", playlist.episodes[0].name)
        assertEquals("默\"认", playlist.episodes[0].lines[0].flag)
        assertEquals("https://x/1?a=\"b\"", playlist.episodes[0].lines[0].url)
    }

    @Test
    fun `空串与非法 JSON 返回 null`() {
        assertNull(PlaylistCodec.decode(""))
        assertNull(PlaylistCodec.decode("   "))
        assertNull(PlaylistCodec.decode("not json"))
        assertNull(PlaylistCodec.decode("{\"episodes\":[]}"))
    }
}
