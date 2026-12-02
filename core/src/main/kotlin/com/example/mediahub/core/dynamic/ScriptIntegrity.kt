package com.example.mediahub.core.dynamic

import java.security.MessageDigest

/**
 * JS 脚本的完整性校验，与 jar 下发的 md5 机制对齐。
 *
 * 背景：jar 的 `spider` 字段能写 `;md5;<hex>`，但 JS 脚本目前只从 assets 加载，
 * 将来支持远程下发时如果只校验「下载成功」，中间人改一个字符就能让脚本往任意地址
 * 回传数据。这里提供一个纯字符串摘要校验层，宿主在 evaluateString 之前调用即可。
 *
 * 声明格式（写在站点 ext 或独立的 `script_sha256` 字段）：
 * - `sha256:<64位hex>` —— 推荐，带算法前缀便于将来换算法
 * - `<64位hex>`         —— 兼容写法，默认按 sha256 处理
 * - 空 / `none`         —— 未声明，跳过校验（本地 assets 脚本属于这种情况）
 */
object ScriptIntegrity {

    /** 摘要不符时抛这个异常，与 [JarIntegrityException] 分开处置。 */
    class ScriptIntegrityException(message: String) : Exception(message)

    /** 计算脚本正文的 sha256 十六进制串。 */
    @JvmStatic
    fun sha256(script: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(script.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /**
     * 校验脚本正文是否符合声明。
     * @param declaration 配置里声明的摘要，空表示不校验。
     * @return 实际算出的 sha256（便于日志打印）。
     */
    @JvmStatic
    fun verify(script: String, declaration: String): String {
        val expected = normalize(declaration)
        val actual = sha256(script)
        if (expected.isEmpty()) return actual
        if (expected.length != 64 || expected.any { it !in '0'..'9' && it !in 'a'..'f' }) {
            throw ScriptIntegrityException(
                "脚本摘要声明格式非法：$declaration（应为 sha256:<64位hex>）",
            )
        }
        if (!expected.equals(actual, ignoreCase = true)) {
            throw ScriptIntegrityException(
                "脚本校验失败：期望 sha256=$expected 实际=$actual（${script.length} 字符）。" +
                    "脚本内容被改过，或 CDN 返回了错误页。",
            )
        }
        return actual
    }

    /** 只判断不做抛错，供 UI 展示「已校验/未声明」状态。 */
    @JvmStatic
    fun matches(script: String, declaration: String): Boolean =
        normalize(declaration).let { it.isEmpty() || it.equals(sha256(script), ignoreCase = true) }

    private fun normalize(declaration: String): String {
        val trimmed = declaration.trim()
        if (trimmed.isEmpty() || trimmed.equals("none", ignoreCase = true)) return ""
        // 兼容 sha-256 / SHA256 等常见写法：先统一小写再去前缀
        return trimmed.lowercase().removePrefix("sha256:").removePrefix("sha-256:")
    }
}
