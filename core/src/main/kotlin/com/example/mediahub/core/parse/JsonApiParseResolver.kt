package com.example.mediahub.core.parse

import com.example.mediahub.core.config.Json
import com.example.mediahub.core.model.PlayerContent
import com.example.mediahub.core.net.HttpGet
import com.example.mediahub.core.net.get
import java.net.URLEncoder

/**
 * 真实 JSON API 解析器，对接 VIP 解析接口（aligned with TVBox parses 配置）。
 *
 * 接口模板两种写法：
 *   - 带占位符：https://parse.example.com/api?url={url}
 *   - 纯 base  ：https://parse.example.com/api   （自动补 ?url=）
 *
 * 返回格式兼容三类（覆盖主流解析站）：
 *   1. {"url":"https://...","headers":{"User-Agent":"...","Referer":"..."}}
 *   2. {"code":1,"url":"https://..."}          — code 为 0 / -1 视为失败
 *   3. https://...                              — 纯文本直链
 */
class JsonApiParseResolver(
    private val endpointTemplate: String,
    private val http: HttpGet,
    override val name: String = "JSON API 解析器",
    private val vipFlags: Set<String> = setOf("VIP"),
) : ParseResolver {

    override val mode: ParseMode = ParseMode.JSON_API

    override fun canHandle(content: PlayerContent, flag: String): Boolean =
        content.needParse || vipFlags.any { it in flag }

    override fun resolve(content: PlayerContent, flag: String): ParseResult {
        val target = buildUrl(content.url)
        val body = http.get(target).trim()
        if (body.isEmpty()) throw IllegalStateException("parse endpoint returned empty body: $target")

        if (body.startsWith("http://") || body.startsWith("https://")) {
            return ParseResult(url = body, mode = mode, via = name)
        }

        val obj = Json.asObject(Json.parse(body))
        if (obj.isEmpty()) throw IllegalStateException("parse endpoint returned invalid json: ${body.take(80)}")

        val code = obj["code"]
        if (code is Number && code.toInt() <= 0) {
            val msg = Json.str(obj["msg"]).ifEmpty { "code=${code.toInt()}" }
            throw IllegalStateException("parse failed: $msg")
        }

        val url = Json.str(obj["url"])
            .ifEmpty { Json.str(Json.asObject(obj["data"])["url"]) }
            .ifEmpty { Json.str(obj["playUrl"]) }
        if (url.isEmpty()) throw IllegalStateException("parse result has no url: ${body.take(80)}")

        val rawHeaders = obj["headers"] as? Map<*, *>
        val headers: Map<String, String> = rawHeaders
            ?.mapNotNull { entry ->
                val key = Json.str(entry.key)
                if (key.isEmpty()) null else key to Json.str(entry.value)
            }
            ?.toMap()
            ?: emptyMap()

        return ParseResult(url = url, headers = headers, mode = mode, via = name)
    }

    private fun buildUrl(sourceUrl: String): String {
        val encoded = URLEncoder.encode(sourceUrl, "UTF-8")
        return if ("{url}" in endpointTemplate) {
            endpointTemplate.replace("{url}", encoded)
        } else {
            val sep = if ("?" in endpointTemplate) "&" else "?"
            "$endpointTemplate${sep}url=$encoded"
        }
    }
}
