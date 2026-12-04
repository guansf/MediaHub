package com.example.mediahub.core

import com.example.mediahub.core.parse.ProxyLocal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProxyLocalTest {

    private val proxy = "http://127.0.0.1:41234/proxy"
    private val headers = mapOf("User-Agent" to "MediaHub/1.0", "Referer" to "https://site.example/")

    // ---------- 参数解析 ----------

    @Test
    fun parseQueryReadsShortAndStandardHeaderNames() {
        val req = ProxyLocal.parseQuery(
            "go=live&type=m3u8&ua=UA1&referer=https%3A%2F%2Fa.example%2F&cookie=k%3Dv&url=https%3A%2F%2Fcdn.example%2Fa.m3u8",
        )!!
        assertEquals("m3u8", req.type)
        assertEquals("https://cdn.example/a.m3u8", req.url)
        assertEquals("UA1", req.headers["User-Agent"])
        assertEquals("https://a.example/", req.headers["Referer"])
        assertEquals("k=v", req.headers["Cookie"])
    }

    @Test
    fun parseQueryStandardNameOverridesShortName() {
        val req = ProxyLocal.parseQuery(
            "go=live&type=media&ua=SHORT&User-Agent=FULL&url=http%3A%2F%2Fa.example%2Fx.ts",
        )!!
        assertEquals("FULL", req.headers["User-Agent"])
    }

    @Test
    fun parseQueryRejectsNonLiveAndIncomplete() {
        assertNull(ProxyLocal.parseQuery("go=bom&type=m3u8&url=http://a/x"))
        assertNull(ProxyLocal.parseQuery("go=live&type=m3u8"))
        assertNull(ProxyLocal.parseQuery("go=live&url=http://a/x"))
        assertNull(ProxyLocal.parseQuery(""))
    }

    /**
     * catvod/TVBox 的写法：`do=m3u8|key|media`。
     *
     * 这是 spider jar 自己在 `playerContent` 里拼的，格式改不了 —— 不认它，
     * 真机上表现就是「jar 把地址改成 127.0.0.1 上的反代，但宿主解析不出来，返回 400」，
     * 播放器拿到 400 后报解码失败，看起来像源挂了。
     */
    @Test
    fun parseQueryAcceptsCatVodDoParam() {
        val m3u8 = ProxyLocal.parseQuery(
            "do=m3u8&url=https%3A%2F%2Fv.example%2Fa%2Findex.m3u8&seg=1",
        )!!
        assertEquals("m3u8", m3u8.type)
        assertEquals("https://v.example/a/index.m3u8", m3u8.url)

        // key 要按二进制透传，不能被当成 m3u8 去改写（否则 AES key 会被文本处理搞坏）
        assertEquals("key", ProxyLocal.parseQuery("do=key&url=https%3A%2F%2Fv.example%2Fk")!!.type)
        assertEquals("media", ProxyLocal.parseQuery("do=ts&url=https%3A%2F%2Fv.example%2F1.ts")!!.type)
        // 没有 url 依然视为非法
        assertNull(ProxyLocal.parseQuery("do=m3u8&seg=1"))
    }

    @Test
    fun parseQueryDoParamKeepsHeaders() {
        val req = ProxyLocal.parseQuery(
            "do=m3u8&url=https%3A%2F%2Fv.example%2Fm.m3u8&referer=https%3A%2F%2Fv.example%2F",
        )!!
        assertEquals("https://v.example/", req.headers["Referer"])
    }

    // ---------- 地址构造 ----------

    @Test
    fun proxyUrlEncodesTargetAndHeadersAndNormalizesBase() {
        val url = ProxyLocal.proxyUrl("$proxy?", "m3u8", "https://cdn.example/a b.m3u8", headers)
        assertTrue(url.startsWith("$proxy?go=live&type=m3u8&"))
        assertTrue(url.contains("ua=MediaHub%2F1.0"))
        assertTrue(url.contains("referer=https%3A%2F%2Fsite.example%2F"))
        assertTrue(url.endsWith("url=https%3A%2F%2Fcdn.example%2Fa+b.m3u8"))
    }

    @Test
    fun headerQueryWritesEachNameOnce() {
        val q = ProxyLocal.headerQuery(mapOf("user-agent" to "A", "User-Agent" to "B", "Referer" to "R"))
        assertEquals(2, q.split('&').size)
        assertTrue(q.contains("ua=B"))
        assertTrue(q.contains("referer=R"))
    }

    @Test
    fun detectTypeSeparatesM3u8FromMedia() {
        assertEquals("m3u8", ProxyLocal.detectType("https://cdn/a.m3u8?token=1"))
        assertEquals("m3u8", ProxyLocal.detectType("/live/index.m3u"))
        assertEquals("media", ProxyLocal.detectType("https://cdn/seg1.ts"))
        assertEquals("media", ProxyLocal.detectType("https://cdn/key.key"))
    }

    // ---------- 相对地址解析 ----------

    @Test
    fun resolveHandlesFourReferenceShapes() {
        val base = "https://cdn.example/live/index.m3u8"
        assertEquals("https://other.example/x.ts", ProxyLocal.resolve(base, "https://other.example/x.ts"))
        assertEquals("https://cdn.example/live/seg1.ts", ProxyLocal.resolve(base, "seg1.ts"))
        assertEquals("https://cdn.example/seg2.ts", ProxyLocal.resolve(base, "/seg2.ts"))
        // URI.resolve 会把 ../ 规范化，这是对的：播放器拿到的是规范地址
        assertEquals("https://cdn.example/seg3.ts", ProxyLocal.resolve(base, "../seg3.ts"))
        assertEquals("https://cdn.example/live/seg4.ts", ProxyLocal.resolve(base, "//cdn.example/live/seg4.ts"))
    }

    @Test
    fun resolveKeepsInlineDataUntouched() {
        assertEquals("data:text/plain,abc", ProxyLocal.resolve("https://cdn/x", "data:text/plain,abc"))
        assertEquals("blob:https://cdn/uuid", ProxyLocal.resolve("https://cdn/x", "blob:https://cdn/uuid"))
    }

    @Test
    fun validateTargetOnlyAllowsHttpAndHttpsWithHost() {
        assertEquals("https://cdn/x", ProxyLocal.validateTarget(" https://cdn/x "))
        assertFailsWith<IllegalArgumentException> { ProxyLocal.validateTarget("file:///etc/passwd") }
        assertFailsWith<IllegalArgumentException> { ProxyLocal.validateTarget("data:text/plain,abc") }
        assertFailsWith<IllegalArgumentException> { ProxyLocal.validateTarget("/relative") }
        assertFailsWith<IllegalArgumentException> { ProxyLocal.validateTarget("https://") }
    }

    // ---------- m3u8 改写 ----------

    @Test
    fun rewriteM3u8RewritesSegmentsKeysAndVariants() {
        val m3u8 = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-STREAM-INF:BANDWIDTH=1000000
            low/index.m3u8
            #EXT-X-KEY:METHOD=AES-128,URI="key.bin",IV=0x01
            #EXT-X-MAP:URI="init.mp4"
            seg1.ts
            https://other.example/seg2.ts
        """.trimIndent()
        val out = ProxyLocal.rewriteM3u8(m3u8, "https://cdn.example/live/master.m3u8", proxy, headers)
        val lines = out.lines()

        assertTrue(lines[0] == "#EXTM3U")
        // 变体子清单标成 m3u8，分片标成 media，key 标成 key —— 三者不能混
        assertTrue(lines[3].contains("type=m3u8"), lines[3])
        assertTrue(lines[4].contains("type=key"), lines[4])
        assertTrue(lines[4].contains("url=https%3A%2F%2Fcdn.example%2Flive%2Fkey.bin"), lines[4])
        assertTrue(lines[5].contains("type=media"), lines[5])
        assertTrue(lines[6].contains("type=media"), lines[6])
        assertTrue(lines[7].contains("url=https%3A%2F%2Fother.example%2Fseg2.ts"), lines[7])
        // 每一行 URI 都带上了同样的请求头
        assertTrue(lines.subList(3, 8).all { it.contains("referer=https%3A%2F%2Fsite.example%2F") })
    }

    @Test
    fun rewriteM3u8StripsBomAndKeepsInlineData() {
        val m3u8 = "\ufeff#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"data:text/plain,abc\"\nseg.ts\n"
        val out = ProxyLocal.rewriteM3u8(m3u8, "https://cdn/a.m3u8", proxy, headers)
        assertTrue(out.startsWith("#EXTM3U"))
        assertTrue(out.contains("URI=\"data:text/plain,abc\""))
        assertTrue(out.lines()[2].contains("type=media"))
    }

    @Test
    fun rewriteM3u8ResolvesSessionKeyAndIFrameStream() {
        val m3u8 = """
            #EXTM3U
            #EXT-X-SESSION-KEY:METHOD=AES-128,URI="sk.bin"
            #EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=20000,URI="iframe.m3u8"
        """.trimIndent()
        val out = ProxyLocal.rewriteM3u8(m3u8, "https://cdn/live/master.m3u8", proxy, headers)
        assertTrue(out.lines()[1].contains("type=key"), out.lines()[1])
        assertTrue(out.lines()[2].contains("type=m3u8"), out.lines()[2])
    }

    @Test
    fun joinPropagatesHeadersToEveryRequest() {
        val url = ProxyLocal.joinProxy("https://cdn/a.m3u8", "s/1.ts", "media", proxy, headers)
        val req = ProxyLocal.parseQuery(url.substringAfter('?'))!!
        assertEquals("media", req.type)
        assertEquals("https://cdn/s/1.ts", req.url)
        assertEquals("MediaHub/1.0", req.headers["User-Agent"])
    }

    @Test
    fun queryRoundTripsThroughParse() {
        val built = ProxyLocal.proxyUrl(
            proxy, "m3u8", "https://cdn/a.m3u8?x=1&y=2", headers + ("Cookie" to "a=b&c=d"),
        )
        val req = ProxyLocal.parseQuery(built.substringAfter('?'))!!
        assertEquals("https://cdn/a.m3u8?x=1&y=2", req.url)
        assertEquals("a=b&c=d", req.headers["Cookie"])
    }
}
