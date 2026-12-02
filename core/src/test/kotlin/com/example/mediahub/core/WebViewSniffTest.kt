package com.example.mediahub.core

import com.example.mediahub.core.model.PlayerContent
import com.example.mediahub.core.parse.ParseMode
import com.example.mediahub.core.parse.SniffBridge
import com.example.mediahub.core.parse.SniffHit
import com.example.mediahub.core.parse.SniffOutcome
import com.example.mediahub.core.parse.SniffRules
import com.example.mediahub.core.parse.SniffSource
import com.example.mediahub.core.parse.WebViewSniffResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebViewSniffTest {

    // ---------- isVideoUrl：正向判据 ----------

    @Test
    fun videoExtensionsAreAccepted() {
        val urls = listOf(
            "https://cdn.example/live/index.m3u8",
            "http://cdn.example/v/movie.mp4",
            "https://cdn.example/v/a.flv?token=abc",
            "https://cdn.example/v/live.mpd",
            "https://cdn.example/v/seg.ts",
        )
        urls.forEach { assertTrue("应识别为视频: $it", SniffRules.isVideoUrl(it)) }
    }

    @Test
    fun tvboxSpecialPatternsAreAccepted() {
        assertTrue(SniffRules.isVideoUrl("https://cdn.example/m3u8?pt=m3u8&id=7"))
        assertTrue(SniffRules.isVideoUrl("https://v.ixigua.com/player/m3u8play.php?url=https%3A%2F%2Fx"))
        assertTrue(SniffRules.isVideoUrl("https://site.example/x.php?type=m3u8&id=3"))
        assertTrue(SniffRules.isVideoUrl("https://default.ixigua.com/video/123"))
    }

    // ---------- isVideoUrl：反向排除 ----------

    @Test
    fun parseMiddlePagesAreRejected() {
        // 真实地址藏在 query 里的中转页，绝不能当成视频
        assertFalse(SniffRules.isVideoUrl("https://site.example/player.html?url=http://cdn.example/x.m3u8"))
        assertFalse(SniffRules.isVideoUrl("https://site.example/play?url=https://cdn.example/x.mp4"))
        assertFalse(SniffRules.isVideoUrl("https://site.example/index.html"))
    }

    @Test
    fun staticResourcesAreRejected() {
        listOf(
            "https://site.example/app.js",
            "https://site.example/style.css?v=2",
            "https://site.example/logo.png",
            "https://site.example/favicon.ico",
            "https://site.example/data.json",
        ).forEach { assertFalse("应排除静态资源: $it", SniffRules.isVideoUrl(it)) }
    }

    @Test
    fun adAndNonHttpAreRejected() {
        assertFalse(SniffRules.isVideoUrl("https://www.google-analytics.com/collect?x=1"))
        assertFalse(SniffRules.isVideoUrl("https://hm.baidu.com/hm.gif?x=1"))
        assertFalse(SniffRules.isVideoUrl("data:video/mp4;base64,AAAA"))
        assertFalse(SniffRules.isVideoUrl("javascript:void(0)"))
        assertTrue(SniffRules.isAd("https://c.cnzz.com/core.php?web_id=1"))
    }

    // ---------- 相对地址 ----------

    @Test
    fun relativeUrlsResolveAgainstPage() {
        val base = "https://site.example/watch/123.html"
        assertEquals("https://site.example/live/x.m3u8", SniffRules.resolve(base, "/live/x.m3u8"))
        assertEquals("https://site.example/watch/v/movie.mp4", SniffRules.resolve(base, "v/movie.mp4"))
        assertEquals("https://cdn.example/a.m3u8", SniffRules.resolve(base, "https://cdn.example/a.m3u8"))
        assertEquals(base, SniffRules.resolve(base, ""))
    }

    // ---------- 候选排序 ----------

    @Test
    fun pickBestPrefersM3u8AndIntercept() {
        val hits = listOf(
            SniffHit("https://site.example/ad.js", from = SniffSource.INTERCEPT), // 非视频
            SniffHit("https://cdn.example/movie.mp4", from = SniffSource.VIDEO_TAG), // DOM 抓的 mp4
            SniffHit("https://cdn.example/live.m3u8", from = SniffSource.INTERCEPT), // 拦截抓的 m3u8
        )
        val best = SniffRules.pickBest(hits)
        assertNotNull(best)
        assertEquals("https://cdn.example/live.m3u8", best!!.url)
    }

    @Test
    fun pickBestNormalizesRelativeUrl() {
        val hits = listOf(SniffHit("/video/seg.mp4", from = SniffSource.SOURCE_TAG))
        val best = SniffRules.pickBest(hits, pageUrl = "https://site.example/watch/1.html")
        assertEquals("https://site.example/video/seg.mp4", best?.url)
    }

    @Test
    fun pickBestReturnsNullWhenNoVideo() {
        val hits = listOf(
            SniffHit("https://site.example/app.js"),
            SniffHit("https://site.example/player.html?url=http://cdn.example/x.m3u8"),
            SniffHit("https://www.google-analytics.com/collect"),
        )
        assertNull(SniffRules.pickBest(hits))
    }

    // ---------- 请求头合并 ----------

    @Test
    fun mergeHeadersNormalizesCaseAndAddsUa() {
        val merged = SniffRules.mergeHeaders(
            base = mapOf("user-agent" to "BaseUA", "Referer" to "https://site.example/"),
            hit = SniffHit("https://cdn.example/x.m3u8", headers = mapOf("User-Agent" to "HitUA", "Origin" to "https://site.example")),
            cookie = "vid=abc",
        )
        assertEquals("HitUA", merged.entries.first { it.key.equals("User-Agent", true) }.value)
        assertEquals(1, merged.keys.count { it.equals("User-Agent", true) })
        assertEquals("https://site.example/", merged.entries.first { it.key.equals("Referer", true) }.value)
        assertEquals("abc", merged.entries.first { it.key.equals("Cookie", true) }.value.split("=")[1])
    }

    @Test
    fun mergeHeadersFillsDefaultUa() {
        val merged = SniffRules.mergeHeaders(emptyMap(), SniffHit("https://cdn.example/x.m3u8"))
        assertEquals(SniffRules.DEFAULT_UA, merged.entries.first { it.key.equals("User-Agent", true) }.value)
    }

    // ---------- Resolver 编排 ----------

    private class FakeBridge(private val outcome: SniffOutcome) : SniffBridge {
        var lastUrl: String = ""
        override fun sniff(url: String, headers: Map<String, String>, timeoutMs: Long): SniffOutcome {
            lastUrl = url
            return outcome
        }
    }

    private fun content(url: String, parse: Int = 1) = PlayerContent(url = url, parse = parse)

    @Test
    fun resolverCanHandleOnlyNeedParseOrVip() {
        val resolver = WebViewSniffResolver(FakeBridge(SniffOutcome()))
        assertTrue(resolver.canHandle(content("https://site.example/w.html"), "VIP线路"))
        assertTrue(resolver.canHandle(content("https://site.example/w.html", parse = 1), "线路1"))
        assertFalse(resolver.canHandle(content("https://cdn.example/x.mp4", parse = 0), "线路1"))
    }

    @Test
    fun resolverProducesParseResultFromHits() {
        val bridge = FakeBridge(
            SniffOutcome(
                hits = listOf(
                    SniffHit(
                        url = "/live/master.m3u8",
                        headers = mapOf("Referer" to "https://site.example/"),
                        from = SniffSource.INTERCEPT,
                    ),
                ),
                finalUrl = "https://site.example/watch/1.html",
                elapsedMs = 1200,
            ),
        )
        val resolver = WebViewSniffResolver(bridge)
        val result = resolver.resolve(content("https://site.example/watch/1.html"), "VIP")
        assertEquals(ParseMode.WEBVIEW_SNIFF, result.mode)
        assertEquals("https://site.example/live/master.m3u8", result.url)
        assertEquals("https://site.example/", result.headers.entries.first { it.key.equals("Referer", true) }.value)
        assertEquals("WebView 嗅探", result.via)
        assertEquals("https://site.example/watch/1.html", bridge.lastUrl)
    }

    @Test(expected = IllegalStateException::class)
    fun resolverThrowsWhenNoVideoFound() {
        val resolver = WebViewSniffResolver(FakeBridge(SniffOutcome(hits = listOf(SniffHit("https://site.example/app.js")))))
        resolver.resolve(content("https://site.example/w.html"), "VIP")
    }
}
