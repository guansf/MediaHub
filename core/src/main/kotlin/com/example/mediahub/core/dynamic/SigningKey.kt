package com.example.mediahub.core.dynamic

import com.example.mediahub.core.config.Json
import java.security.MessageDigest
import java.util.Base64

/**
 * 一把公钥及其生命周期。
 *
 * 密钥轮换的全部状态都压在这几个字段上，不引入额外的「状态机」类型：
 * - [notBefore] 未到 → 提前分发了也不能用（NOT_YET）
 * - [notAfter] 已过 → 退役完成（RETIRED），宽限期就是把这个时间设到未来
 * - [revoked]  → 紧急作废，无视窗口立即失效
 *
 * `notAfter = 0` 表示**不限期**。这里刻意保留字面值 0，而不是在解析时换成
 * `Long.MAX_VALUE`：字段值要原样参与 [approvalPayload]，签发方（openssl / 脚本）
 * 看到配置里写的是什么就签什么。一旦解析阶段偷偷改写，外部工具按字面值算出来的
 * 载荷就和客户端不一致，背书会全部验签失败 —— 而两端共用同一份规范化实现的
 * 单测永远发现不了这个偏差。
 *
 * [root] 为 true 的是**信任根**：它只用来给密钥条目背书，不直接签脚本。
 * 这样根钥泄露或轮换时只需换一条背书，不必召回所有已签脚本。
 */
data class SigningKey(
    val keyId: String,
    val publicKey: String,
    val notBefore: Long = 0L,
    val notAfter: Long = 0L,
    val revoked: Boolean = false,
    val root: Boolean = false,
) {
    /** 是否不限期：未声明或声明为 0 都按「永不过期」处理，与配置里省略该字段等价。 */
    val isUnbounded: Boolean get() = notAfter <= 0L

    fun statusAt(now: Long): KeyStatus = when {
        revoked -> KeyStatus.REVOKED
        now < notBefore -> KeyStatus.NOT_YET
        !isUnbounded && now >= notAfter -> KeyStatus.RETIRED
        else -> KeyStatus.ACTIVE
    }

    fun isValidAt(now: Long): Boolean = statusAt(now) == KeyStatus.ACTIVE

    /**
     * 密钥材料指纹：SPKI 的 sha256 前 16 位 hex。
     * 用于日志与配置核对 —— 可以公开比对「是不是同一把钥」，但不足以还原密钥。
     */
    fun fingerprint(): String = try {
        val der = Base64.getDecoder().decode(publicKey.trim())
        MessageDigest.getInstance("SHA-256").digest(der)
            .joinToString("") { "%02x".format(it) }
            .take(16)
    } catch (_: Exception) {
        ""
    }

    /**
     * 根钥对「这个条目」签名时的规范化载荷。
     *
     * 刻意不用 JSON：JSON 的键序、空白、转义都允许变化，同一份内容能被序列化成多个字节串，
     * 签名就会时好时坏。这里固定成 5 行 LF 分隔的定长字段序，签发与验签两端只有一种写法。
     */
    fun approvalPayload(): String = buildString {
        append(keyId.trim())
        append('\n')
        append(publicKey.trim())
        append('\n')
        append(notBefore)
        append('\n')
        append(notAfter)
        append('\n')
        append(if (revoked) "1" else "0")
    }

    companion object {
        /** keyId 允许的字符集：够表达 `2026a` / `demo-key-1` / `k.2026.12` 这类命名。 */
        private val KEY_ID_PATTERN = Regex("[A-Za-z0-9._-]{1,64}")

        fun isValidKeyId(keyId: String): Boolean = KEY_ID_PATTERN.matches(keyId.trim())

        /** 内部字段上限，挡住畸形配置把密钥环撑爆。 */
        const val MAX_KEYS = 16
    }
}

enum class KeyStatus { ACTIVE, NOT_YET, RETIRED, REVOKED }

/** 一条待安装的密钥条目：密钥本体 + 根钥对它的签名（[approval]）。 */
data class KeyEntry(val key: SigningKey, val approval: String)

/**
 * 密钥集合的解析。两种来源用两套入口，信任级别不同：
 * - [parseRoots]：随 APK 内置的信任根，**不要求背书**（它在 APK 里就是背书本身）
 * - [parseKeySet]：配置/网络上分发的密钥，**每条都必须带根钥签名**，否则拒绝安装
 */
object SigningKeySet {

    data class Parsed(
        val entries: List<KeyEntry>,
        val errors: List<String>,
    ) {
        val isEmpty: Boolean get() = entries.isEmpty()
    }

    private const val DEFAULT_NOT_AFTER = 0L

    /** 解析内置信任根。只接受 `root=true` 的条目，避免把数据密钥误当根。 */
    fun parseRoots(json: String): List<SigningKey> {
        val obj = Json.asObject(Json.parse(json))
        return Json.asArray(obj["keys"]).mapNotNull { item ->
            val raw = Json.asObject(item)
            val keyId = Json.str(raw["keyId"]).trim()
            val publicKey = Json.str(raw["publicKey"]).trim()
            if (!SigningKey.isValidKeyId(keyId) || publicKey.isEmpty()) return@mapNotNull null
            SigningKey(
                keyId = keyId,
                publicKey = publicKey,
                notBefore = longOf(raw["notBefore"]),
                // 保留字面值：0（或省略）即不限期，改写会让 approvalPayload 与签发端不一致
                notAfter = longOf(raw["notAfter"]),
                revoked = Json.bool(raw["revoked"]),
                root = true,
            )
        }.take(SigningKey.MAX_KEYS)
    }

    /**
     * 解析配置下发的密钥集合。每条都要 `approval`，缺失或格式错误的条目会进 [Parsed.errors]
     * 而不是被静默丢弃 —— 分发配置被截断时，要能看出「少了一条」而不是默默少一条。
     */
    fun parseKeySet(json: String): Parsed = parseKeySet(Json.parse(json))

    /**
     * 解析配置下发的密钥集合。每条都要 `approval`，缺失或格式错误的条目会进 [Parsed.errors]
     * 而不是被静默丢弃 —— 分发配置被截断时，要能看出「少了一条」而不是默默少一条。
     *
     * 直接吃已解析的 JSON 值，是为了让配置层把 `keySet` 内嵌成对象下发，
     * 不必要求签发方把 JSON 再套一层字符串。
     */
    fun parseKeySet(value: Any?): Parsed {
        val obj = Json.asObject(value)
        val entries = mutableListOf<KeyEntry>()
        val errors = mutableListOf<String>()

        Json.asArray(obj["keys"]).forEachIndexed { index, item ->
            val raw = Json.asObject(item)
            val keyId = Json.str(raw["keyId"]).trim()
            val publicKey = Json.str(raw["publicKey"]).trim()
            val approval = Json.str(raw["approval"]).trim()

            when {
                !SigningKey.isValidKeyId(keyId) -> errors += "#$index keyId 非法：'$keyId'"
                publicKey.isEmpty() -> errors += "#$index($keyId) publicKey 为空"
                approval.isEmpty() -> errors += "#$index($keyId) 缺少根钥签名"
                else -> {
                    val notBefore = longOf(raw["notBefore"])
                    // 同样保留字面值；0 = 不限期，不参与「倒挂」判定
                    val notAfter = longOf(raw["notAfter"])
                    if (notAfter > 0L && notAfter <= notBefore) {
                        errors += "#$index($keyId) 有效期倒挂：notAfter=$notAfter <= notBefore=$notBefore"
                    } else {
                        entries += KeyEntry(
                            key = SigningKey(
                                keyId = keyId,
                                publicKey = publicKey,
                                notBefore = notBefore,
                                notAfter = notAfter,
                                revoked = Json.bool(raw["revoked"]),
                            ),
                            approval = approval,
                        )
                    }
                }
            }
        }

        if (entries.size > SigningKey.MAX_KEYS) {
            errors += "密钥条目超过上限 ${SigningKey.MAX_KEYS}，仅保留前 ${SigningKey.MAX_KEYS} 条"
        }
        return Parsed(entries.take(SigningKey.MAX_KEYS), errors)
    }

    private fun longOf(value: Any?): Long = when (value) {
        is Number -> value.toLong()
        is String -> value.toLongOrNull() ?: 0L
        else -> 0L
    }
}
