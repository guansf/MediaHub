package com.example.mediahub.core

import com.example.mediahub.core.config.ConfigKind
import com.example.mediahub.core.config.ConfigRepository
import com.example.mediahub.core.config.JsonComments
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * TVBox 旧格式兼容：带注释 / 尾逗号的配置必须能解析。
 *
 * 最容易写错的是把字符串里的 `//` 也当注释 —— URL 会变成 `"https:`，
 * 配置看着「解析成功」但站点全废，所以这里专门用 URL 做回归。
 */
class JsonCommentsTest {

    @Test
    fun `行注释被剥掉且保留换行`() {
        val src = """
            {
              // 这是字段说明
              "spider": "a.jar", // 行尾注释
              "sites": []
            }
        """.trimIndent()
        val out = JsonComments.strip(src)
        assertTrue(!out.contains("字段说明"))
        assertTrue(!out.contains("行尾注释"))
        assertTrue(out.contains("\"spider\": \"a.jar\","))
        // 换行必须留：否则相邻两行的 token 会被粘在一起，报错行号也对不上
        assertEquals(2, out.lines().count { it.contains("\"spider\"") || it.contains("\"sites\"") })
    }

    @Test
    fun `块注释跨多行被剥掉`() {
        val src = """
            {
              /*
               * 多行说明
               */
              "flags": ["VIP"]
            }
        """.trimIndent()
        val out = JsonComments.strip(src)
        assertTrue(!out.contains("多行说明"))
        assertTrue(!out.contains("*"))
        assertTrue(out.contains("\"flags\": [\"VIP\"]"))
    }

    @Test
    fun `URL 里的双斜杠不被当成注释`() {
        val src = """{"api": "https://api.example.com/vod", "proxy": "http://a.b/c"}"""
        val out = JsonComments.strip(src)
        // 正则替换的典型翻车现场：https: 后面被削掉
        assertTrue(out.contains("https://api.example.com/vod"), "实际=$out")
        assertTrue(out.contains("http://a.b/c"), "实际=$out")
    }

    @Test
    fun `字符串里的块注释起始符同样保留`() {
        val src = """{"note": "路径 /* 不是注释 */ 结尾"}"""
        assertEquals(src, JsonComments.strip(src))
    }

    @Test
    fun `转义引号不会提前结束字符串状态`() {
        // \" 之后仍在字符串内，紧随的 // 属于内容而非注释
        val src = """{"note": "他说\"你好\" // 这句是内容", "n": 1}"""
        val out = JsonComments.strip(src)
        assertTrue(out.contains("这句是内容"), "实际=$out")
        assertTrue(out.contains("\"n\": 1"))
    }

    @Test
    fun `尾逗号在对象和数组里都被去掉`() {
        val src = """{"sites": [1, 2, ], "parses": [], }"""
        val out = JsonComments.stripTrailingCommas(src)
        assertEquals("""{"sites": [1, 2 ], "parses": [] }""", out)
    }

    @Test
    fun `字符串里的逗号方括号不被误删`() {
        val src = """{"note": "结尾,] 是内容"}"""
        assertEquals(src, JsonComments.stripTrailingCommas(src))
    }

    @Test
    fun `没有注释时原文返回`() {
        val src = """{"a":1,"b":"https://x/y"}"""
        assertEquals(src, JsonComments.normalize(src))
    }

    @Test
    fun `带注释的多仓配置能端到端加载`() {
        val root = """
            {
              // 多仓：urls 里每条是一条线路
              "urls": [
                { "name": "主线A", "url": "http://line-a/config.json" }, // 主用
                { "name": "备用B", "url": "http://line-b/config.json" },
              ]
            }
        """.trimIndent()
        val lineA = """
            {
              /* 单仓配置 */
              "spider": "http://line-a/spider.jar;md5;abc",
              "sites": [
                { "key": "a1", "name": "A站", "type": 1, "api": "http://line-a/api", "searchable": 1 },
              ],
              "flags": ["VIP"],
            }
        """.trimIndent()
        // 注意不能写 `ConfigRepository { url -> … }`：第二个参数是 store，尾随 lambda 会被
        // 归到 store 上（`store` 为函数类型才合法），必须显式命名 fetcher。
        val repo = ConfigRepository(fetcher = { url: String ->
            when {
                url.endsWith("root.json") -> root
                url.contains("line-a") -> lineA
                else -> throw IllegalStateException("unexpected $url")
            }
        })
        val state = repo.load("http://host/root.json")
        assertEquals(ConfigKind.COLLECTION, state.kind)
        assertEquals(2, state.lineCount)
        assertEquals("主线A", state.activeLine?.name)
        assertEquals("A站", state.config.sites.first().name)
        assertEquals("http://line-a/api", state.config.sites.first().api)
        assertEquals(listOf("VIP"), state.config.flags)
    }

    @Test
    fun `整份配置被注释掉时退化为空对象而不是崩溃`() {
        // 空文本会让 Json.parse 返回 null，上层 asObject 兜成空 map
        val out = JsonComments.normalize("// 全被注释了\n// 没有内容\n")
        assertTrue(out.isBlank(), "实际=$out")
        val repo = ConfigRepository(fetcher = { _: String -> """{"sites": []}""" })
        assertEquals(0, repo.load("http://h/c.json").config.sites.size)
    }
}
