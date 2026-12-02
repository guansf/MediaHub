package com.example.mediahub.core

import com.example.mediahub.core.config.AppConfig
import com.example.mediahub.core.config.Site
import com.example.mediahub.core.model.PlayerContent
import com.example.mediahub.core.net.HttpGet
import com.example.mediahub.core.parse.JsonApiParseResolver
import com.example.mediahub.core.parse.ParseDispatcher
import com.example.mediahub.core.parse.ParseMode
import com.example.mediahub.core.parse.SharePageParseResolver
import com.example.mediahub.core.parse.SharePageRules
import com.example.mediahub.core.vod.SourceFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 内存 HTTP：按 URL 返回不同响应，记录请求顺序。 */
private class RouteHttp(private val routes: Map<String, String>) : HttpGet {
    val calls = mutableListOf<String>()
    override fun get(url: String, headers: Map<String, String>): String {
        calls += url
        return routes.entries.firstOrNull { url.contains(it.key) }?.value
            ?: throw RuntimeException("no route for $url")
    }
}

class SharePageParseTest {

    private val shareUrl = "https://super.ffzy-online6.com/share/c29b6bce1a5651a80b6953f683046957"
    private val realHtml = """
        <!DOCTYPE html><html><head><title>播放</title></head><body>
        <script>
          var config = { title: "多喜一家人" };
          const url = "/20261117/45775_c29b6bce/index.m3u8?sign=4d56e090bf86f844e3f5833eaf592a9b";
        </script>
        <img src="/logo.png">
        </body></html>
    """.trimIndent()

    // ---------- 字面量提取 ----------

    @Test
    fun `extracts const url from real share page html`() {
        val found = SharePageRules.extract(realHtml)
        assertTrue(found.isNotEmpty(), "应提取到候选")
        assertEquals(
            "/20261117/45775_c29b6bce/index.m3u8?sign=4d56e090bf86f844e3f5833eaf592a9b",
            found.first(),
        )
        assertFalse(found.any { it.contains("logo.png") }, "图片不能混进来")
    }

    @Test
    fun `extracts video tag and absolute url variants`() {
        val html = """
            <video src="https://cdn.example/v/movie.mp4"></video>
            <source src="/live/channel.m3u8">
            <script>window.playerSrc = "https://cdn.example/x/stream.m3u8?t=1";</script>
        """.trimIndent()
        val found = SharePageRules.extract(html)
        assertTrue("https://cdn.example/v/movie.mp4" in found)
        assertTrue("/live/channel.m3u8" in found)
        assertTrue("https://cdn.example/x/stream.m3u8?t=1" in found)
    }

    @Test
    fun `extract ignores unrelated assignments`() {
        val found = SharePageRules.extract("var url = '/api/search'; const name = 'movie';")
        assertTrue(found.isEmpty(), "非视频后缀不该被当候选")
    }

    // ---------- 解析器端到端 ----------

    @Test
    fun `share page resolver resolves relative m3u8 to absolute`() {
        val http = RouteHttp(mapOf(shareUrl to realHtml))
        val resolver = SharePageParseResolver(http)
        assertTrue(resolver.canHandle(PlayerContent(shareUrl), "feifan"))

        val result = resolver.resolve(PlayerContent(shareUrl), "feifan")
        assertEquals(ParseMode.SHARE_PAGE, result.mode)
        assertEquals(
            "https://super.ffzy-online6.com/20261117/45775_c29b6bce/index.m3u8?" +
                "sign=4d56e090bf86f844e3f5833eaf592a9b",
            result.url,
        )
        assertEquals(shareUrl, result.headers["Referer"])
        assertEquals("分享页解析", result.via)
    }

    @Test
    fun `share page resolver rejects direct video url`() {
        val resolver = SharePageParseResolver(RouteHttp(emptyMap()))
        assertFalse(resolver.canHandle(PlayerContent("https://cdn.example/x.m3u8"), "feifan"))
        assertFalse(resolver.canHandle(PlayerContent("android.resource://app/raw/clip"), "feifan"))
    }

    @Test
    fun `share page resolver fails loudly when no video found`() {
        val http = RouteHttp(mapOf(shareUrl to "<html><body>没有视频</body></html>"))
        val e = assertFailsWith<IllegalStateException> {
            SharePageParseResolver(http).resolve(PlayerContent(shareUrl), "feifan")
        }
        assertTrue(e.message!!.contains("未发现视频地址"))
    }

    // ---------- 调度链 ----------

    @Test
    fun `dispatcher detects share page url as needing parse`() {
        val dispatcher = ParseDispatcher()
        // flag 不含 VIP、parse=0，但地址是分享页形态 → 仍要解析
        assertTrue(dispatcher.needParse(PlayerContent(shareUrl, parse = 0), "feifan"))
        // 真正的直链不该被误判
        assertFalse(dispatcher.needParse(PlayerContent("https://cdn.example/x.mp4", parse = 0), "feifan"))
    }

    @Test
    fun `dispatch falls back to share page when parse api returns junk`() {
        // 模拟真实站配置：parse 接口指向 /parse，返回空；分享页 HTML 才是真地址
        val http = RouteHttp(
            mapOf(
                "/parse" to "",
                shareUrl to realHtml,
            ),
        )
        val config = AppConfig(
            sites = listOf(Site(key = "real", name = "真实站", type = 1, api = "https://api.example/vod")),
            parses = listOf("https://api.example/parse?url={url}"),
            flags = listOf("VIP"),
        )
        val source = SourceFactory.assemble(config, http = http)
        assertTrue(source.dispatcher.resolverNames.first() == "分享页解析")

        val result = source.dispatcher.dispatch(PlayerContent(shareUrl, parse = 0), "feifan")
        assertEquals(ParseMode.SHARE_PAGE, result.mode)
        assertTrue(result.url.endsWith("index.m3u8?sign=4d56e090bf86f844e3f5833eaf592a9b"))
        assertTrue(http.calls.any { it.contains("/share/") }, "应真的 GET 了分享页")
    }

    @Test
    fun `parse api still works for vip flag url`() {
        val http = RouteHttp(mapOf("/parse" to "https://cdn.example/real.m3u8"))
        val dispatcher = ParseDispatcher(
            resolvers = listOf(
                SharePageParseResolver(http),
                JsonApiParseResolver("https://api.example/parse?url={url}", http),
            ),
        )
        // VIP 解析接口地址：不是页面形态，分享页解析器不接，落到 JSON API
        val url = "https://vip.example.com/parse?ep=e1"
        val result = dispatcher.dispatch(PlayerContent(url, parse = 0), "VIP")
        assertEquals(ParseMode.JSON_API, result.mode)
        assertEquals("https://cdn.example/real.m3u8", result.url)
    }

    @Test
    fun `dispatch throws when every resolver fails`() {
        val http = RouteHttp(mapOf(shareUrl to "<html>无视频</html>"))
        val dispatcher = ParseDispatcher(resolvers = listOf(SharePageParseResolver(http)))
        val e = assertFailsWith<IllegalStateException> {
            dispatcher.dispatch(PlayerContent(shareUrl), "feifan")
        }
        assertTrue(e.message!!.contains("未发现视频地址"))
    }
}
