package com.example.mediahub.core.net

import java.net.IDN

/**
 * 让中文域名能真的发出去，但**不改用户填的那份原文**。
 *
 * 用户填的是 `http://www.饭太硬.net/tv`，这种域名不能直接丢给 `HttpURLConnection`：
 * Android 的 DNS 解析只认 ASCII，`www.饭太硬.net` 会以 `Unable to resolve host` 失败
 * （直播链路第 36 轮已经踩过一次，那时是就地转 punycode）。
 *
 * 但「能发出去」和「该显示什么」是两件事：
 * - 保存与展示保留用户原文（中文域名一眼能认出来，也方便他自己改）；
 * - 只在真正建连接前把 host 转成 punycode。
 *
 * 所以这个函数放在 HTTP 层统一调用，而不是在保存地址时改写。
 */
object UrlIdn {

    /**
     * host 含非 ASCII 时返回 punycode 形式的新地址，其余情况原样返回。
     *
     * 只动 authority 里的 host：scheme、userinfo、端口、路径、查询串都保持原字节，
     * 免得出签名参数被二次编码。
     */
    fun toAscii(input: String): String {
        val url = input.trim()
        if (url.isEmpty()) return input
        // 纯 ASCII 地址不碰：连 URI 解析都省了，避免对合法地址做无意义的「修复」
        if (url.all { it.code < 0x80 }) return input

        val schemeEnd = url.indexOf("://")
        if (schemeEnd <= 0) return input // 没有 scheme 的地址交给下游报错，别在这里猜

        val authorityStart = schemeEnd + 3
        var authorityEnd = url.length
        for (i in authorityStart until url.length) {
            val c = url[i]
            if (c == '/' || c == '?' || c == '#') {
                authorityEnd = i
                break
            }
        }
        if (authorityStart >= authorityEnd) return input

        val authority = url.substring(authorityStart, authorityEnd)
        if (authority.all { it.code < 0x80 }) return input

        // user:pass@host:port —— 只转 host，userinfo 里的中文按原样保留
        val at = authority.lastIndexOf('@')
        val userinfo = authority.substring(0, at + 1)
        val hostPort = authority.substring(at + 1)
        if (hostPort.startsWith("[")) return input // IPv6 字面量不涉及 IDN

        val colon = hostPort.lastIndexOf(':')
        val hasPort = colon > 0 && colon < hostPort.length - 1 &&
            hostPort.substring(colon + 1).all { it.isDigit() }
        val host = if (hasPort) hostPort.substring(0, colon) else hostPort
        val port = if (hasPort) hostPort.substring(colon) else ""
        if (host.isEmpty() || host.all { it.code < 0x80 }) return input

        val asciiHost = runCatching { IDN.toASCII(host, IDN.ALLOW_UNASSIGNED) }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
            ?: return input
        if (asciiHost == host) return input

        return url.substring(0, authorityStart) + userinfo + asciiHost + port + url.substring(authorityEnd)
    }
}
