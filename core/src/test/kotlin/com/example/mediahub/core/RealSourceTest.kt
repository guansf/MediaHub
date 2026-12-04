package com.example.mediahub.core

import com.example.mediahub.core.config.AppConfig
import com.example.mediahub.core.config.ConfigRepository
import com.example.mediahub.core.config.Json
import com.example.mediahub.core.config.Site
import com.example.mediahub.core.model.PlayerContent
import com.example.mediahub.core.net.HttpGet
import com.example.mediahub.core.net.NetworkException
import com.example.mediahub.core.parse.JsonApiParseResolver
import com.example.mediahub.core.parse.ParseMode
import com.example.mediahub.core.vod.JsonApiSpider
import com.example.mediahub.core.vod.SourceFactory
import com.example.mediahub.core.vod.VodCategory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 内存 HTTP：记录请求 URL，按规则返回响应体，不碰真实网络。 */
private class FakeHttp(private val handler: (String) -> String) : HttpGet {
    val calls = mutableListOf<String>()
    override fun get(url: String, headers: Map<String, String>): String {
        calls += url
        return handler(url)
    }
}

class RealSourceTest {

    private val api = "https://api.example.com/vod"

    private val detailJson = """
        {"list":[{
          "vod_id":103,
          "vod_name":"星球漫游",
          "vod_type":"纪录片",
          "vod_content":"宇宙纪录片",
          "vod_year":"2026",
          "vod_pic":"https://img.example.com/1.jpg",
          "vod_play_from":"线路1${'\$'}${'\$'}${'\$'}VIP",
          "vod_play_url":"正片${'\$'}https://v.example.com/a.mp4#预告${'\$'}https://v.example.com/b.mp4${'\$'}${'\$'}${'\$'}正片${'\$'}https://vip.example.com/103"
        }]}
    """.trimIndent()

    private val listJson = """
        {"list":[
          {"vod_id":1,"vod_name":"城市夜色","vod_type":"电影","vod_content":"夜景","vod_year":"2025"},
          {"vod_id":2,"vod_name":"四季","vod_type":"电视剧","vod_content":"四季变化","vod_year":"2026"},
          {"vod_id":3,"vod_name":"微观世界","vod_type":"纪录片","vod_content":"显微镜","vod_year":"2024"}
        ],"pagecount":3,"total":60}
    """.trimIndent()

    @Test
    fun `首页按 TVBox 协议请求 videolist 并解析 list`() {
        val http = FakeHttp { listJson }
        val spider = JsonApiSpider(api, http)

        val list = spider.homeContent()

        assertEquals(3, list.size)
        assertEquals("城市夜色", list[0].name)
        assertEquals("电影", list[0].category)
        assertEquals("1", list[0].id)
        assertEquals("2026", list[1].year)
        // videolist 的响应里没有 class（公网采集站实测如此），分类表要另取 ac=list。
        // 这里刻意断言「首页之后还没有分类」：以前是在首页里顺手把片名当分类 id，
        // 结果分类浏览按名字去查，真实站一律返回空 —— 看着有分类，点进去永远是空的。
        assertEquals(emptyList(), spider.categories, "分类表不该从 videolist 的片名硬造")
        assertEquals(
            listOf("电影", "电视剧", "纪录片").map(VodCategory::ofName),
            spider.loadCategories(),
            "站点连 ac=list 都没有时，才退回按片单推分类（id 只能等于名字）",
        )
        assertTrue("ac=videolist" in http.calls[0] && "pg=1" in http.calls[0])
    }

    @Test
    fun `真实采集站 type_name 分类与 HTML 简介兼容`() {
        // 真实站（ffzy/tyyszy/360zy）用 type_name 而非 vod_type，vod_content 是 HTML 片段
        val realShape = """
            {"list":[
              {"vod_id":100437,"vod_name":"多喜一家人","type_name":"国产剧",
               "vod_content":"<p>&nbsp;2008年中国经济腾飞&nbsp;家庭剧变</p>","vod_year":"2026"},
              {"vod_id":2,"vod_name":"美食大赛","type_name":"大陆综艺,vip",
               "vod_content":"<p>&#39;掌勺官&#39; &amp; 主理人</p>"}
            ]}
        """.trimIndent()
        val spider = JsonApiSpider(api, FakeHttp { realShape })

        val list = spider.homeContent()

        assertEquals("国产剧", list[0].category)
        assertEquals("大陆综艺", list[1].category, "多分类取第一个")
        assertEquals("2008年中国经济腾飞 家庭剧变", list[0].desc, "HTML 标签与实体需清理")
        assertEquals("'掌勺官' & 主理人", list[1].desc)
        assertEquals("100437", list[0].id, "数字 vod_id 转字符串")
    }

    @Test
    fun `vod_type 优先于 type_name 保持标准协议兼容`() {
        val both = """{"list":[{"vod_id":1,"vod_name":"x","vod_type":"标准分类","type_name":"真实分类"}]}"""
        val spider = JsonApiSpider(api, FakeHttp { both })
        assertEquals("标准分类", spider.homeContent()[0].category)
    }

    @Test
    fun `分类带 t 参数 搜索带 wd 参数`() {
        val http = FakeHttp { listJson }
        val spider = JsonApiSpider(api, http)

        spider.categoryContent("电影")
        spider.searchContent("星球 漫游")

        assertTrue("t=" in http.calls[0])
        assertTrue("wd=%E6%98%9F%E7%90%83+%E6%BC%AB%E6%B8%B8" in http.calls[1], "关键词需 URL 编码: ${http.calls[1]}")
        assertTrue("ac=detail" in http.calls[1])
    }

    @Test
    fun `api 已有 query 时用 & 拼接且 ext 参数透传`() {
        val http = FakeHttp { listJson }
        val spider = JsonApiSpider(
            api = "$api?token=abc",
            http = http,
            extraParams = mapOf("lang" to "zh cn"),
        )

        spider.homeContent()

        val url = http.calls[0]
        assertTrue("token=abc" in url)
        assertTrue("&ac=videolist" in url, "应以 & 拼接: $url")
        assertTrue("lang=zh+cn" in url, "ext 值需编码: $url")
    }

    @Test
    fun `详情解析 vod_play_from 分线路与剧集`() {
        val http = FakeHttp { detailJson }
        val spider = JsonApiSpider(api, http)

        val detail = spider.detailContent("103")!!

        assertEquals("星球漫游", detail.vod.name)
        assertEquals(2, detail.lines.size)
        assertEquals("线路1", detail.lines[0].flag)
        assertEquals("VIP", detail.lines[1].flag)
        assertEquals(2, detail.lines[0].episodes.size)
        assertEquals("正片", detail.lines[0].episodes[0].name)
        assertEquals("https://v.example.com/a.mp4", detail.lines[0].episodes[0].url)
        assertTrue("ac=detail" in http.calls[0] && "ids=103" in http.calls[0])
    }

    @Test
    fun `空 list 与非法 JSON 安全降级`() {
        val empty = JsonApiSpider(api, FakeHttp { """{"list":[]}""" })
        val broken = JsonApiSpider(api, FakeHttp { "not json at all" })

        assertTrue(empty.homeContent().isEmpty())
        assertTrue(broken.homeContent().isEmpty())
        assertTrue(empty.detailContent("x") == null)
    }

    @Test
    fun `解析接口标准格式带 headers`() {
        val http = FakeHttp {
            """{"url":"https://cdn.example.com/real.m3u8","headers":{"User-Agent":"UA","Referer":"https://v.example.com/"}}"""
        }
        val resolver = JsonApiParseResolver("https://parse.example.com/api?url={url}", http)

        val result = resolver.resolve(PlayerContent("https://vip.example.com/ep/103", parse = 1), "VIP")

        assertEquals("https://cdn.example.com/real.m3u8", result.url)
        assertEquals("UA", result.headers["User-Agent"])
        assertEquals(ParseMode.JSON_API, result.mode)
        assertTrue("url=https%3A%2F%2Fvip.example.com%2Fep%2F103" in http.calls[0])
    }

    @Test
    fun `解析接口兼容 code 字段 data 嵌套与纯文本`() {
        val withCode = JsonApiParseResolver(
            "https://parse.example.com/api",
            FakeHttp { """{"code":1,"data":{"url":"https://a.example.com/x.mp4"}}""" },
        )
        val plain = JsonApiParseResolver(
            "https://parse.example.com/api",
            FakeHttp { "https://b.example.com/y.mp4" },
        )
        val failed = JsonApiParseResolver(
            "https://parse.example.com/api",
            FakeHttp { """{"code":-1,"msg":"需要会员"}""" },
        )

        assertEquals("https://a.example.com/x.mp4", withCode.resolve(PlayerContent("x", 1), "VIP").url)
        assertEquals("https://b.example.com/y.mp4", plain.resolve(PlayerContent("x", 1), "VIP").url)
        assertFailsWith<IllegalStateException> { failed.resolve(PlayerContent("x", 1), "VIP") }
    }

    @Test
    fun `SourceFactory 有网络装配真实站 无网络回退演示站`() {
        val config = AppConfig(
            sites = listOf(Site("s1", "真实资源站", 1, api)),
            parses = listOf("https://parse.example.com/api?url={url}"),
            flags = listOf("VIP", "会员"),
        )
        val real = SourceFactory.assemble(config, FakeHttp { detailJson })
        val demo = SourceFactory.assemble(config, null)

        assertTrue(SourceFactory.isReal(real))
        assertFalse(SourceFactory.isReal(demo))
        assertEquals("真实资源站", real.spider.name)
        assertEquals(listOf("VIP", "会员"), real.vipFlags)
        assertEquals(3, real.dispatcher.resolverNames.size) // 分享页 + JSON API + mock 兜底
        assertTrue(real.dispatcher.resolverNames[0].contains("分享页"))
        assertTrue(real.dispatcher.resolverNames[1].contains("JSON API"))
    }

    @Test
    fun `SourceFactory 选择第一个 JSON API 站点并解析 ext`() {
        val config = AppConfig(
            sites = listOf(
                Site("xml", "XML站", 0, "https://xml.example.com"),
                Site("json", "JSON站", 1, api, ext = "a=1&b=2"),
            ),
        )
        val http = FakeHttp { listJson }
        val source = SourceFactory.assemble(config, http)

        source.spider.homeContent()
        assertEquals("JSON站", source.spider.name)
        assertTrue("a=1" in http.calls[0] && "b=2" in http.calls[0])
    }

    @Test
    fun `真实 fetcher 加载远程配置并装配`() {        val configText = """
            {"sites":[{"key":"r1","name":"远程站","type":1,"api":"$api"}],
             "parses":["https://parse.example.com/api"],"flags":["VIP"]}
        """.trimIndent()
        // 显式传 fetcher：ConfigRepository 加了可选的 store 参数后，
        // 尾随 lambda 会绑定到最后一个参数（store），这里必须写清楚
        val repo = ConfigRepository(fetcher = { configText })
        val state = repo.load("https://config.example.com/tv.json")

        val source = SourceFactory.assemble(state.config, FakeHttp { listJson })
        assertEquals(1, state.config.sites.size)
        assertEquals("远程站", source.spider.name)
    }

    @Test
    fun `网络异常向上抛出以便 UI 降级`() {
        val boom = HttpGet { _, _ -> throw NetworkException("timeout") }
        val spider = JsonApiSpider(api, boom)

        assertFailsWith<NetworkException> { spider.homeContent() }
    }

    @Test
    fun `Json int 兼容 vod_id 数字与字符串`() {
        assertEquals(103, Json.int(103))
        assertEquals(103, Json.int("103"))
        assertEquals(0, Json.int(null))
    }

    // ===== 配置兼容性：非采集接口不能当 URL 用 =====

    /** 饭太硬那类配置的真实形态：站点全是 csp_ 脚本爬虫与 drpy JS 站。 */
    private val scriptOnlyConfig = AppConfig(
        sites = listOf(
            Site("点我切源", "片单", 3, "csp_DouDouGuard"),
            Site("玩偶", "玩偶哥哥", 3, "csp_WoGGGuard"),
            Site("虎牙js", "虎牙直播", 3, "https://cdn.example.com/drpy2.min.js"),
        ),
        spider = "https://cdn.example.com/spider.jpg;md5;abc",
    )

    @Test
    fun `全是脚本站点时不挑站点 也不把 csp_ 当采集接口`() {
        val source = SourceFactory.assemble(scriptOnlyConfig, FakeHttp { listJson })

        // 旧实现会挑中 csp_DouDouGuard 塞给 JsonApiSpider，请求拼成 csp_X?ac=videolist
        assertNull(source.site)
        assertFalse(SourceFactory.isReal(source))
    }

    @Test
    fun `站点能力统计分得清采集接口 脚本爬虫与 JS 站`() {
        val cap = SourceFactory.inspect(scriptOnlyConfig)

        assertEquals(3, cap.total)
        assertEquals(0, cap.collect)
        assertEquals(2, cap.jar)
        assertEquals(1, cap.script)
        assertFalse(cap.usable)
    }

    @Test
    fun `不可用配置的提示要说清数量 原因与下一步`() {
        val why = SourceFactory.explainUnsupported(scriptOnlyConfig)

        assertTrue("3 个站点" in why, why)
        assertTrue("脚本爬虫" in why, why)
        assertTrue("JS 站点" in why, why)
        assertTrue("type=1" in why, why)
    }

    @Test
    fun `有采集接口时优先选它 忽略脚本站点`() {
        val mixed = AppConfig(
            sites = listOf(
                Site("csp", "脚本站", 3, "csp_XxxGuard"),
                Site("api", "采集站", 1, api),
            ),
        )
        val source = SourceFactory.assemble(mixed, FakeHttp { listJson })

        assertEquals("采集站", source.site?.name)
        assertTrue(SourceFactory.isReal(source))
        assertEquals(1, SourceFactory.inspect(mixed).collect)
    }

    @Test
    fun `站点为空时提示换配置 而不是留空 说未命名`() {
        val why = SourceFactory.explainUnsupported(AppConfig(sites = emptyList()))

        assertTrue("没有任何站点" in why, why)
    }
}
