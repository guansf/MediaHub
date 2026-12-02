package com.example.mediahub.core.dynamic

import java.security.MessageDigest

/**
 * 配置层声明的 jar 下发来源（TVBox 配置里的 `spider` 字段）。
 *
 * 这个字段是整个 csp_ 链路的第一环：站点只写 `api: "csp_AppYs"`，爬虫代码不在配置里，
 * 而在一个远端 jar / zip 里。没有它，`csp_Xxx` 这种 api 就是一个无法执行的名字。
 *
 * 只做纯解析和完整性校验，不碰网络 —— 下载交给平台层（Android 用 HttpURLConnection），
 * 这样这一层能在 JVM 单测里被完整覆盖。
 */
data class JarDelivery(
    val url: String,
    /** 期望的 md5（配置里 `;md5;<32 位>` 的后半段）。空表示配置没给，跳过校验。 */
    val md5: String = "",
) {
    /** 扩展名是 .zip 说明可能是「多 jar 打包」，但仍以下载后实际内容为准。 */
    val looksLikeBundle: Boolean get() = url.substringBefore('?').substringBefore('#').endsWith(".zip", ignoreCase = true)

    /** 落盘用的文件名，取 URL 末段；带 query 的 URL 不能直接当文件名。 */
    val fileName: String
        get() = url.substringBefore('?').substringBefore('#').substringAfterLast('/')
            .ifBlank { "spider.jar" }

    /** 配置里声明了 md5 才校验；不一致直接抛，绝不「警告后继续」。 */
    fun verify(bytes: ByteArray): String {
        val actual = JarIntegrity.md5Hex(bytes)
        if (md5.isNotBlank() && !md5.equals(actual, ignoreCase = true)) {
            throw JarIntegrityException(
                "jar 校验失败：${fileName} 期望 md5=${md5.lowercase()} 实际=${actual.lowercase()} " +
                    "（${bytes.size} 字节）。下发内容被改过或 CDN 返回了错误页。",
            )
        }
        return actual
    }
}

/** jar 完整性异常单独成类：它和「网络失败」「类名推导失败」是完全不同的处置方式。 */
class JarIntegrityException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** 类名推导失败也单独成类：上层要据此决定提示「换 jar」还是「换 api 名」。 */
class CspResolveException(message: String, cause: Throwable? = null) : Exception(message, cause)

object JarIntegrity {
    fun md5Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }
}

/**
 * `spider` 字段解析。
 *
 * TVBox 生态里实际能见到的写法：
 * - `https://host/spider.jar`                      纯地址
 * - `https://host/spider.jar;md5;0a1b2c...`        带完整性校验（最常见，很多配置都开）
 * - `https://a.jar;md5;xxx|https://b.jar;md5;yyy`  多个 jar 用 | 分隔
 * - 一行一个地址（部分手写配置这样写，顺手兼容）
 *
 * 解析必须宽容：这个字段是别人写的，格式错一点整条 csp 链路就废了。
 * 但**不能**把无法识别的段落当成地址去下载 —— 那只会得到一堆 404 与看不懂的报错。
 */
object JarDeliveryParser {

    fun parse(field: String): List<JarDelivery> {
        if (field.isBlank()) return emptyList()
        val out = LinkedHashMap<String, JarDelivery>()
        field.split('|', '\n', '\r')
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { segment ->
                val tokens = segment.split(';').map { it.trim() }
                val url = tokens.firstOrNull().orEmpty()
                if (!looksLikeUrl(url)) return@forEach
                val md5 = pickMd5(tokens)
                // 同一个地址出现两次（国内常见：主备线路同一份 jar）只留第一条，保留先出现的 md5
                out.putIfAbsent(url, JarDelivery(url = url, md5 = md5))
            }
        return out.values.toList()
    }

    /**
     * md5 的两种写法都认：
     * - `url;md5;<hash>`（TVBox 官方写法）
     * - `url;<hash>`     （省掉 md5 关键字的变体）
     */
    private fun pickMd5(tokens: List<String>): String {
        if (tokens.size >= 3 && tokens[1].equals("md5", ignoreCase = true)) {
            return normalizeHash(tokens[2])
        }
        if (tokens.size >= 2) return normalizeHash(tokens[1])
        return ""
    }

    private fun normalizeHash(raw: String): String {
        val v = raw.trim().lowercase()
        // 只接受 32 位十六进制：否则宁可当成「没给校验值」，也不要拿错值去拒绝合法 jar
        return if (v.length == 32 && v.all { it.isDigit() || it in 'a'..'f' }) v else ""
    }

    private fun looksLikeUrl(url: String): Boolean =
        url.startsWith("http://", true) ||
            url.startsWith("https://", true) ||
            url.startsWith("file://", true) ||
            url.startsWith("assets://", true)
}
