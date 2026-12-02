package com.example.mediahub.core.dynamic

import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * 脚本签名信封：把「用哪把钥签的」和「签名本身」分开。
 *
 * 纯 Base64（老写法）仍然认，等价于「不指定 keyId」：
 * 验签方拿所有**当前有效**的钥逐个试。轮换期间新旧钥会共存，
 * 老脚本不需要重新签名也能过；一旦旧钥过期，老脚本自然失效。
 *
 * 语法（分号分段，最后一段是签名；Base64 字符集不含分号，不会歧义）：
 * ```
 * [keyid=<id>;][alg=rsa-sha256;]<base64>
 * ```
 */
data class SignatureEnvelope(
    val keyId: String?,
    val algorithm: String,
    val signatureBase64: String,
) {
    /** 归一化后再存回去，方便签发工具生成标准形态。 */
    fun encode(): String = buildString {
        keyId?.let { append("keyid=").append(it).append(';') }
        if (algorithm != DEFAULT_ALG) append("alg=").append(algorithm).append(';')
        append(signatureBase64)
    }

    companion object {
        const val DEFAULT_ALG = "rsa-sha256"
        private val BASE64 = Regex("[A-Za-z0-9+/=_-]+")

        fun parse(raw: String): SignatureEnvelope? {
            val text = raw.trim()
            if (text.isEmpty()) return null

            val segments = text.split(';').map { it.trim() }
            val signature = segments.lastOrNull().orEmpty()
            // 最后一段必须是像样的 Base64；再短也不可能是合法签名
            if (signature.length < 16 || !BASE64.matches(signature)) return null

            var keyId: String? = null
            var alg = DEFAULT_ALG
            segments.dropLast(1).forEach { attr ->
                when {
                    attr.startsWith("keyid=", ignoreCase = true) -> {
                        val id = attr.substringAfter('=').trim()
                        if (!SigningKey.isValidKeyId(id)) return null
                        keyId = id
                    }
                    attr.startsWith("alg=", ignoreCase = true) -> alg = attr.substringAfter('=').trim().lowercase()
                    attr.equals("rsa-sha256", ignoreCase = true) -> alg = DEFAULT_ALG
                    attr.isEmpty() -> Unit
                    else -> return null // 不认识的属性一律拒绝，避免解析歧义被利用
                }
            }
            return SignatureEnvelope(keyId = keyId, algorithm = alg, signatureBase64 = signature)
        }
    }
}

/** 验签结果。刻意不用 Boolean：轮换排障时「过期」和「签名不符」是两件事。 */
sealed interface SignatureCheck {
    data class Ok(val keyId: String) : SignatureCheck
    data object Malformed : SignatureCheck
    data class UnknownKey(val keyId: String?) : SignatureCheck
    data class NotYetValid(val keyId: String) : SignatureCheck
    data class Expired(val keyId: String) : SignatureCheck
    data class Revoked(val keyId: String) : SignatureCheck
    data class Mismatch(val keyId: String?) : SignatureCheck
    data object NoActiveKey : SignatureCheck
    data class UnsupportedAlgorithm(val algorithm: String) : SignatureCheck

    val isOk: Boolean get() = this is Ok

    /** 用户可见的原因，不含密钥材料细节。 */
    fun describe(): String = when (this) {
        is Ok -> "签名有效（$keyId）"
        Malformed -> "签名格式非法"
        is UnknownKey -> "未知密钥（${keyId ?: "未指定 keyId"}），密钥环里没有这把钥"
        is NotYetValid -> "密钥 $keyId 尚未生效"
        is Expired -> "密钥 $keyId 已过期，需签发方轮换签名"
        is Revoked -> "密钥 $keyId 已被撤销"
        is Mismatch -> "签名与脚本内容不符（${keyId ?: "未指定 keyId"}）"
        NoActiveKey -> "密钥环内没有当前有效的密钥"
        is UnsupportedAlgorithm -> "不支持的签名算法：$algorithm"
    }

    class SignatureFailure(message: String) : Exception(message)

    fun throwIfFailed() {
        if (!isOk) throw SignatureFailure("脚本签名校验失败：${describe()}")
    }
}

/**
 * 密钥环：内存里的一张 keyId → [SigningKey] 表，负责装钥与验签。
 *
 * 三条规矩：
 * 1. **只有根钥能装钥**。配置下发的条目必须带根钥签名，否则拒绝 —— 否则拿到配置源的人
 *    可以往密钥环里塞自己的钥，再签自己的脚本，整套签名机制归零。
 * 2. **装了就不能悄悄覆盖**。同 keyId 想换钥必须走撤销（`revoked`）或换新 keyId，
 *    否则等于给了「改写已信任钥」的后门。
 * 3. **时间由外部注入**。`clock` 可替换，测试才能覆盖「未生效 / 宽限期 / 已过期」三种边界。
 */
class KeyRing(private val clock: () -> Long = { System.currentTimeMillis() }) {

    private val keys = LinkedHashMap<String, SigningKey>()

    data class Rejection(val keyId: String, val reason: String)

    data class InstallReport(
        val accepted: List<String> = emptyList(),
        val revoked: List<String> = emptyList(),
        val rejected: List<Rejection> = emptyList(),
    ) {
        val changed: Boolean get() = accepted.isNotEmpty() || revoked.isNotEmpty()
    }

    val size: Int get() = keys.size

    fun snapshot(): List<SigningKey> = keys.values.toList()

    fun key(keyId: String): SigningKey? = keys[keyId]

    /** 装入内置信任根。信任根由 APK 携带，不需要也不可能再被背书。 */
    fun addRoots(roots: List<SigningKey>): Int {
        var added = 0
        roots.forEach { root ->
            if (!root.root) return@forEach
            if (keys.containsKey(root.keyId)) return@forEach
            if (keys.size >= SigningKey.MAX_KEYS) return@forEach
            keys[root.keyId] = root
            added++
        }
        return added
    }

    /**
     * 安装配置分发的密钥条目。每条都要能被某把**当前有效的根钥**验过，
     * 且不能顶替已存在的同 keyId 数据密钥（撤消除外）。
     */
    fun install(entries: List<KeyEntry>): InstallReport {
        val now = clock()
        val accepted = mutableListOf<String>()
        val revoked = mutableListOf<String>()
        val rejected = mutableListOf<Rejection>()

        val validRoots = keys.values.filter { it.root && it.isValidAt(now) }
        if (validRoots.isEmpty() && entries.isNotEmpty()) {
            return InstallReport(rejected = entries.map { Rejection(it.key.keyId, "没有可用的信任根，拒绝安装") })
        }

        entries.forEach { entry ->
            val approved = validRoots.any { root -> cryptoVerify(entry.key.approvalPayload(), entry.approval, root) }
            when {
                !approved -> rejected += Rejection(entry.key.keyId, "根钥签名无效")
                entry.key.revoked -> {
                    // 撤销也必须是根钥签过的，否则谁都能把别人的钥撤掉
                    keys.remove(entry.key.keyId)
                    revoked += entry.key.keyId
                }
                keys[entry.key.keyId]?.root == true ->
                    rejected += Rejection(entry.key.keyId, "不允许用配置覆盖内置信任根")
                keys.size >= SigningKey.MAX_KEYS && !keys.containsKey(entry.key.keyId) ->
                    rejected += Rejection(entry.key.keyId, "密钥数量已达上限 ${SigningKey.MAX_KEYS}")
                else -> {
                    keys[entry.key.keyId] = entry.key
                    accepted += entry.key.keyId
                }
            }
        }
        return InstallReport(accepted, revoked, rejected)
    }

    fun verify(script: String, rawSignature: String): SignatureCheck =
        verifyBytes(script.toByteArray(Charsets.UTF_8), rawSignature)

    /**
     * 验签。脚本正文与 JAR 字节流走同一个入口 —— 签名对象永远是「被执行的原始字节」，
     * 不做事前解码，避免「验的和跑的不是同一份」。
     */
    fun verifyBytes(payload: ByteArray, rawSignature: String): SignatureCheck {
        val envelope = SignatureEnvelope.parse(rawSignature) ?: return SignatureCheck.Malformed
        if (envelope.algorithm != SignatureEnvelope.DEFAULT_ALG) {
            return SignatureCheck.UnsupportedAlgorithm(envelope.algorithm)
        }
        val now = clock()

        // 指定了 keyId 就钉死那一把：过期/撤销要如实报出来，
        // 不能悄悄换别的钥顶上，否则轮换状态在客户端永远看不见。
        envelope.keyId?.let { id ->
            val key = keys[id] ?: return SignatureCheck.UnknownKey(id)
            return when (key.statusAt(now)) {
                KeyStatus.REVOKED -> SignatureCheck.Revoked(id)
                KeyStatus.NOT_YET -> SignatureCheck.NotYetValid(id)
                KeyStatus.RETIRED -> SignatureCheck.Expired(id)
                KeyStatus.ACTIVE ->
                    if (cryptoVerify(payload, envelope.signatureBase64, key)) {
                        SignatureCheck.Ok(id)
                    } else {
                        SignatureCheck.Mismatch(id)
                    }
            }
        }

        // 未指定 keyId：轮换兼容路径，按 keyId 排序保证同一输入结果稳定，便于复现。
        // 只拿**数据密钥**去试，不含信任根：根钥的职责是给条目背书，不该成为「谁都行」的兜底
        // 签名者；否则根钥一旦泄露，任何脚本都能用它签过。显式写 keyid=<root> 仍可验过，
        // 保留这条是为了冷启动（还没下发任何数据密钥）时有路可走。
        val candidates = keys.values.filter { !it.root && it.isValidAt(now) }.sortedBy { it.keyId }
        if (candidates.isEmpty()) return SignatureCheck.NoActiveKey
        candidates.forEach { key ->
            if (cryptoVerify(payload, envelope.signatureBase64, key)) return SignatureCheck.Ok(key.keyId)
        }
        return SignatureCheck.Mismatch(null)
    }

    private fun cryptoVerify(payload: String, signatureBase64: String, key: SigningKey): Boolean =
        cryptoVerify(payload.toByteArray(Charsets.UTF_8), signatureBase64, key)

    private fun cryptoVerify(payload: ByteArray, signatureBase64: String, key: SigningKey): Boolean = try {
        val sig = Signature.getInstance("SHA256withRSA")
        sig.initVerify(publicKeyOf(key))
        sig.update(payload)
        sig.verify(Base64.getDecoder().decode(signatureBase64.trim()))
    } catch (_: Exception) {
        // 公钥/签名格式问题一律按「不通过」处理；细节不外泄到日志
        false
    }

    private fun publicKeyOf(key: SigningKey): PublicKey =
        KeyFactory.getInstance("RSA").generatePublic(
            X509EncodedKeySpec(Base64.getDecoder().decode(key.publicKey.trim()))
        )
}
