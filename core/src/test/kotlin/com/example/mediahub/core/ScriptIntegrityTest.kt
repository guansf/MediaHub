package com.example.mediahub.core

import com.example.mediahub.core.dynamic.ScriptIntegrity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 远程 JS 下发前的摘要校验：防止脚本被替换后仍能回宿主网络发数据。 */
class ScriptIntegrityTest {

    private val script = """function home() { return '{"list":[]}'; }"""

    @Test
    fun emptyDeclarationSkipsCheck() {
        val actual = ScriptIntegrity.verify(script, "")
        assertEquals(64, actual.length)
        assertTrue(ScriptIntegrity.matches(script, "  "))
        assertTrue(ScriptIntegrity.matches(script, "none"))
    }

    @Test
    fun prefixedSha256Passes() {
        val digest = ScriptIntegrity.sha256(script)
        assertEquals(digest, ScriptIntegrity.verify(script, "sha256:$digest"))
        assertTrue(ScriptIntegrity.matches(script, "SHA256:${digest.uppercase()}"))
    }

    @Test
    fun bareHexIsTreatedAsSha256() {
        val digest = ScriptIntegrity.sha256(script)
        assertTrue(ScriptIntegrity.matches(script, digest))
    }

    @Test
    fun tamperedScriptIsRejected() {
        val digest = ScriptIntegrity.sha256(script)
        try {
            ScriptIntegrity.verify("$script\n// injected", "sha256:$digest")
            fail("脚本被改过必须拒绝")
        } catch (e: ScriptIntegrity.ScriptIntegrityException) {
            assertTrue(e.message!!.contains("脚本校验失败"))
            assertTrue(e.message!!.contains("期望"))
        }
    }

    @Test
    fun malformedDeclarationIsRejected() {
        try {
            ScriptIntegrity.verify(script, "sha256:not-a-hex")
            fail("非法摘要声明必须拒绝，而不是静默跳过")
        } catch (e: ScriptIntegrity.ScriptIntegrityException) {
            assertTrue(e.message!!.contains("格式非法"))
        }
        assertFalse(ScriptIntegrity.matches(script, "md5:abcdef"))
    }

    @Test
    fun sha256IsStableAcrossCalls() {
        assertEquals(ScriptIntegrity.sha256(script), ScriptIntegrity.sha256(script))
        assertTrue(ScriptIntegrity.sha256(script) != ScriptIntegrity.sha256("$script "))
    }
}
