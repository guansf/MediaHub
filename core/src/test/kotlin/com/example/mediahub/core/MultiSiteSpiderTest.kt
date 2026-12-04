package com.example.mediahub.core

import com.example.mediahub.core.config.AppConfig
import com.example.mediahub.core.config.Site
import com.example.mediahub.core.net.HttpGet
import com.example.mediahub.core.net.NetworkException
import com.example.mediahub.core.vod.MultiSiteSpider
import com.example.mediahub.core.vod.SourceFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * 多站采集：TVBox 配置普遍挂十几个采集接口，第一个挂掉时不能整份配置跟着废。
 */
class MultiSiteSpiderTest {

    private val listJson = """
        {"list":[{"vod_id":1,"vod_name":"城市夜色","vod_type":"电影","vod_year":"2025"}],
         "class":[{"type_id":1,"type_name":"电影"}],"pagecount":1}
    """.trimIndent()

    /** 按 URL 决定成败：带 bad 的主机一律连接失败。 */
    private class RoutingHttp(private val handler: (String) -> String) : HttpGet {
        val calls = mutableListOf<String>()
        override fun get(url: String, headers: Map<String, String>): String {
            calls += url
            return handler(url)
        }
    }

    private val sites = listOf(
        Site("a", "挂掉的站", 1, "http://bad.example.com/api.php/provide/vod"),
        Site("b", "能用的站", 1, "http://good.example.com/api.php/provide/vod"),
    )

    @Test
    fun `第一个站连不上时自动换下一个`() {
        val http = RoutingHttp { url ->
            if ("bad.example.com" in url) throw NetworkException("timeout")
            listJson
        }
        val spider = MultiSiteSpider(sites, http)

        val list = spider.homeContent()

        assertEquals(1, list.size)
        assertEquals("能用的站", spider.name)
        assertTrue(http.calls.any { "bad.example.com" in it })
        assertTrue(http.calls.any { "good.example.com" in it })
    }

    @Test
    fun `锁定后不再漂移 后续请求都走同一个站`() {
        val http = RoutingHttp { url ->
            if ("bad.example.com" in url) throw NetworkException("timeout")
            listJson
        }
        val spider = MultiSiteSpider(sites, http)
        spider.homeContent()
        val afterFirst = http.calls.size

        spider.homeContent()
        spider.detailContent("1")

        // 第二次起不该再碰第一个站，也不该重新试错
        assertTrue(http.calls.drop(afterFirst).all { "good.example.com" in it })
    }

    @Test
    fun `返回空片单也算不能用 继续换下一个`() {
        val http = RoutingHttp { url ->
            if ("bad.example.com" in url) """{"list":[]}""" else listJson
        }
        val spider = MultiSiteSpider(sites, http)

        assertEquals(1, spider.homeContent().size)
        assertEquals("能用的站", spider.name)
    }

    @Test
    fun `全站失败时报出每个站的原因`() {
        val http = RoutingHttp { throw NetworkException("timeout") }
        val spider = MultiSiteSpider(sites, http)

        val error = assertFailsWith<IllegalStateException> { spider.homeContent() }
        val text = error.message.orEmpty()
        assertTrue("挂掉的站" in text, text)
        assertTrue("能用的站" in text, text)
        assertTrue("2 个采集接口" in text, text)
    }

    @Test
    fun `SourceFactory 对多采集接口配置启用多站爬虫`() {
        val config = AppConfig(sites = sites)
        val http = RoutingHttp { url ->
            if ("bad.example.com" in url) throw NetworkException("timeout")
            listJson
        }

        val source = SourceFactory.assemble(config, http)

        assertTrue(source.spider is MultiSiteSpider)
        assertTrue(SourceFactory.isReal(source))
        assertEquals(1, source.spider.homeContent().size)
    }

    @Test
    fun `单采集接口时不做多余包装`() {
        val config = AppConfig(sites = listOf(sites[1]))

        val source = SourceFactory.assemble(config, RoutingHttp { listJson })

        assertEquals("能用的站", source.spider.name)
        assertTrue(SourceFactory.isReal(source))
    }
}
