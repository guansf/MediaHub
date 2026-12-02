package com.example.mediahub.core

import com.example.mediahub.core.live.PlaylistParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SubscribeTest {

    @Test
    fun `TXT parses genre groups and multi-line channels`() {
        val channels = PlaylistParser.parseTxt(MockData.mockPlaylistTxt())
        assertEquals(4, channels.size)
        assertEquals("央视频道", channels.first().group)
        // CCTV1综合 有两路：本地 + http，第二路是备用线路
        assertEquals(2, channels.first().urls.size)
        assertTrue(channels.first().primaryUrl.contains("testclip"))
        assertEquals("卫视频道", channels[2].group)
    }

    @Test
    fun `JSON parses normalized group structure`() {
        val channels = PlaylistParser.parseJson(MockData.mockPlaylistJson())
        assertEquals(4, channels.size)
        assertEquals("央视频道", channels.first().group)
        assertEquals(2, channels.first().urls.size)
        assertEquals("卫视频道", channels[2].group)
    }

    @Test
    fun `auto detect picks correct parser for all three formats`() {
        val m3u = PlaylistParser.parse(MockData.mockPlaylist())
        val txt = PlaylistParser.parse(MockData.mockPlaylistTxt())
        val json = PlaylistParser.parse(MockData.mockPlaylistJson())
        assertEquals(4, m3u.size)
        assertEquals(4, txt.size)
        assertEquals(4, json.size)
        // 三种格式归一后频道名与分组一致
        assertEquals(m3u.map { it.name }, txt.map { it.name })
        assertEquals(m3u.map { it.group }, json.map { it.group })
    }

    @Test
    fun `TXT skips comments and deduplicates urls and channels`() {
        val source = """
            #EXTVLCOPT:http-user-agent=Mozilla
            央视频道,#genre#
            CCTV1,http://a.m3u8#http://a.m3u8#http://b.m3u8
            CCTV1,http://c.m3u8
            ,http://bad.m3u8
            no-comma-line
        """.trimIndent()
        val channels = PlaylistParser.parseTxt(source)
        assertEquals(1, channels.size)
        assertEquals("CCTV1", channels.first().name)
        // a 去重 + b + c = 3 路
        assertEquals(3, channels.first().urls.size)
    }

    @Test
    fun `JSON tolerates channel key and name-as-group fallback`() {
        val source = """
            [{"name":"测试组","channel":[
                {"tvg-name":"CCTV1","urls":["http://a.m3u8"]}
            ]}]
        """.trimIndent()
        val channels = PlaylistParser.parseJson(source)
        assertEquals(1, channels.size)
        assertEquals("测试组", channels.first().group)
        assertEquals("CCTV1", channels.first().name)
    }

    @Test
    fun `malformed JSON falls back to empty instead of throwing`() {
        val channels = PlaylistParser.parseJson("{ not json ]")
        assertTrue(channels.isEmpty())
    }

    @Test
    fun `unrecognized text treated as TXT`() {
        val channels = PlaylistParser.parse("默认组,#genre#\nCCTV1,http://a.m3u8")
        assertEquals(1, channels.size)
        assertEquals("默认组", channels.first().group)
    }
}
