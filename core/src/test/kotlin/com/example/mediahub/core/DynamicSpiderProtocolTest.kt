package com.example.mediahub.core

import com.example.mediahub.core.dynamic.DynamicSpider
import com.example.mediahub.core.dynamic.DynamicSpiderAbi
import com.example.mediahub.core.dynamic.ScriptEntryResolver
import com.example.mediahub.core.dynamic.ScriptKind
import com.example.mediahub.core.dynamic.ScriptResolution
import com.example.mediahub.core.dynamic.SpiderJsonMapper
import com.example.mediahub.core.dynamic.SpiderNetBridge
import com.example.mediahub.core.vod.VodCategory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 动态爬虫协议层单测：JSON 映射、入口解析、异常兜底。
 * 这一层不碰 Rhino 也不碰 dex，纯逻辑，先保证「脚本吐出来的东西能被正确理解」。
 */
class DynamicSpiderProtocolTest {

    private val homeJson = """
        {"class":[{"type_id":"1","type_name":"电影"},{"type_id":"2","type_name":"电视剧"}],
         "list":[
           {"vod_id":101,"vod_name":"星际漫游","type_name":"科幻","vod_content":"<p>简介&nbsp;文本</p>","vod_year":"2024"},
           {"vod_id":"v2","vod_name":"四季","vod_type":"电视剧","vod_play_url":"第1集${'$'}http://a/1.m3u8"}
         ]}
    """.trimIndent()

    @Test
    fun mapsListWithFieldFallbacks() {
        val vods = SpiderJsonMapper.toVods(homeJson)
        assertEquals(2, vods.size)
        assertEquals("101", vods[0].id, "数字 id 要转成字符串")
        assertEquals("科幻", vods[0].category, "缺少 vod_type 时回退 type_name")
        assertEquals("简介 文本", vods[0].desc, "简介里的 HTML 和实体要被清掉")
        assertEquals("电视剧", vods[1].category)
    }

    @Test
    fun dropsEntriesWithoutId() {
        val json = """{"list":[{"vod_name":"没有 id"},{"vod_id":9,"vod_name":"正常"}]}"""
        val vods = SpiderJsonMapper.toVods(json)
        assertEquals(1, vods.size)
        assertEquals("正常", vods[0].name)
    }

    @Test
    fun mapsCategoriesFromObjectsAndStrings() {
        val fromObjects = SpiderJsonMapper.toCategories(homeJson)
        assertEquals(listOf(VodCategory("1", "电影"), VodCategory("2", "电视剧")), fromObjects)
        val fromStrings = SpiderJsonMapper.toCategories("""{"class":["电影","纪录片","电影"]}""")
        assertEquals(
            listOf("电影", "纪录片").map(VodCategory::ofName),
            fromStrings,
            "纯字符串分类没有 type_id，只能把名字当 id，同时要去重",
        )
    }

    @Test
    fun keepsNumericTypeIdAsCategoryId() {
        // 站点把 type_id 写成裸数字时，id 必须还是它自己的数字——
        // 退化成 type_name 会让 categoryContent(tid=动作片) 查不到东西，分类页整片空
        val json = """{"class":[{"type_id":1,"type_name":"动作片"},{"type_id":2,"type_name":"喜剧片"}]}"""
        assertEquals(
            listOf(VodCategory("1", "动作片"), VodCategory("2", "喜剧片")),
            SpiderJsonMapper.toCategories(json),
        )
    }

    @Test
    fun numericTypeIdWinsOverName() {
        // 缺 type_name 时才拿 id 顶名字，反过来不能用名字覆盖 id
        val json = """{"class":[{"type_id":7},{"type_id":"8","type_name":"纪录片"}]}"""
        assertEquals(
            listOf(VodCategory("7", "7"), VodCategory("8", "纪录片")),
            SpiderJsonMapper.toCategories(json),
        )
    }

    @Test
    fun mapsDetailIntoLinesAndEpisodes() {
        val json = """
            {"list":[{"vod_id":1,"vod_name":"四季","type_name":"电视剧",
              "vod_play_from":"线路1${'$'}${'$'}${'$'}VIP",
              "vod_play_url":"第1集${'$'}http://a/1.m3u8#第2集${'$'}http://a/2.m3u8${'$'}${'$'}${'$'}第1集${'$'}http://b/1.m3u8"}]}
        """.trimIndent()
        val detail = SpiderJsonMapper.toDetail(json)!!
        assertEquals("四季", detail.vod.name)
        assertEquals(2, detail.lines.size)
        assertEquals("线路1", detail.lines[0].flag)
        assertEquals(2, detail.lines[0].episodes.size)
        assertEquals("http://b/1.m3u8", detail.lines[1].episodes[0].url)
    }

    @Test
    fun mapsPlayerHeadersObjectAndLegacyString() {
        val modern = SpiderJsonMapper.toPlayer(
            """{"url":"http://x/a.m3u8","parse":1,"headers":{"Referer":"https://r/","User-Agent":"UA"}}"""
        )!!
        assertEquals(1, modern.parse)
        assertEquals("https://r/", modern.headers["Referer"])

        val legacy = SpiderJsonMapper.toPlayer("""{"url":"http://x/a.m3u8","header":"Referer=https://r/&UA=u"}""")!!
        assertEquals("https://r/", legacy.headers["Referer"])
        assertEquals("u", legacy.headers["UA"])

        assertNull(SpiderJsonMapper.toPlayer("""{"url":""}"""), "没有 url 视为无效")
    }

    @Test
    fun toleratesJunkAroundJson() {
        val noisy = "DEBUG 开始抓取\n{\"list\":[{\"vod_id\":7,\"vod_name\":\"带日志的返回\"}]}\n抓取结束"
        val vods = SpiderJsonMapper.toVods(noisy)
        assertEquals(1, vods.size, "脚本拼了日志也要能切出 JSON")
        assertEquals("带日志的返回", vods[0].name)
    }

    @Test
    fun resolvesJsEntry() {
        val prefixed = ScriptEntryResolver.resolve("js_demo.js", "api=http://x/")
        assertTrue(prefixed is ScriptResolution.Ok)
        assertEquals(ScriptKind.JS, prefixed.entry.kind)
        assertEquals("demo.js", prefixed.entry.ref)
        assertEquals("api=http://x/", prefixed.entry.ext)

        val plain = ScriptEntryResolver.resolve("assets://spiders/demo.js")
        assertTrue(plain is ScriptResolution.Ok)
        assertEquals("assets://spiders/demo.js", plain.entry.ref)
    }

    @Test
    fun resolvesJarEntryWithExplicitClass() {
        val r = ScriptEntryResolver.resolve("jar://demo.jar#com.foo.Bar")
        assertTrue(r is ScriptResolution.Ok)
        assertEquals(ScriptKind.JAR, r.entry.kind)
        assertEquals("demo.jar", r.entry.ref)
        assertEquals("com.foo.Bar", r.entry.className)
    }

    @Test
    fun cspEntryWaitsForJarInsteadOfFailingOutright() {
        // 第十三轮起 csp_ 不再被判成「缺能力」：垫片与适配器都在，缺的只是 jar 这一个输入。
        // 所以不带 jar 的裸 resolve 仍然给 Unsupported，但原因必须指向「去下发 jar / 用 resolveCsp」，
        // 否则用户会以为整个 TVBox 生态都不支持。
        val r = ScriptEntryResolver.resolve("csp_Demo")
        assertTrue(r is ScriptResolution.Unsupported, "没有 jar 时无法确定入口类，必须显式判失败")
        assertTrue("resolveCsp" in r.why, "原因要指向下一步动作，而不是笼统说缺能力：${r.why}")
        assertTrue("spider" in r.why, "原因里要点明缺的是配置里的 spider 字段：${r.why}")
    }

    @Test
    fun plainApiIsNotDynamic() {
        assertTrue(ScriptEntryResolver.resolve("http://api.example.com/provide/vod/") is ScriptResolution.Unsupported)
        assertTrue(!ScriptEntryResolver.isDynamic("http://api.example.com/vod/"))
        assertTrue(ScriptEntryResolver.isDynamic("js_demo.js"))
        assertTrue(ScriptEntryResolver.isDynamic("csp_Demo"))
    }

    @Test
    fun abiFailureDegradesInsteadOfCrashing() {
        val abi = object : DynamicSpiderAbi {
            override fun init(ext: String) = throw IllegalStateException("init 炸了")
            override fun home(): String = throw IllegalStateException("home 炸了")
            override fun category(tid: String, page: Int): String = throw IllegalStateException("category 炸了")
            override fun detail(id: String): String = throw IllegalStateException("detail 炸了")
            override fun search(keyword: String): String = throw IllegalStateException("search 炸了")
            override fun player(flag: String, url: String): String = throw IllegalStateException("player 炸了")
        }
        val logs = mutableListOf<String>()
        val spider = DynamicSpider(abi, "坏脚本", log = { logs += it })

        assertEquals(0, spider.homeContent().size, "首页失败退空列表")
        assertEquals(0, spider.categoryContent("电影").size)
        assertEquals(0, spider.searchContent("庆余年").size)
        assertNull(spider.detailContent("1"))
        // 播放失败必须退回直链，给用户一次自己试的机会
        assertEquals("http://x/a.m3u8", spider.playerContent("线路1", "http://x/a.m3u8").url)
        assertEquals(5, logs.count { "failed" in it }, "每个动作都要留一条日志，否则排查时不知道哪步挂了")
    }

    @Test
    fun categoriesFallBackToListWhenClassMissing() {
        // 真实采集站的 videolist 响应没有 class 字段，分类要从片单里推
        val abi = object : DynamicSpiderAbi {
            override fun init(ext: String) = Unit
            override fun home() = """{"list":[
                {"vod_id":1,"vod_name":"A","type_name":"电视剧"},
                {"vod_id":2,"vod_name":"B","type_name":"电影"},
                {"vod_id":3,"vod_name":"C","type_name":"电视剧"}]}"""
            override fun category(tid: String, page: Int) = ""
            override fun detail(id: String) = ""
            override fun search(keyword: String) = ""
            override fun player(flag: String, url: String) = ""
        }
        val spider = DynamicSpider(abi, "无 class 的源")
        spider.homeContent()
        assertEquals(listOf("电视剧", "电影").map(VodCategory::ofName), spider.categories)
    }

    @Test
    fun dynamicSpiderExposesCategoriesFromHome() {
        val abi = object : DynamicSpiderAbi {
            override fun init(ext: String) = Unit
            override fun home(): String = """{"class":[{"type_name":"电影"}],"list":[{"vod_id":1,"vod_name":"A"}]}"""
            override fun category(tid: String, page: Int) = """{"list":[{"vod_id":2,"vod_name":"B"}]}"""
            override fun detail(id: String) = """{"list":[{"vod_id":1,"vod_name":"A","vod_play_from":"L1","vod_play_url":"第1集${'$'}http://x/1"}]}"""
            override fun search(keyword: String) = """{"list":[]}"""
            override fun player(flag: String, url: String) = """{"url":"http://p/1.m3u8","parse":1}"""
        }
        val spider = DynamicSpider(abi, "测试脚本")
        assertEquals(1, spider.homeContent().size)
        assertEquals(listOf("电影").map(VodCategory::ofName), spider.categories)
        assertEquals("http://p/1.m3u8", spider.playerContent("L1", "http://x/1").url)
        assertEquals(1, spider.playerContent("L1", "http://x/1").parse)
    }

    @Test
    fun netBridgeDecodesHeadersAndRejectsWhenNotInstalled() {
        val captured = mutableMapOf<String, String>()
        SpiderNetBridge.install { _, headers -> captured.putAll(headers); "ok" }
        try {
            assertEquals("ok", SpiderNetBridge.req("http://x", """{"Referer":"https://r/"}"""))
            assertEquals("https://r/", captured["Referer"])
            assertEquals("", SpiderNetBridge.decodeHeaders("not json")["x"] ?: "")
        } finally {
            SpiderNetBridge.install(null)
        }
        val failed = runCatching { SpiderNetBridge.req("http://x", "") }
        assertTrue(failed.isFailure, "网络未注入时必须抛错，不能静默返回空串")
    }
}
