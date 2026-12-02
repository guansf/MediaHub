package com.example.mediahub.core.dynamic

import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * 脚本的非对称签名验签，补上 [ScriptIntegrity] 摘要校验的短板。
 *
 * 两者防的不是同一种威胁：
 * - sha256 摘要：防传输损坏与不懂密钥的篡改，但摘要本身若和脚本一起被替换就失效；
 * - RSA 签名：私钥只在发布方手里，配置源/CDN 被攻破也无法伪造合法签名。
 *
 * 验签在脚本执行前做，失败直接拒绝，不降级执行 —— 与 jar 的 md5 校验同一态度。
 * 只用 JDK/Android 自带的 `java.security`，不引第三方库；minSdk 26 完全支持。
 */
object ScriptSignature {

    class SignatureException(message: String, cause: Throwable? = null) : Exception(message, cause)

    /**
     * 用 RSA 公钥验签脚本正文。
     * @param signatureBase64 Base64 编码的签名（签发方对脚本 UTF-8 字节签名所得）
     * @param publicKeyBase64 Base64 编码的 X.509 SubjectPublicKeyInfo（SPKI）公钥
     * @return true 表示签名有效；false 表示签名不符（篡改或公钥不对）
     */
    @JvmStatic
    fun verify(script: String, signatureBase64: String, publicKeyBase64: String): Boolean {
        if (script.isEmpty() || signatureBase64.isBlank() || publicKeyBase64.isBlank()) return false
        return try {
            val key = publicKey(publicKeyBase64)
            val sig = Signature.getInstance("SHA256withRSA")
            sig.initVerify(key)
            sig.update(script.toByteArray(Charsets.UTF_8))
            sig.verify(Base64.getDecoder().decode(signatureBase64.trim()))
        } catch (e: Exception) {
            // 签名/公钥格式问题一律当验签失败，不抛到调用方打断加载流程；
            // 具体原因由调用方按需记录，避免把密钥材料的细节写进用户可见日志。
            false
        }
    }

    /**
     * 验签并在失败时抛 [SignatureException]，供加载链路显式拒绝。
     */
    @JvmStatic
    fun verifyOrThrow(script: String, signatureBase64: String, publicKeyBase64: String) {
        if (!verify(script, signatureBase64, publicKeyBase64)) {
            throw SignatureException("脚本签名校验失败：签名不符或公钥无效，拒绝执行")
        }
    }

    /** 把 DER/SPKI 公钥字节编码成 Base64。供签发工具与配置生成侧使用。 */
    @JvmStatic
    fun encodePublicKey(encoded: ByteArray): String = Base64.getEncoder().encodeToString(encoded)

    private fun publicKey(base64: String): PublicKey {
        val bytes = Base64.getDecoder().decode(base64.trim())
        return KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(bytes))
    }
}
