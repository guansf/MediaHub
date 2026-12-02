package com.example.mediahub.core

import com.example.mediahub.core.live.TvBoxConfig
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 影视仓配置地址解析。
 *
 * 样本照着真实源 `http://www.饭太硬.net/tv` 的结构造：JPEG 头 + base64 JSON，
 * JSON 里带 `//` 注释行，lives 里几条直播源各有自己的 UA。
 */
class TvBoxConfigTest {

    private val configJson = """
        {
        "spider": "https://example.com/spider.jar;md5;abc",
        "wallpaper": "https://example.com/w.jpg",
        //{"key":"原创","name":"原创┃不卡","type":3,"api":"csp_YCyzGuard"},
        "sites":[
        {"key":"点我切源","name":"片单","type":3,"api":"csp_DouDouGuard"}
        ],
        "lives":[
        {"name":"综合","type":0,"url":"http://203.0.113.10:14888/TV/iptv.php","ua":"bingcha/1.1 (mianfeifenxiang)","playerType":2},
        {"name":"虎牙一起看","type":0,"url":"https://example.org/huyayqk.m3u","playerType":2,"timeout":10,"ua":"okHttp/Mod-1.5.0.0"}
        ]
        }
    """.trimIndent()

    @Test
    fun `extract plain json keeps body from first brace`() {
        val json = TvBoxConfig.extractJson(configJson.toByteArray())
        assertNotNull(json)
        assertTrue(json.startsWith("{"))
        assertTrue(json.contains("\"lives\""))
    }

    @Test
    fun `strip comments removes line comment but keeps url slashes`() {
        val stripped = TvBoxConfig.stripComments(configJson)
        assertFalse(stripped.contains("csp_YCyzGuard"), "行注释应被剥掉")
        assertTrue(stripped.contains("https://example.com/spider.jar"), "字符串里的 // 要保留")
        assertTrue(stripped.contains("http://203.0.113.10"), "lives 里的 URL 要保留")
    }

    @Test
    fun `strip comments removes block comment`() {
        val stripped = TvBoxConfig.stripComments("""{"a":1,/* note */"b":"x//y"}""")
        assertFalse(stripped.contains("note"))
        assertTrue(stripped.contains("\"x//y\""))
    }

    @Test
    fun `parse lives keeps name url and ua`() {
        val lives = TvBoxConfig.parseLives(configJson)
        assertEquals(2, lives.size)
        assertEquals("综合", lives[0].name)
        assertEquals("http://203.0.113.10:14888/TV/iptv.php", lives[0].url)
        assertEquals("bingcha/1.1 (mianfeifenxiang)", lives[0].ua)
        assertEquals("虎牙一起看", lives[1].name)
        assertEquals("okHttp/Mod-1.5.0.0", lives[1].ua)
    }

    @Test
    fun `parse lives reports empty for config without lives`() {
        val noLives = """{"sites":[{"key":"a","name":"A","type":3,"api":"csp_X"}]}"""
        assertTrue(TvBoxConfig.parseLives(noLives).isEmpty())
        assertFalse(TvBoxConfig.hasLivesKey(noLives))
        assertTrue(TvBoxConfig.hasLivesKey(configJson))
    }

    @Test
    fun `parse repos for multi repo config`() {
        val multi = """{"urls":[{"name":"仓一","url":"http://a.com/1.json"},{"name":"仓二","url":"http://b.com/2.json"}]}"""
        val repos = TvBoxConfig.parseRepos(multi)
        assertEquals(2, repos.size)
        assertEquals("仓一", repos[0].name)
        assertTrue(TvBoxConfig.parseLives(multi).isEmpty())
    }

    @Test
    fun `extract json from jpeg wrapped base64 config`() {
        val payload = buildImageWrapped(configJson, noisePrefix = "")
        val json = TvBoxConfig.extractJson(payload)
        assertNotNull(json)
        assertTrue(json.startsWith("{"))
        assertTrue(json.contains("\"lives\""))
        assertEquals(2, TvBoxConfig.parseLives(json).size)
    }

    @Test
    fun `extract json survives noise prefix before base64`() {
        // 真实样本里 base64 前面有 7 个噪声字符 + 两个星号，会打乱 4 字节组对齐
        val payload = buildImageWrapped(configJson, noisePrefix = "gaXicZbE**")
        val json = TvBoxConfig.extractJson(payload)
        assertNotNull(json)
        assertEquals(2, TvBoxConfig.parseLives(json).size)
    }

    @Test
    fun `real image without config returns null`() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) +
            ByteArray(64) { (it * 7).toByte() } +
            byteArrayOf(0xFF.toByte(), 0xD9.toByte())
        assertTrue(TvBoxConfig.isImage(jpeg))
        assertNull(TvBoxConfig.extractJson(jpeg))
    }

    @Test
    fun `plain m3u is not treated as image`() {
        val m3u = "#EXTM3U\n#EXTINF:-1 group-title=\"央视\",CCTV1\nhttp://a/b.m3u8\n"
        assertFalse(TvBoxConfig.isImage(m3u.toByteArray()))
        assertNull(TvBoxConfig.extractJson(m3u.toByteArray()))
    }

    /** 造一个「JPEG 头 + base64 JSON」的伪装配置，尾部可带噪声前缀。 */
    private fun buildImageWrapped(json: String, noisePrefix: String): ByteArray {
        val head = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) +
            ByteArray(180) { (it * 13 + 7).toByte() } +
            byteArrayOf(0xFF.toByte(), 0xD9.toByte())
        val b64 = Base64.getEncoder().encodeToString(json.toByteArray(Charsets.UTF_8))
        return head + noisePrefix.toByteArray() + b64.toByteArray()
    }
}
