package com.example.mediahub.core

import com.example.mediahub.core.epg.EpgRepository
import com.example.mediahub.core.live.ChannelNormalizer
import com.example.mediahub.core.live.PlaylistParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CoreTest {

    @Test
    fun `M3U playlist parses into channels with groups`() {
        val channels = PlaylistParser.parseM3u(MockData.mockPlaylist())
        assertEquals(4, channels.size)
        assertEquals("央视频道", channels.first().group)
        assertTrue(channels.first().primaryUrl.contains("testclip"))
    }

    @Test
    fun `XMLTV programs match channel by normalized name`() {
        val channels = PlaylistParser.parseM3u(MockData.mockPlaylist())
        val epg = EpgRepository().apply { load(MockData.mockEpgXml()) }
        val programs = epg.programsFor(channels.first())
        assertEquals(5, programs.size)
        assertEquals("早间新闻", programs.first().title)
    }

    @Test
    fun `channel normalization bridges playlist and EPG naming`() {
        assertEquals("CCTV1", ChannelNormalizer.normalize("CCTV1综合"))
        assertEquals("HUNANTV", ChannelNormalizer.normalize("湖南卫视"))
    }
}
