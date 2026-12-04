package com.example.mediahub.core.vod

import java.net.IDN

/**
 * 「配置源叫什么名字」。
 *
 * 用户填的是一份 TVBox 配置地址（饭太硬、创享影视……），配置里却只写站点，
 * 顶层没有品牌名，于是界面只能把内部站点名（`🌞光影┃不卡`）当成源名报出来 ——
 * 用户看到的第一反应是「我明明填的是饭太硬，怎么变成别的东西了」，
 * 分不清是自己填错、还是程序抓错了配置。
 *
 * 这里按「用户手写 > 配置自报 > 地址推导」取一个名字，让界面只说配置源这一层，
 * 站点是内部实现细节（日志里保留，界面不展示）。
 *
 * 推导只做保守判断，推不出来就返回空串由调用方回退，绝不硬编一个看起来像品牌的名字。
 */
object SourceTitle {

    /** 最长保留字数：折叠态那一行还要留给「改」，名字过长会把入口挤没。 */
    private const val MAX_LEN = 14

    /**
     * 通用子域 / 托管域名标签。
     *
     * `raw.githubusercontent.com`、`cdn.jsdelivr.net` 这类地址的二级域名是托管平台，
     * 拿它当品牌名（"githubusercontent"）只会让人更困惑，所以整段跳过；
     * 跳完没有可用标签时回退完整 host，至少还是个能认出来的地址。
     */
    private val GENERIC_LABELS = setOf(
        "www", "www1", "www2", "m", "wap", "h5",
        "api", "cdn", "static", "res", "asset", "assets", "img", "image", "pic",
        "dl", "download", "file", "files", "data", "cfg", "config",
        "gh", "ghproxy", "gh-proxy", "raw", "github", "githubusercontent",
        "gitee", "jsdelivr", "fastly", "netlify", "vercel", "pages", "workers",
        "oss", "s3", "cos", "r2", "bkt", "pan", "cloud", "drive",
    )

    /**
     * 最终展示名。三路来源按可信度排：用户写的最准，配置自报的次之，地址推导兜底。
     */
    fun resolve(url: String, override: String = "", configTitle: String = ""): String {
        override.trim().takeIf { it.isNotEmpty() }?.let { return clamp(it) }
        configTitle.trim().takeIf { it.isNotEmpty() }?.let { return clamp(it) }
        return guess(url)
    }

    /**
     * 从地址推一个名字：`http://www.饭太硬.cc/tv` → 饭太硬。
     *
     * 纯 IP（局域网 mock 配置）直接返回 IP —— 比「自定义配置」更能说明「这是你自己那台机器」。
     */
    fun guess(rawUrl: String): String {
        val host = hostOf(rawUrl)
        if (host.isEmpty()) return ""
        if (isIp(host)) return clamp(host)

        val labels = host.split('.').filter { it.isNotEmpty() }
        if (labels.isEmpty()) return ""
        // punycode 域名（getHost 在某些实现里会返回 xn-- 形式）先反解成中文
        val readable = labels.map { label ->
            if (label.startsWith("xn--", ignoreCase = true)) {
                runCatching { IDN.toUnicode(label) }.getOrDefault(label)
            } else {
                label
            }
        }
        // 中文标签优先：饭太硬 / 影视仓 这类品牌名几乎都是中文域名
        readable.firstOrNull { label -> label.any { it.isCjk() } }?.let { return clamp(it) }

        // 单标签（localhost）或纯二级域名：去掉 www 后直接用
        val withoutTld = readable.dropLast(1)
        if (withoutTld.isEmpty()) return clamp(readable.last())
        val brand = withoutTld
            .filterNot { it.lowercase() in GENERIC_LABELS }
            .maxByOrNull { it.length }
        if (brand != null) return clamp(brand)
        // 全是托管平台标签：退到二级域名（jsdelivr / githubusercontent），
        // 比拼出 cdn.jsdelivr.net 这种一长串 host 更容易一眼认出来源
        return clamp(withoutTld.lastOrNull() ?: readable.joinToString("."))
    }

    /** 取 authority 里的 host，不走 URL 类：非法/含中文的地址不该抛异常。 */
    private fun hostOf(rawUrl: String): String {
        var rest = rawUrl.trim()
        if (rest.isEmpty()) return ""
        val scheme = rest.indexOf("://")
        if (scheme >= 0) rest = rest.substring(scheme + 3)
        rest = rest.substringBefore('/').substringBefore('?').substringBefore('#')
        rest = rest.substringAfter('@')
        if (rest.isEmpty()) return ""
        // IPv6 字面量 [::1]:8080
        if (rest.startsWith("[")) return rest.substringBefore(']').removePrefix("[").lowercase()
        val host = rest.substringBefore(':')
        return host.trim().lowercase()
    }

    private fun isIp(host: String): Boolean {
        if (host.contains(':')) return true
        val parts = host.split('.')
        return parts.size == 4 && parts.all { p -> p.isNotEmpty() && p.all { it.isDigit() } }
    }

    private fun Char.isCjk(): Boolean = code in 0x3400..0x9FFF

    private fun clamp(name: String): String {
        val trimmed = name.trim()
        return if (trimmed.length <= MAX_LEN) trimmed else trimmed.take(MAX_LEN - 1) + "…"
    }
}
