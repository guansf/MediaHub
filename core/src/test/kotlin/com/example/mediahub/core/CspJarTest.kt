package com.example.mediahub.core

import com.example.mediahub.core.dynamic.CspResolver
import com.example.mediahub.core.dynamic.JarClassIndex
import com.example.mediahub.core.dynamic.JarDeliveryParser
import com.example.mediahub.core.dynamic.JarIntegrity
import com.example.mediahub.core.dynamic.JarIntegrityException
import com.example.mediahub.core.dynamic.ScriptEntryResolver
import com.example.mediahub.core.dynamic.ScriptKind
import com.example.mediahub.core.dynamic.ScriptResolution
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * csp_ 链路的两个纯逻辑环节：`spider` 字段的下发解析 + 入口类名推导。
 *
 * 这层不联网、不加载 dex，所以能被完整单测覆盖。真正「jar 能不能跑」留给真机，
 * 但「下载地址解析对不对、md5 该不该拒绝、类名推导会不会猜错」这些必须先锁死 ——
 * 它们出错的现场表现都是「片单为空」，事后极难分辨是哪一环。
 */
class CspJarTest {

    // ---------- spider 字段解析 ----------

    @Test
    fun parsesSingleJarUrl() {
        val list = JarDeliveryParser.parse("https://cdn.example.com/tv/spider.jar")
        assertEquals(1, list.size)
        assertEquals("https://cdn.example.com/tv/spider.jar", list[0].url)
        assertEquals("", list[0].md5, "没写 md5 就不校验，而不是当成空值去比对")
        assertEquals("spider.jar", list[0].fileName)
    }

    @Test
    fun parsesMd5Suffix() {
        val hash = "0A1B2C3D4E5F60718293A4B5C6D7E8F9"
        val list = JarDeliveryParser.parse("https://cdn.example.com/spider.jar;md5;$hash")
        assertEquals(1, list.size)
        assertEquals(hash.lowercase(), list[0].md5, "md5 统一小写，比较时不区分大小写")
    }

    @Test
    fun parsesMd5WithoutKeyword() {
        val hash = "0a1b2c3d4e5f60718293a4b5c6d7e8f9"
        val list = JarDeliveryParser.parse("https://cdn.example.com/spider.jar;$hash")
        assertEquals(hash, list[0].md5, "省掉 md5 关键字的写法也要认")
    }

    @Test
    fun parsesMultipleJarsAndDeduplicates() {
        val field = "https://a.com/x.jar;md5;${"a".repeat(32)}|https://b.com/y.jar|https://a.com/x.jar"
        val list = JarDeliveryParser.parse(field)
        assertEquals(2, list.size, "同一份 jar 出现两次只下发一次")
        assertEquals("https://a.com/x.jar", list[0].url, "顺序即优先级，保留先出现的")
        assertEquals("a".repeat(32), list[0].md5)
    }

    @Test
    fun rejectsNonUrlParagraphs() {
        assertTrue(JarDeliveryParser.parse("").isEmpty())
        assertTrue(JarDeliveryParser.parse("   ").isEmpty())
        assertTrue(JarDeliveryParser.parse(";;;").isEmpty(), "纯分隔符不能变成一条空地址")
        assertTrue(JarDeliveryParser.parse("spider.jar;md5;${"b".repeat(32)}").isEmpty(), "没有 scheme 的裸路径不猜")
    }

    @Test
    fun keepsQueryStringInUrlButStripsItFromFileName() {
        val list = JarDeliveryParser.parse("https://cdn.example.com/d/spider.jar?sign=abc&t=1")
        assertEquals("https://cdn.example.com/d/spider.jar?sign=abc&t=1", list[0].url)
        assertEquals("spider.jar", list[0].fileName, "落盘文件名不能带 query")
    }

    @Test
    fun zipExtensionIsFlaggedAsBundle() {
        assertTrue(JarDeliveryParser.parse("https://cdn.example.com/jar.zip")[0].looksLikeBundle)
        assertTrue(!JarDeliveryParser.parse("https://cdn.example.com/jar.jar")[0].looksLikeBundle)
    }

    @Test
    fun invalidMd5IsTreatedAsAbsent() {
        val list = JarDeliveryParser.parse("https://cdn.example.com/spider.jar;md5;not-a-hash")
        assertEquals("", list[0].md5, "非法校验值宁可忽略，也不能拿它去拒绝一个合法 jar")
    }

    // ---------- md5 校验 ----------

    @Test
    fun verifyAcceptsMatchingHash() {
        val bytes = "hello-spider".toByteArray()
        val hash = JarIntegrity.md5Hex(bytes)
        val delivery = JarDeliveryParser.parse("https://cdn.example.com/s.jar;md5;$hash")[0]
        assertEquals(hash, delivery.verify(bytes))
    }

    @Test
    fun verifyRejectsTamperedJar() {
        val bytes = "<html>404</html>".toByteArray() // CDN 返回错误页的典型现场
        val delivery = JarDeliveryParser.parse("https://cdn.example.com/s.jar;md5;${"c".repeat(32)}")[0]
        val e = assertFailsWith<JarIntegrityException> { delivery.verify(bytes) }
        assertTrue("期望" in e.message.orEmpty() && "实际" in e.message.orEmpty(), "要同时给出期望值与实际值：${e.message}")
    }

    @Test
    fun verifySkippedWhenNoHashDeclared() {
        val delivery = JarDeliveryParser.parse("https://cdn.example.com/s.jar")[0]
        assertEquals(JarIntegrity.md5Hex(byteArrayOf(1, 2, 3)), delivery.verify(byteArrayOf(1, 2, 3)))
    }

    // ---------- jar 结构探测 ----------

    @Test
    fun indexesClassEntriesAndSkipsInnerClasses() {
        val jar = jarOf(
            "com/github/catvod/spider/AppYs.class" to byteArrayOf(1),
            "com/github/catvod/spider/AppYs\$1.class" to byteArrayOf(2),
            "META-INF/MANIFEST.MF" to byteArrayOf(3),
            "com/example/Util.class" to byteArrayOf(4),
        )
        val names = JarClassIndex.classNames(jar)
        assertEquals(listOf("com.github.catvod.spider.AppYs", "com.example.Util"), names)
    }

    @Test
    fun dexJarHasNoClassIndex() {
        // 真实的 TVBox 爬虫 jar 就是这样：里面只有 classes.dex。
        // 这类 jar 扫不出类名，必须走「按候选逐个 loadClass 试」的路径。
        val jar = jarOf("classes.dex" to byteArrayOf(0x64, 0x65, 0x78))
        assertTrue(JarClassIndex.classNames(jar).isEmpty())
    }

    @Test
    fun splitsBundleIntoJars() {
        val inner = jarOf("classes.dex" to byteArrayOf(9))
        val bundle = jarOf("spider-a.jar" to inner, "spider-b.jar" to inner, "readme.txt" to byteArrayOf(1))
        val blobs = JarClassIndex.splitBundle(bundle)
        assertEquals(2, blobs.size)
        assertEquals("spider-a.jar", blobs[0].name, "条目名取末段，bundle 里可能带目录")
        assertTrue(blobs[0].bytes.contentEquals(inner), "拆出来的必须是完整 jar 字节，不能只剩条目头")
    }

    @Test
    fun plainJarIsNotBundle() {
        assertTrue(JarClassIndex.splitBundle(jarOf("classes.dex" to byteArrayOf(1))).isEmpty())
    }

    @Test
    fun spiderClassListIsForErrorMessages() {
        val names = listOf("com.github.catvod.spider.A", "com.github.catvod.spider.B", "com.x.Util")
        assertEquals(listOf("com.github.catvod.spider.A", "com.github.catvod.spider.B"), JarClassIndex.spiderClasses(names))
    }

    // ---------- 类名推导 ----------

    @Test
    fun defaultPackageComesFirst() {
        val cand = CspResolver.candidates("AppYs")
        assertEquals("com.github.catvod.spider.AppYs", cand.first(), "TVBox 的约定就是这个包 + 原名")
        assertTrue("com.github.catvod.spider.AppYsSpider" in cand, "带 Spider 后缀的写法也要能推出来")
        assertEquals(cand.size, cand.distinct().size, "候选不能重复")
    }

    @Test
    fun dottedKeyIsTreatedAsFqcn() {
        assertEquals(listOf("com.foo.Bar"), CspResolver.candidates("com.foo.Bar"))
    }

    @Test
    fun locatesByConvention() {
        val names = listOf("com.github.catvod.spider.AppYs", "com.github.catvod.spider.Other")
        assertEquals("com.github.catvod.spider.AppYs", CspResolver.locate("AppYs", names))
    }

    @Test
    fun locatesWhenOnlySpiderSuffixFormExists() {
        val names = listOf("com.github.catvod.spider.AppYsSpider")
        assertEquals("com.github.catvod.spider.AppYsSpider", CspResolver.locate("AppYs", names))
    }

    @Test
    fun locateReturnsNullWithoutIndex() {
        assertNull(CspResolver.locate("AppYs", emptyList()), "dex jar 没有索引，必须交给试加载而不是瞎猜")
    }

    @Test
    fun lenientLocateRequiresUniqueSimpleName() {
        val unique = listOf("com.example.mediahub.spider.CatVodDemoSpider")
        assertEquals("com.example.mediahub.spider.CatVodDemoSpider", CspResolver.locateLenient("CatVodDemoSpider", unique))

        val ambiguous = listOf("com.a.Foo", "com.b.Foo")
        assertNull(CspResolver.locateLenient("Foo", ambiguous), "多个同名类时宁可失败，猜错会加载到别的站点爬虫")
    }

    // ---------- 组合：csp_Xxx → entry ----------

    @Test
    fun resolveCspBuildsJarEntryFromIndex() {
        val names = listOf("com.github.catvod.spider.AppYs")
        val r = ScriptEntryResolver.resolveCsp(
            api = "csp_AppYs",
            jarRef = "spider.jar",
            classNames = names,
            ext = "site=1",
        )
        assertTrue(r is ScriptResolution.Ok)
        assertEquals(ScriptKind.JAR, r.entry.kind)
        assertEquals("com.github.catvod.spider.AppYs", r.entry.className)
        assertEquals("AppYs", r.entry.cspKey)
        assertEquals("csp_AppYs", r.entry.origin)
        assertEquals("site=1", r.entry.ext)
    }

    @Test
    fun resolveCspAcceptsClassNameFromTrialLoad() {
        // dex jar 的真实路径：宿主逐候选 loadClass 试出类名后回填
        val r = ScriptEntryResolver.resolveCsp(
            api = "csp_CatVodDemoSpider",
            jarRef = "spider.jar",
            classNames = emptyList(),
            resolvedClassName = "com.example.mediahub.spider.CatVodDemoSpider",
        )
        assertTrue(r is ScriptResolution.Ok)
        assertEquals("com.example.mediahub.spider.CatVodDemoSpider", r.entry.className)
    }

    @Test
    fun resolveCspFailsWithoutJar() {
        val r = ScriptEntryResolver.resolveCsp("csp_AppYs", jarRef = "")
        assertTrue(r is ScriptResolution.Unsupported)
        assertTrue("spider" in r.why, "要指出缺的是配置里的 spider 字段：${r.why}")
    }

    @Test
    fun resolveCspFailureExplainsDexJarAndCandidates() {
        val r = ScriptEntryResolver.resolveCsp("csp_AppYs", jarRef = "https://cdn/spider.jar", classNames = emptyList())
        assertTrue(r is ScriptResolution.Unsupported)
        assertTrue("dex" in r.why, "dex jar 要说明为什么推不出来：${r.why}")
        assertTrue("com.github.catvod.spider.AppYs" in r.why, "要把试过的候选列出来：${r.why}")
    }

    @Test
    fun resolveCspFailureListsAvailableSpiderClasses() {
        val names = listOf("com.github.catvod.spider.Other", "com.github.catvod.spider.More")
        val r = ScriptEntryResolver.resolveCsp("csp_AppYs", jarRef = "https://cdn/spider.jar", classNames = names)
        assertTrue(r is ScriptResolution.Unsupported)
        assertTrue("com.github.catvod.spider.Other" in r.why, "报错要告诉用户 jar 里到底有什么：${r.why}")
    }

    @Test
    fun nonCspApiIsRejected() {
        assertNull(CspResolver.keyOf("js_app.js"))
        assertNull(CspResolver.keyOf("csp_"))
        assertTrue(ScriptEntryResolver.resolveCsp("js_app.js", jarRef = "x.jar") is ScriptResolution.Unsupported)
    }

    // ---------- 造 jar 的工具 ----------

    private fun jarOf(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
