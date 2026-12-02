package com.example.mediahub.core

import com.example.mediahub.core.shim.CssSelectors
import com.example.mediahub.core.shim.GsonTree
import com.example.mediahub.core.shim.HtmlDom
import com.example.mediahub.core.shim.ShimHttp
import com.example.mediahub.core.shim.ShimRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShimCompatTest {

    // ---------- gson 垫片 ----------

    @Test
    fun gsonReadsNestedValuesLikeRealCrawlersDo() {
        val root = GsonTree.parse(
            """{"code":1,"list":[{"vod_id":"99653","vod_name":"测试\u7247 A","score":9}]}""",
        )
        assertEquals(1, GsonTree.int(GsonTree.get(root, "code")))
        val list = GsonTree.asList(GsonTree.get(root, "list"))
        assertEquals(1, list.size)
        val first = list.first()
        assertEquals("99653", GsonTree.string(GsonTree.get(first, "vod_id")))
        assertEquals("测试片 A", GsonTree.string(GsonTree.get(first, "vod_name")))
        assertEquals(9, GsonTree.int(GsonTree.get(first, "score")))
    }

    @Test
    fun gsonMissingFieldIsEmptyNotException() {
        val root = GsonTree.parse("""{"a":1}""")
        assertEquals("", GsonTree.string(GsonTree.get(root, "nope")))
        assertEquals(0, GsonTree.int(GsonTree.get(root, "nope")))
        assertFalse(GsonTree.has(root, "nope"))
        assertTrue(GsonTree.isNull(GsonTree.get(root, "nope")))
        assertNull(GsonTree.at(GsonTree.get(root, "a"), 3))
    }

    @Test
    fun gsonCoercesTypesTheWayJavaCallersExpect() {
        assertEquals(42, GsonTree.int("42"))
        assertEquals(0, GsonTree.int("abc"))
        assertEquals(42L, GsonTree.long(42))
        assertTrue(GsonTree.bool("true"))
        assertTrue(GsonTree.bool(1))
        assertFalse(GsonTree.bool("false"))
        assertEquals("12", GsonTree.string(12))
    }

    @Test
    fun gsonSerializeEscapesControlCharacters() {
        val json = GsonTree.serialize(
            linkedMapOf("name" to "a\"b\n中", "n" to 3, "ok" to true, "nil" to null),
        )
        assertEquals("""{"name":"a\"b\n中","n":3,"ok":true,"nil":null}""", json)
        val back = GsonTree.parse(json)
        assertEquals("a\"b\n中", GsonTree.string(GsonTree.get(back, "name")))
    }

    // ---------- jsoup DOM ----------

    @Test
    fun htmlParsesNestedTreeInDocumentOrder() {
        val root = HtmlDom.parse(
            """<div class="list"><ul><li><a href="/d/1">第一</a></li><li><a href="/d/2">第二</a></li></ul></div>""",
        )
        val links = CssSelectors.select(root, "div.list li a")
        assertEquals(2, links.size)
        assertEquals("第一", HtmlDom.text(links[0]))
        assertEquals("/d/1", HtmlDom.attr(links[0], "href"))
    }

    @Test
    fun htmlIgnoresScriptAndDecodesEntities() {
        val root = HtmlDom.parse(
            """<div><script>alert('x')</script><p>甲&nbsp;&amp;&nbsp;乙</p></div>""",
        )
        assertEquals("甲 & 乙", HtmlDom.text(root))
        assertFalse(HtmlDom.text(root).contains("alert"))
    }

    @Test
    fun htmlAttributeValueMayContainGreaterThan() {
        val root = HtmlDom.parse("""<a title="a > b" href="/x">标题</a>""")
        val a = CssSelectors.selectFirst(root, "a")!!
        assertEquals("a > b", HtmlDom.attr(a, "title"))
        assertEquals("标题", HtmlDom.text(a))
    }

    @Test
    fun htmlAbsUrlHandlesFourLinkShapes() {
        val base = "https://example.com/vod/index.html"
        val root = HtmlDom.parse(
            """<div><a id="a" href="https://cdn.com/x">1</a><a id="b" href="//cdn.com/y">2</a>""" +
                """<a id="c" href="/detail/3">3</a><a id="d" href="detail/4">4</a></div>""",
            base,
        )
        assertEquals("https://cdn.com/x", HtmlDom.absUrl(CssSelectors.selectFirst(root, "#a")!!, "href", base))
        assertEquals("https://cdn.com/y", HtmlDom.absUrl(CssSelectors.selectFirst(root, "#b")!!, "href", base))
        assertEquals("https://example.com/detail/3", HtmlDom.absUrl(CssSelectors.selectFirst(root, "#c")!!, "href", base))
        assertEquals("https://example.com/vod/detail/4", HtmlDom.absUrl(CssSelectors.selectFirst(root, "#d")!!, "href", base))
    }

    // ---------- CSS 选择器 ----------

    @Test
    fun cssSupportsIdClassAttributeAndDescendant() {
        val root = HtmlDom.parse(
            """<div id="main"><ul class="list"><li class="item on"><a href="/1">一</a></li>""" +
                """<li class="item"><a href="/2">二</a></li></ul></div>""",
        )
        assertEquals(1, CssSelectors.select(root, "#main").size)
        assertEquals(2, CssSelectors.select(root, "#main ul.list li.item").size)
        assertEquals(1, CssSelectors.select(root, "li.on a").size)
        assertEquals("一", HtmlDom.text(CssSelectors.selectFirst(root, "a[href=/1]")!!))
        assertEquals(2, CssSelectors.select(root, "a[href]").size)
    }

    @Test
    fun cssSupportsDirectChildCommaGroupsAndNoSpaceArrow() {
        val root = HtmlDom.parse(
            """<div id="a"><span class="x">1</span><div><span class="x">2</span></div></div>""" +
                """<p class="x">3</p>""",
        )
        assertEquals(1, CssSelectors.select(root, "#a > span.x").size)
        // 不带空格的 > 也要认，采集站的压缩 HTML 常这么写
        assertEquals(1, CssSelectors.select(root, "#a>span.x").size)
        assertEquals(2, CssSelectors.select(root, "#a span.x").size)
        assertEquals(3, CssSelectors.select(root, "span.x,p.x").size)
    }

    // ---------- okhttp3 策略 ----------

    @Test
    fun httpValidateUrlRejectsBadSchemesAndMissingHost() {
        assertEquals("https://a.com/x", ShimHttp.validateUrl("  https://a.com/x  "))
        assertFailsWith<IllegalArgumentException> { ShimHttp.validateUrl("") }
        assertFailsWith<IllegalArgumentException> { ShimHttp.validateUrl("/relative") }
        assertFailsWith<IllegalArgumentException> { ShimHttp.validateUrl("file:///etc/passwd") }
        assertFailsWith<IllegalArgumentException> { ShimHttp.validateUrl("https://") }
    }

    @Test
    fun httpMergeHeadersIsCaseInsensitiveAndKeepsLaterValue() {
        val merged = ShimHttp.mergeHeaders(
            mapOf("Referer" to "https://a.com", "X-One" to "1"),
            mapOf("referer" to "https://b.com", "X-Two" to "2"),
        )
        assertEquals(3, merged.size)
        assertEquals("https://b.com", merged["referer"])
        assertEquals("1", merged["X-One"])
    }

    @Test
    fun httpTimeoutConvertsUnitsAndClamps() {
        assertEquals(1000, ShimHttp.timeoutMs(1, "SECONDS"))
        assertEquals(60_000, ShimHttp.timeoutMs(1, "MINUTES"))
        assertEquals(120_000, ShimHttp.timeoutMs(10, "DAYS"))
        assertEquals(15_000, ShimHttp.timeoutMs(0, "SECONDS"))
        assertEquals(500, ShimHttp.timeoutMs(500, "nonsense"))
    }

    // ---------- 垫片清单 ----------

    @Test
    fun registryDiagnosesMissingShimInPlainLanguage() {
        assertTrue(ShimRegistry.isShimmed("com.google.gson.Gson"))
        assertTrue(ShimRegistry.isShimmed("okhttp3.OkHttpClient"))
        assertFalse(ShimRegistry.isShimmed("org.example.Random"))
        val why = ShimRegistry.describeMissing("com/google/gson/JsonParser")
        assertTrue(why != null && "gson" in why && "宿主垫片" in why)
        assertNull(ShimRegistry.describeMissing("org.example.Random"))
    }
}
