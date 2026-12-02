package com.example.mediahub

import com.example.mediahub.core.live.PlaylistParser
import com.example.mediahub.core.model.Channel
import java.net.IDN
import java.net.URI

/**
 * 加载自定义直播订阅源：拉取 → 判格式 → 归一成频道。
 *
 * 两件容易被忽略、但真机上一定会踩的事：
 * 1. 中文域名要 punycode。`www.饭太硬.cc` 直接丢给 HttpURLConnection 会
 *    `getaddrinfo failed`，必须先把 host 转成 `xn--` 形式。
 * 2. 很多「订阅地址」其实会 302 到一个 HTML 导航页（本项目的 `饭太硬.cc/tv`
 *    就是这样）。如果照单全收丢给 PlaylistParser，会把 `<div>` 当成 TXT 频道，
 *    解析出几十个 `http` 之类的假频道，界面看着「加载成功」但一个都播不了。
 *    所以拉取后先判 HTML，明确报「这是网页不是订阅源」。
 */
object LiveSourceLoader {

    sealed class Result {
        data class Ok(
            val channels: List<Channel>,
            val raw: String,
            val finalUrl: String,
        ) : Result()

        data class Fail(val message: String) : Result()
    }

    /**
     * 同步网络请求，调用方必须在 IO 线程。
     * [headers] 供需要 UA/Referer/token 的源使用，直接透传给 AndroidHttp。
     */
    fun load(urlInput: String, headers: Map<String, String> = emptyMap()): Result {
        val url = urlInput.trim()
        if (url.isBlank()) return Result.Fail("订阅地址为空")

        val ascii = try {
            toAsciiUrl(url)
        } catch (e: Exception) {
            return Result.Fail("地址格式不对：$url（${e.message}）")
        }

        val text = try {
            AndroidHttp.get(ascii, headers)
        } catch (e: Exception) {
            return Result.Fail("拉取失败：${e.message ?: e.javaClass.simpleName}")
        }

        if (text.isBlank()) return Result.Fail("订阅源返回空内容")

        val head = text.trimStart().take(200)
        if (looksLikeHtml(head)) {
            return Result.Fail(
                "这个地址返回的是网页，不是直播订阅源。" +
                    "需要的是打开后能看到 #EXTM3U 或「频道名,地址」列表的 m3u/txt 文件地址。"
            )
        }

        val channels = try {
            PlaylistParser.parse(text)
        } catch (e: Exception) {
            return Result.Fail("解析失败：${e.message ?: e.javaClass.simpleName}")
        }
        if (channels.isEmpty()) {
            return Result.Fail("没解析出任何频道，确认地址是 m3u/txt/json 订阅而不是网页或图片")
        }

        return Result.Ok(channels, text, ascii)
    }

    /** 中文域名转 punycode，保留路径 / 查询串原样。 */
    private fun toAsciiUrl(input: String): String {
        val u = URI(input)
        val host = u.host ?: return input // 非标准 URL，原样交给下层报错
        val asciiHost = IDN.toASCII(host, IDN.ALLOW_UNASSIGNED)
        if (asciiHost == host) return input
        return input.replace(host, asciiHost)
    }

    private fun looksLikeHtml(head: String): Boolean {
        val h = head.trimStart().lowercase()
        return h.startsWith("<!doctype html") || h.startsWith("<html") ||
            h.startsWith("<head") || h.startsWith("<script") || h.startsWith("<?xml")
    }
}
