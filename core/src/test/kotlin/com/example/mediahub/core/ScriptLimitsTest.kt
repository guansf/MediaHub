package com.example.mediahub.core

import com.example.mediahub.core.dynamic.DynamicSpider
import com.example.mediahub.core.dynamic.JsSpiderHost
import com.example.mediahub.core.dynamic.ScriptLimits
import com.example.mediahub.core.dynamic.ScriptTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 脚本资源上限：按站配置，且旧的构造方式不受影响。 */
class ScriptLimitsTest {

    @Test
    fun defaultsMatchLegacyBehaviour() {
        assertEquals(15_000L, ScriptLimits.DEFAULT.timeoutMs)
        assertEquals(10_000, ScriptLimits.DEFAULT.instructionSlice)
    }

    @Test
    fun limitsConstructorAcceptsCustomValues() {
        val host = JsSpiderHost(
            script = """function home() { return '{"list":[]}'; }""",
            scriptName = "limits.js",
            log = {},
            limits = ScriptLimits(timeoutMs = 3_000, instructionSlice = 500),
        )
        // 正常脚本在自定义上限下仍可用，说明配置没把引擎弄坏
        assertEquals(0, DynamicSpider(host, "自定义上限源").homeContent().size)
        host.close()
    }

    @Test
    fun customTimeoutStillInterruptsLoop() {
        val host = JsSpiderHost(
            script = "function home() { while (true) { } }",
            scriptName = "loop.js",
            log = {},
            limits = ScriptLimits(timeoutMs = 400, instructionSlice = 500),
        )
        val started = System.currentTimeMillis()
        try {
            host.home()
            fail("死循环必须超时")
        } catch (e: ScriptTimeoutException) {
            assertTrue(e.message!!.contains("超时"))
        }
        assertTrue("应在 1 秒级拦截，实际 ${System.currentTimeMillis() - started}ms",
            System.currentTimeMillis() - started < 2_000)
        host.close()
    }

    @Test
    fun legacyTimeoutMsParameterStillWorks() {
        // 老调用点（测试与 AppState）只传 timeoutMs，必须继续可用
        val host = JsSpiderHost(script = "function home(){return '[]';}", timeoutMs = 2_000)
        assertEquals("[]", host.home())
        host.close()
    }

    @Test
    fun invalidLimitsAreRejected() {
        try {
            ScriptLimits(timeoutMs = 0)
            fail("timeoutMs 必须为正数")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("timeoutMs"))
        }
        try {
            ScriptLimits(instructionSlice = -1)
            fail("instructionSlice 必须为正数")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("instructionSlice"))
        }
    }
}
