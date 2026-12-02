package com.example.mediahub.core

import com.example.mediahub.core.dynamic.KeyEntry
import com.example.mediahub.core.dynamic.KeyRing
import com.example.mediahub.core.dynamic.SignatureCheck
import com.example.mediahub.core.dynamic.SignatureEnvelope
import com.example.mediahub.core.dynamic.SigningKey
import com.example.mediahub.core.dynamic.SigningKeySet
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SigningKeyRotationTest {

    /** 一把测试用 RSA 钥：既能签脚本，也能给密钥条目背书。 */
    private class Signer(seed: Int = 0) {
        val pair: KeyPair = KeyPairGenerator.getInstance("RSA").apply {
            initialize(2048)
        }.generateKeyPair()

        val publicBase64: String = Base64.getEncoder().encodeToString(pair.public.encoded)

        fun key(
            keyId: String,
            notBefore: Long = 0L,
            notAfter: Long = 0L,
            revoked: Boolean = false,
            root: Boolean = false,
        ) = SigningKey(
            keyId = keyId,
            publicKey = publicBase64,
            notBefore = notBefore,
            notAfter = notAfter,
            revoked = revoked,
            root = root,
        )

        fun sign(payload: String): String = Base64.getEncoder().encodeToString(
            Signature.getInstance("SHA256withRSA").apply {
                initSign(pair.private)
                update(payload.toByteArray(Charsets.UTF_8))
            }.sign()
        )

        /** 用本钥给某个密钥条目背书。 */
        fun approve(key: SigningKey): KeyEntry = KeyEntry(key, sign(key.approvalPayload()))
    }

    private val script = "api.register({ home: function(){ return '[]' } })"

    // ---------- 信封解析 ----------

    @Test
    fun `plain base64 envelope keeps keyId null for backward compatibility`() {
        val sig = "a".repeat(64)
        val env = SignatureEnvelope.parse(sig)
        assertNotNull(env)
        assertNull(env.keyId)
        assertEquals(SignatureEnvelope.DEFAULT_ALG, env.algorithm)
        assertEquals(sig, env.signatureBase64)
    }

    @Test
    fun `envelope with keyid parses and round trips`() {
        val sig = "QUJDREVGR0hJSktMTU5PUFFSU1RVVldYWVo="
        val raw = "keyid=2026a;alg=rsa-sha256;$sig"
        val env = SignatureEnvelope.parse(raw)
        assertNotNull(env)
        assertEquals("2026a", env.keyId)
        assertEquals(sig, env.signatureBase64)
        assertEquals("keyid=2026a;$sig", env.encode())
    }

    @Test
    fun `envelope rejects illegal keyid and unknown attributes`() {
        val sig = "QUJDREVGR0hJSktMTU5PUFFSU1RVVldYWVo="
        assertNull(SignatureEnvelope.parse("keyid=bad id;$sig"), "keyId 含空格应拒绝")
        assertNull(SignatureEnvelope.parse("mode=fast;$sig"), "不认识的属性应拒绝")
        assertNull(SignatureEnvelope.parse(""), "空签名应拒绝")
        assertNull(SignatureEnvelope.parse("keyid=2026a;"), "只有属性没有签名应拒绝")
    }

    // ---------- 装钥 ----------

    @Test
    fun `root approved key is installed and accepted`() {
        val root = Signer()
        val data = Signer()
        val ring = KeyRing { 1_000L }
        ring.addRoots(listOf(root.key("root-2026", root = true)))

        val report = ring.install(listOf(root.approve(data.key("2026a"))))
        assertEquals(listOf("2026a"), report.accepted)
        assertTrue(report.rejected.isEmpty())
        assertEquals(2, ring.size)
    }

    @Test
    fun `entry without valid root approval is refused`() {
        val root = Signer()
        val attacker = Signer()
        val ring = KeyRing { 1_000L }
        ring.addRoots(listOf(root.key("root-2026", root = true)))

        val forged = KeyEntry(attacker.key("evil"), attacker.sign(attacker.key("evil").approvalPayload()))
        val report = ring.install(listOf(forged))
        assertTrue(report.accepted.isEmpty())
        assertEquals("根钥签名无效", report.rejected.single().reason)
        assertEquals(1, ring.size, "被拒的条目不能进环")
    }

    @Test
    fun `install refuses to overwrite bundled root`() {
        val root = Signer()
        val attacker = Signer()
        val ring = KeyRing { 1_000L }
        ring.addRoots(listOf(root.key("root-2026", root = true)))

        // 攻击者试图用同名 keyId 顶替根钥，且用自己的钥背书
        val fakeRoot = attacker.key("root-2026", root = false)
        val report = ring.install(listOf(KeyEntry(fakeRoot, attacker.sign(fakeRoot.approvalPayload()))))
        assertTrue(report.accepted.isEmpty())
        assertEquals("根钥签名无效", report.rejected.single().reason)
        assertEquals(root.publicBase64, ring.key("root-2026")?.publicKey)
    }

    @Test
    fun `revocation must be root signed and removes the key`() {
        val root = Signer()
        val data = Signer()
        var now = 1_000L
        val ring = KeyRing { now }
        ring.addRoots(listOf(root.key("root-2026", root = true)))
        ring.install(listOf(root.approve(data.key("2026a"))))
        assertEquals(2, ring.size)

        // 撤销条目本身也要根钥签名
        val revokedEntry = root.approve(data.key("2026a", revoked = true))
        val report = ring.install(listOf(revokedEntry))
        assertEquals(listOf("2026a"), report.revoked)
        assertNull(ring.key("2026a"), "撤销后必须从环里消失")
    }

    @Test
    fun `no root means nothing can be installed`() {
        val data = Signer()
        val ring = KeyRing { 1_000L }
        val report = ring.install(listOf(KeyEntry(data.key("2026a"), data.sign(data.key("2026a").approvalPayload()))))
        assertTrue(report.accepted.isEmpty())
        assertTrue(report.rejected.single().reason.contains("信任根"))
    }

    // ---------- 验签 ----------

    @Test
    fun `verify succeeds with explicit keyid`() {
        val root = Signer()
        val data = Signer()
        val ring = KeyRing { 1_000L }
        ring.addRoots(listOf(root.key("root-2026", root = true)))
        ring.install(listOf(root.approve(data.key("2026a"))))

        val check = ring.verify(script, "keyid=2026a;${data.sign(script)}")
        assertIs<SignatureCheck.Ok>(check)
        assertEquals("2026a", check.keyId)
    }

    @Test
    fun `unknown keyid is reported instead of falling back to other keys`() {
        val root = Signer()
        val data = Signer()
        val ring = KeyRing { 1_000L }
        ring.addRoots(listOf(root.key("root-2026", root = true)))
        ring.install(listOf(root.approve(data.key("2026a"))))

        val check = ring.verify(script, "keyid=2027a;${data.sign(script)}")
        assertIs<SignatureCheck.UnknownKey>(check)
        assertEquals("2027a", check.keyId)
    }

    @Test
    fun `tampered script fails with mismatch`() {
        val root = Signer()
        val data = Signer()
        val ring = KeyRing { 1_000L }
        ring.addRoots(listOf(root.key("root-2026", root = true)))
        ring.install(listOf(root.approve(data.key("2026a"))))

        val check = ring.verify("$script // injected", "keyid=2026a;${data.sign(script)}")
        assertIs<SignatureCheck.Mismatch>(check)
    }

    @Test
    fun `rotation window keeps old key usable until notAfter`() {
        val root = Signer()
        val oldKey = Signer()
        val newKey = Signer()
        var now = 10_000L
        val ring = KeyRing { now }
        ring.addRoots(listOf(root.key("root-2026", root = true)))

        ring.install(
            listOf(
                root.approve(oldKey.key("2025-old", notAfter = 50_000L)),
                root.approve(newKey.key("2026-new", notBefore = 20_000L)),
            )
        )
        val oldSig = "keyid=2025-old;${oldKey.sign(script)}"
        val newSig = "keyid=2026-new;${newKey.sign(script)}"

        // 宽限期内：旧钥仍可用
        assertIs<SignatureCheck.Ok>(ring.verify(script, oldSig))
        // 新钥尚未生效：提前分发不等于提前可用
        assertIs<SignatureCheck.NotYetValid>(ring.verify(script, newSig))

        now = 25_000L
        assertIs<SignatureCheck.Ok>(ring.verify(script, newSig), "到了 notBefore 就该生效")

        now = 50_000L
        assertIs<SignatureCheck.Expired>(ring.verify(script, oldSig), "过了 notAfter 必须拒绝，不能偷偷换钥")
    }

    @Test
    fun `legacy signature without keyid is tried against all active keys`() {
        val root = Signer()
        val oldKey = Signer()
        val newKey = Signer()
        var now = 10_000L
        val ring = KeyRing { now }
        ring.addRoots(listOf(root.key("root-2026", root = true)))
        ring.install(
            listOf(
                root.approve(oldKey.key("2025-old", notAfter = 50_000L)),
                root.approve(newKey.key("2026-new", notBefore = 20_000L)),
            )
        )

        // 老签名没带 keyId，宽限期内仍应过
        assertIs<SignatureCheck.Ok>(ring.verify(script, oldKey.sign(script)))
        // 新钥还没生效，用它的签名不该过
        assertIs<SignatureCheck.Mismatch>(ring.verify(script, newKey.sign(script)))

        // 旧钥过期后，未带 keyId 的老签名彻底失效
        now = 60_000L
        assertIs<SignatureCheck.Mismatch>(ring.verify(script, oldKey.sign(script)))
    }

    @Test
    fun `ring without active keys reports NoActiveKey`() {
        val root = Signer()
        val data = Signer()
        var now = 1_000L
        val ring = KeyRing { now }
        ring.addRoots(listOf(root.key("root-2026", root = true)))
        ring.install(listOf(root.approve(data.key("2026a", notAfter = 5_000L))))
        now = 9_000L
        assertIs<SignatureCheck.NoActiveKey>(ring.verify(script, data.sign(script)))
    }

    @Test
    fun `malformed signature is reported as such`() {
        val ring = KeyRing { 1_000L }
        assertIs<SignatureCheck.Malformed>(ring.verify(script, "not-a-signature"))
        assertIs<SignatureCheck.Malformed>(ring.verify(script, ""))
    }

    @Test
    fun `throwIfFailed carries a readable reason`() {
        val root = Signer()
        val data = Signer()
        var now = 1_000L
        val ring = KeyRing { now }
        ring.addRoots(listOf(root.key("root-2026", root = true)))
        ring.install(listOf(root.approve(data.key("2026a", notAfter = 2_000L))))
        now = 3_000L

        val error = runCatching { ring.verify(script, "keyid=2026a;${data.sign(script)}").throwIfFailed() }
            .exceptionOrNull()
        assertNotNull(error)
        assertTrue(error.message!!.contains("已过期"), "过期要说明白，不能只说失败：${error.message}")
    }

    // ---------- 配置解析 ----------

    @Test
    fun `parseRoots ignores entries that are not valid roots`() {
        val json = """
            {"keys":[
              {"keyId":"root-2026","publicKey":"AAA","notAfter":0},
              {"keyId":"bad id","publicKey":"BBB"},
              {"keyId":"nokey"}
            ]}
        """.trimIndent()
        val roots = SigningKeySet.parseRoots(json)
        assertEquals(1, roots.size)
        assertEquals("root-2026", roots[0].keyId)
        assertTrue(roots[0].root)
        assertEquals(0L, roots[0].notAfter, "notAfter=0 要原样保留，不能改写成哨兵值")
        assertTrue(roots[0].isUnbounded)
        assertTrue(roots[0].isValidAt(System.currentTimeMillis()), "notAfter=0 语义是不限期")
    }

    /**
     * 回归：签发端按**配置里的字面值**拼载荷（外部工具只能这么干），验签端必须接受。
     *
     * 曾经的实现把 `notAfter=0` 在解析时改写成 `Long.MAX_VALUE`，于是载荷第 4 行变成
     * `9223372036854775807`，而签发方签的是 `0`，背书全部验不过。单测没抓到，因为
     * 签发与验签两端共用同一份 `approvalPayload()` —— 自洽掩盖了偏差。
     */
    @Test
    fun `approval signed from literal field values is accepted`() {
        val root = Signer()
        val data = Signer()
        val key = data.key("demo-2026a", notAfter = 0L)
        // 故意不走 approvalPayload()，手工模拟 openssl / 签发脚本的字面值拼装
        val literal = "${key.keyId}\n${data.publicBase64}\n0\n0\n0"
        val entry = KeyEntry(key, root.sign(literal))

        val ring = KeyRing()
        ring.addRoots(listOf(root.key("demo-root", root = true)))
        val report = ring.install(listOf(entry))

        assertEquals(listOf("demo-2026a"), report.accepted, "字面值背书必须装得进去：rejected=${report.rejected}")
        assertTrue(report.rejected.isEmpty())
        assertIs<SignatureCheck.Ok>(ring.verify(script, "keyid=demo-2026a;${data.sign(script)}"))
    }

    @Test
    fun `notBefore without notAfter is not treated as inverted window`() {
        val json = """{"keys":[{"keyId":"2026a","publicKey":"AAA","approval":"sig","notBefore":100}]}"""
        val parsed = SigningKeySet.parseKeySet(json)
        assertEquals(1, parsed.entries.size, "notAfter 省略应视为不限期，不该报倒挂：${parsed.errors}")
        assertEquals(0L, parsed.entries[0].key.notAfter)
        assertTrue(parsed.errors.isEmpty())
    }

    @Test
    fun `parseKeySet collects errors instead of silently dropping entries`() {
        val json = """
            {"keys":[
              {"keyId":"2026a","publicKey":"AAA","approval":"sig"},
              {"keyId":"2026b","publicKey":"BBB"},
              {"keyId":"2026c","publicKey":"CCC","approval":"sig","notBefore":100,"notAfter":50}
            ]}
        """.trimIndent()
        val parsed = SigningKeySet.parseKeySet(json)
        assertEquals(1, parsed.entries.size)
        assertEquals("2026a", parsed.entries[0].key.keyId)
        assertEquals(2, parsed.errors.size, "缺 approval 与有效期倒挂都要报出来")
        assertTrue(parsed.errors.any { it.contains("缺少根钥签名") })
        assertTrue(parsed.errors.any { it.contains("有效期倒挂") })
    }

    @Test
    fun `approval payload is stable and covers every mutable field`() {
        val key = SigningKey("2026a", "PUB", notBefore = 1L, notAfter = 2L)
        val payload = key.approvalPayload()
        assertEquals("2026a\nPUB\n1\n2\n0", payload)

        // 改任一字段，载荷必须变，否则备份签能覆盖新配置
        assertFalse(payload == key.copy(notAfter = 3L).approvalPayload())
        assertFalse(payload == key.copy(revoked = true).approvalPayload())
        assertFalse(payload == key.copy(keyId = "2026b").approvalPayload())
    }

    @Test
    fun `fingerprint is stable and hides key material`() {
        val signer = Signer()
        val a = signer.key("2026a").fingerprint()
        val b = signer.key("2026b").fingerprint()
        assertEquals(a, b, "同一把钥换个 keyId 指纹应一致")
        assertEquals(16, a.length)
        assertFalse(a.contains(signer.publicBase64.take(8)), "指纹不能等于密钥片段")
        assertEquals("", SigningKey("x", "not-base64!!").fingerprint())
    }
}
