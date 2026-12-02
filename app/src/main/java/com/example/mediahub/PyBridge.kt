package com.example.mediahub

import android.util.Log
import com.example.mediahub.core.dynamic.SpiderNetBridge

/**
 * Python 脚本访问宿主的唯一出口。
 *
 * 为什么不让 Python 自己发请求：
 * - 域名白名单 / HTTPS 强制只在 [SpiderNetBridge] 实现一份，脚本绕过去等于策略失效；
 * - 动态脚本的流量必须可审计，宿主日志是唯一的证据链；
 * - Chaquopy 的 Python 侧没有 Android 的 NetworkOnMainThread 保护，全靠宿主收敛更安全。
 *
 * 方法都是 `@JvmStatic` + 基本类型入参，Python 侧用 `jclass("com.example.mediahub.PyBridge")`
 * 直接调用，避免对象在图省间来回转换。
 */
object PyBridge {

    private const val TAG = "MediaHub"

    /** GET，返回响应正文（原样字符串，由 Python 决定要不要按 JSON 解析）。 */
    @JvmStatic
    fun req(url: String, headersJson: String): String {
        val headers = parseHeaders(headersJson)
        return SpiderNetBridge.req(url, headers)
    }

    /** POST 表单，返回响应正文。 */
    @JvmStatic
    fun post(url: String, headersJson: String, body: String, contentType: String): String {
        val headers = parseHeaders(headersJson)
        return SpiderNetBridge.post(url, headers, body, contentType)
    }

    /** 写 Logcat。统一加 [CHECK] 前缀，和宿主、JS 爬虫的日志串得起来。 */
    @JvmStatic
    fun log(msg: String) {
        Log.i(TAG, "[CHECK] $msg")
    }

    /**
     * 解析 Python 传过来的 headers JSON。
     *
     * 解析失败按空头处理而不是抛异常：恶意/写错的脚本不该因为一个多余的头部
     * 把整次请求废掉，但必须留日志——否则「为什么没带 Referer」会变成悬案。
     */
    private fun parseHeaders(json: String): Map<String, String> {
        if (json.isBlank() || json == "{}" || json == "null") return emptyMap()
        return try {
            val obj = com.example.mediahub.core.config.Json.asObject(
                com.example.mediahub.core.config.Json.parse(json)
            )
            obj.mapNotNull { (k, v) ->
                val value = com.example.mediahub.core.config.Json.str(v)
                if (value.isEmpty()) null else k to value
            }.toMap()
        } catch (e: Exception) {
            Log.w(TAG, "[CHECK] py headers parse failed: ${e.message}, 按空头处理")
            emptyMap()
        }
    }
}
