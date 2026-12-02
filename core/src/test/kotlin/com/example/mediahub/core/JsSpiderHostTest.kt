package com.example.mediahub.core

import com.example.mediahub.core.dynamic.DynamicSpider
import com.example.mediahub.core.dynamic.JsSpiderHost
import com.example.mediahub.core.dynamic.ScriptTimeoutException
import com.example.mediahub.core.dynamic.SpiderNetBridge
import com.example.mediahub.core.vod.VodCategory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * JS 爬虫引擎单测：真的用 Rhino 跑脚本，不是打桩。
 *
 * 这些用例的价值在于「解析逻辑不必等真机」——脚本写得对不对、req 回调通不通、
 * 死循环拦不拦得住，JVM 上就能先确认，真机只剩验证引擎在 ART 上的可用性。
 */
class JsSpiderHostTest {

    private fun host(script: String, timeoutMs: Long = 5_000): JsSpiderHost =
        JsSpiderHost(script = script, scriptName = "test.js", log = {}, timeoutMs = timeoutMs)

    @Test
    fun jsHomeProducesCatalog() {
        val js = """
            function home() {
              return JSON.stringify({
                "class": [{"type_id": "1", "type_name": "电影"}],
                "list": [{"vod_id": 1, "vod_name": "JS 出品的片", "type_name": "电影"}]
              });
            }
        """.trimIndent()
        val spider = DynamicSpider(host(js), "JS 测试源")
        val list = spider.homeContent()
        assertEquals(1, list.size)
        assertEquals("JS 出品的片", list[0].name)
        assertEquals(listOf(VodCategory("1", "电影")), spider.categories, "class 里的 type_id 要留下来，翻页得按它查")
    }

    @Test
    fun jsReqBridgesToHostHttpWithHeaders() {
        val seen = mutableListOf<Pair<String, Map<String, String>>>()
        SpiderNetBridge.install { url, headers ->
            seen += url to headers
            """{"list":[{"vod_id":9,"vod_name":"来自真实请求"}]}"""
        }
        val js = """
            function home() {
              return req("http://api.test/vod?ac=videolist", {headers: {Referer: "https://site/"}});
            }
        """.trimIndent()
        val spider = DynamicSpider(host(js), "JS 网络源")
        try {
            val list = spider.homeContent()
            assertEquals("来自真实请求", list[0].name, "脚本拿到的响应要原样回流到模型层")
            assertEquals("http://api.test/vod?ac=videolist", seen[0].first)
            assertEquals("https://site/", seen[0].second["Referer"], "headers 必须带到宿主 HTTP 层")
        } finally {
            SpiderNetBridge.install(null)
        }
    }

    @Test
    fun jsReceivesCategoryArguments() {
        val js = """
            function category(tid, page) {
              return '{"list":[{"vod_id":"' + tid + '-' + page + '","vod_name":"参数透传"}]}';
            }
        """.trimIndent()
        val spider = DynamicSpider(host(js), "JS 分类源")
        val list = spider.categoryContent("电影")
        assertEquals("电影-1", list[0].id, "tid 与 page 都要按顺序传进脚本")
    }

    @Test
    fun jsPlayerReturnsParseFlag() {
        val js = """
            function player(flag, url) {
              return JSON.stringify({url: "http://parsed/movie.m3u8", parse: 1, headers: {Referer: "https://vip/"}});
            }
        """.trimIndent()
        val spider = DynamicSpider(host(js), "JS 解析源")
        val content = spider.playerContent("VIP", "http://raw/1")
        assertEquals(1, content.parse)
        assertEquals("https://vip/", content.headers["Referer"])
    }

    @Test
    fun missingFunctionDegradesToEmpty() {
        val js = """function home() { return '{"list":[]}'; }"""
        val logs = mutableListOf<String>()
        val spider = DynamicSpider(JsSpiderHost(js, log = { logs += it }), "半残脚本")
        assertEquals(0, spider.homeContent().size)
        assertEquals(0, spider.searchContent("任意").size, "没实现的动作返回空，不该抛错")
    }

    @Test
    fun syntaxErrorIsContained() {
        // 少一个右括号：脚本自身有语法错，必须只影响这个源，不能把进程带走
        val js = """function home() { return '{"list":[]}'; """
        val logs = mutableListOf<String>()
        val spider = DynamicSpider(host(js), "语法错误脚本", log = { logs += it })
        assertEquals(0, spider.homeContent().size)
        assertTrue(logs.any { "failed" in it }, "启动失败要留日志，否则用户只看到空片单")
    }

    @Test
    fun infiniteLoopIsInterrupted() {
        val js = """function home() { while (true) { } }"""
        val spider = DynamicSpider(host(js, timeoutMs = 800), "死循环脚本")
        val started = System.currentTimeMillis()
        assertEquals(0, spider.homeContent().size, "超时后必须降级，不能把手机卡死")
        val cost = System.currentTimeMillis() - started
        assertTrue(cost < 4_000, "超时拦截应在 1 秒级生效，实际 ${cost}ms")
    }

    @Test
    fun timeoutSurfacesAsTypedException() {
        val js = """function home() { while (true) { } }"""
        val h = host(js, timeoutMs = 600)
        val e = assertFailsWith<ScriptTimeoutException> { h.home() }
        assertTrue("超时" in e.message.orEmpty())
        h.close()
    }

    @Test
    fun javaAccessIsBlocked() {
        // 四条常见越权路径：反射取系统属性、直接 new 文件、Class.forName、importPackage。
        // 任何一条成功都说明沙箱破了，脚本就能读本地文件甚至调 Runtime。
        val js = """
            function home() {
              var escaped = [];
              function probe(name, fn) {
                try { if (fn()) escaped.push(name); } catch (e) { }
              }
              probe("System", function () { return java.lang.System.getProperty("user.dir"); });
              probe("File", function () { return new java.io.File("/").exists(); });
              probe("Class", function () { return java.lang.Class.forName("java.lang.Runtime"); });
              probe("importPackage", function () { importPackage(java.io); return new java.io.File("/"); });
              return JSON.stringify({list: [{vod_id: 1, vod_name: "escaped=" + escaped.join(",")}]});
            }
        """.trimIndent()
        val spider = DynamicSpider(host(js), "越权脚本")
        val name = spider.homeContent()[0].name
        assertEquals("escaped=", name, "四条越权路径都不应成功，实际=$name")
    }

    @Test
    fun joinUrlPreludeAvailable() {
        val js = """
            function home() {
              return '{"list":[{"vod_id":1,"vod_name":"' + joinUrl("http://a.com/api/", "/vod/1") + '"}]}';
            }
        """.trimIndent()
        val name = DynamicSpider(host(js), "工具函数").homeContent()[0].name
        assertEquals("http://a.com/api/vod/1", name)
    }

    @Test
    fun jsInitReceivesExt() {
        val js = """
            var api = "";
            function init(ext) { api = ext; }
            function home() { return JSON.stringify({list: [{vod_id: 1, vod_name: "ext=" + api}]}); }
        """.trimIndent()
        val h = host(js)
        try {
            h.init("api=http://site/")
            val spider = DynamicSpider(h, "ext 源")
            assertEquals("ext=api=http://site/", spider.homeContent()[0].name, "init(ext) 必须把站点 ext 交给脚本")
        } finally {
            h.close()
        }
    }
}
