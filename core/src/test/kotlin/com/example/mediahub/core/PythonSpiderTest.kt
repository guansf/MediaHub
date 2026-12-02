package com.example.mediahub.core

import com.example.mediahub.core.dynamic.PythonCallGuard
import com.example.mediahub.core.dynamic.PythonContractException
import com.example.mediahub.core.dynamic.PythonEntryResolver
import com.example.mediahub.core.dynamic.PythonSpiderContract
import com.example.mediahub.core.dynamic.ScriptEntryResolver
import com.example.mediahub.core.dynamic.ScriptKind
import com.example.mediahub.core.dynamic.ScriptResolution
import com.example.mediahub.core.dynamic.ScriptTimeoutException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Python 爬虫的三块纯逻辑：入口模块名解析、返回 JSON 契约、超时降级。
 *
 * 真机上 Python 执行本身没法在 JVM 单测里跑（Chaquopy 只在 Android 上有运行时），
 * 所以把「能在这里想清楚的部分」全部下沉到 core：模块名校验、契约形状、超时后的状态。
 */
class PythonSpiderTest {

    // ---------- 入口解析 ----------

    @Test
    fun pyUnderscorePrefixResolvesToPyEntry() {
        val res = ScriptEntryResolver.resolve("py_demo_py_spider", ext = "api=http://x/api")
        assertTrue(res is ScriptResolution.Ok)
        val entry = (res as ScriptResolution.Ok).entry
        assertEquals(ScriptKind.PY, entry.kind)
        // ref 统一成 .py：下游只认文件名推模块名
        assertEquals("demo_py_spider.py", entry.ref)
        assertEquals("api=http://x/api", entry.ext)
        assertEquals("PY", entry.kind.label)
    }

    @Test
    fun pyFilePathAlsoResolvesToPyEntry() {
        val res = ScriptEntryResolver.resolve("assets://spiders/custom.py")
        assertTrue(res is ScriptResolution.Ok)
        val entry = (res as ScriptResolution.Ok).entry
        assertEquals(ScriptKind.PY, entry.kind)
        // assets:// 前缀剥掉，保留相对路径：解压脚本时要用它 open assets
        assertEquals("spiders/custom.py", entry.ref)
    }

    @Test
    fun pyIsRecognizedAsDynamicEvenBeforeResolving() {
        assertTrue(ScriptEntryResolver.isDynamic("py_anything"))
        assertTrue(ScriptEntryResolver.isDynamic("assets://spiders/x.py"))
        assertFalse(ScriptEntryResolver.isDynamic("https://api.example.com/vod"))
    }

    @Test
    fun illegalModuleNameIsRejectedWithActionableMessage() {
        // 中文名、带横线、空模块名：都要在这里被拦下，而不是等 CPython 抛 ModuleNotFoundError
        listOf("py_中文爬虫", "py_demo-spider").forEach { api ->
            val res = ScriptEntryResolver.resolve(api)
            assertTrue(res is ScriptResolution.Unsupported, "$api 应被拒绝")
        }
        val empty = ScriptEntryResolver.resolve("py_")
        assertTrue(empty is ScriptResolution.Unsupported)
        assertTrue((empty as ScriptResolution.Unsupported).why.contains("模块名"))
    }

    // ---------- 模块名解析 ----------

    @Test
    fun moduleOfHandlesAssetsFileAndBareNames() {
        assertEquals("demo_py_spider", PythonEntryResolver.moduleOf("demo_py_spider.py"))
        assertEquals("foo", PythonEntryResolver.moduleOf("assets://spiders/foo.py"))
        assertEquals("bar", PythonEntryResolver.moduleOf("file:///data/user/0/x/bar.py"))
        // 没有扩展名时原样返回（兼容配置里直接写模块名的情形）
        assertEquals("baz", PythonEntryResolver.moduleOf("baz"))
    }

    @Test
    fun validateModuleRejectsNonIdentifiers() {
        assertNull(PythonEntryResolver.validateModule("demo_py_spider"))
        assertNull(PythonEntryResolver.validateModule("_private"))
        assertTrue(PythonEntryResolver.validateModule("1st")!!.contains("不合法"))
        assertTrue(PythonEntryResolver.validateModule("中文")!!.contains("不合法"))
        assertTrue(PythonEntryResolver.validateModule("class")!!.contains("关键字"))
        assertTrue(PythonEntryResolver.validateModule("")!!.contains("为空"))
    }

    // ---------- JSON 契约 ----------

    @Test
    fun validHomeJsonPassesThrough() {
        val raw = """{"class":[{"type_id":"1","type_name":"电影"}],"list":[{"vod_id":1,"vod_name":"A"}]}"""
        assertEquals(raw, PythonSpiderContract.validate("home", raw))
    }

    @Test
    fun surroundingDebugOutputIsSliced() {
        // 脚本里 print 调试输出很常见，宿主负责切出 JSON 段
        val raw = "debug: start\n{\"list\":[{\"vod_id\":1}]}\ndebug: end"
        val out = PythonSpiderContract.validate("category", raw)
        assertEquals("""{"list":[{"vod_id":1}]}""", out)
    }

    @Test
    fun missingListFieldIsExplained() {
        val e = assertFailsWith<PythonContractException> {
            PythonSpiderContract.validate("home", """{"data":[{"vod_id":1}]}""")
        }
        // 错误信息要能直接照着改：指出缺什么、实际有什么
        assertTrue(e.message!!.contains("list"))
        assertTrue(e.message!!.contains("data"))
    }

    @Test
    fun topLevelArrayIsRejectedWithWrapperHint() {
        val e = assertFailsWith<PythonContractException> {
            PythonSpiderContract.validate("search", """[{"vod_id":1}]""")
        }
        assertTrue(e.message!!.contains("list"))
    }

    @Test
    fun emptyDetailListIsRejectedButEmptySearchIsFine() {
        assertFailsWith<PythonContractException> {
            PythonSpiderContract.validate("detail", """{"list":[]}""")
        }
        // 搜索无结果属正常业务，不该报错
        assertEquals("""{"list":[]}""", PythonSpiderContract.validate("search", """{"list":[]}"""))
    }

    @Test
    fun blankReturnExplainsLikelyCause() {
        val e = assertFailsWith<PythonContractException> {
            PythonSpiderContract.validate("home", "   ")
        }
        assertTrue(e.message!!.contains("空字符串"))
    }

    @Test
    fun brokenJsonMentionsDumpsHelper() {
        val e = assertFailsWith<PythonContractException> {
            PythonSpiderContract.validate("home", """{"list":[{"vod_id":1}""")
        }
        assertTrue(e.message!!.contains("JSON"))
    }

    @Test
    fun playerRequiresUrl() {
        val ok = """{"url":"http://x/a.mp4","parse":0}"""
        assertEquals(ok, PythonSpiderContract.validate("player", ok))
        val e = assertFailsWith<PythonContractException> {
            PythonSpiderContract.validate("player", """{"url":"","parse":0}""")
        }
        assertTrue(e.message!!.contains("url"))
    }

    // ---------- 超时降级 ----------

    @Test
    fun timeoutMarksGuardDegradedAndFailsFastAfterwards() {
        val guard = PythonCallGuard(timeoutMs = 1_000, maxConsecutiveTimeouts = 1)
        guard.ensureUsable()
        val timeout = guard.onTimeout("home")
        assertTrue(timeout is ScriptTimeoutException)
        // 关键点要说清楚：CPython 停不下来，所以标记不可用而不是假装已中断
        assertTrue(timeout.message!!.contains("无法从外部强制中断"))
        assertTrue(guard.isDegraded())

        val e = assertFailsWith<ScriptTimeoutException> { guard.ensureUsable() }
        assertTrue(e.message!!.contains("不可用"))
    }

    @Test
    fun successResetsCounterBeforeDegrade() {
        val guard = PythonCallGuard(timeoutMs = 500, maxConsecutiveTimeouts = 2)
        guard.onTimeout("home")
        assertFalse(guard.isDegraded(), "第一次超时不该立即降级")
        guard.onSuccess()
        guard.onTimeout("home")
        // 中间成功过就重新计数，仍未降级
        assertFalse(guard.isDegraded())
        guard.onTimeout("home")
        assertTrue(guard.isDegraded())
    }

    @Test
    fun resetRestoresGuardAfterFix() {
        val guard = PythonCallGuard(timeoutMs = 500, maxConsecutiveTimeouts = 1)
        guard.onTimeout("search")
        assertTrue(guard.isDegraded())
        guard.reset()
        assertFalse(guard.isDegraded())
        guard.ensureUsable()
    }
}
