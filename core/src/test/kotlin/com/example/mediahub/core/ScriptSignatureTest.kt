package com.example.mediahub.core

import com.example.mediahub.core.dynamic.ScriptSignature
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64

/** 脚本签名验签：摘要防传输损坏，签名防持有配置源的中间人伪造。 */
class ScriptSignatureTest {

    private val script = """function home() { return '{"list":[]}'; }"""

    private data class Keys(val sign: Signature, val publicB64: String)

    private fun keyPair(): Pair<java.security.PrivateKey, String> {
        val kpg = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
        val pair = kpg.generateKeyPair()
        return pair.private to ScriptSignature.encodePublicKey(pair.public.encoded)
    }

    private fun sign(script: String, private: java.security.PrivateKey): String {
        val sig = Signature.getInstance("SHA256withRSA")
        sig.initSign(private)
        sig.update(script.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(sig.sign())
    }

    @Test
    fun validSignaturePasses() {
        val (private, pub) = keyPair()
        assertTrue(ScriptSignature.verify(script, sign(script, private), pub))
    }

    @Test
    fun tamperedScriptFails() {
        val (private, pub) = keyPair()
        val signature = sign(script, private)
        assertFalse(ScriptSignature.verify("$script\n// injected", signature, pub))
    }

    @Test
    fun wrongPublicKeyFails() {
        val (private, _) = keyPair()
        val (_, otherPub) = keyPair()
        assertFalse(ScriptSignature.verify(script, sign(script, private), otherPub))
    }

    @Test
    fun tamperedSignatureFails() {
        val (private, pub) = keyPair()
        val sigBytes = Base64.getDecoder().decode(sign(script, private)).clone()
        sigBytes[0] = (sigBytes[0].toInt() xor 0xFF).toByte()
        assertFalse(ScriptSignature.verify(script, Base64.getEncoder().encodeToString(sigBytes), pub))
    }

    @Test
    fun malformedInputsReturnFalseNotThrow() {
        val (private, pub) = keyPair()
        val valid = sign(script, private)
        assertFalse(ScriptSignature.verify(script, "not-base64!!!", pub))
        assertFalse(ScriptSignature.verify(script, valid, "not-a-key"))
        assertFalse(ScriptSignature.verify("", valid, pub))
        assertFalse(ScriptSignature.verify(script, "", pub))
    }

    @Test
    fun verifyOrThrowRejectsWithClearMessage() {
        val (private, pub) = keyPair()
        ScriptSignature.verifyOrThrow(script, sign(script, private), pub)
        try {
            ScriptSignature.verifyOrThrow("$script changed", sign(script, private), pub)
            fail("验签失败必须抛异常")
        } catch (e: ScriptSignature.SignatureException) {
            assertTrue(e.message!!.contains("签名校验失败"))
        }
    }
}
