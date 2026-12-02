package com.example.mediahub.core.dynamic

import com.example.mediahub.core.config.Json
import com.example.mediahub.core.net.HttpGet
import com.example.mediahub.core.net.HttpPost
import com.example.mediahub.core.net.NetworkException
import com.example.mediahub.core.net.NetworkPolicy

/**
 * 动态爬虫的网络回调桥。
 *
 * JAR / JS 爬虫本身不允许直接开 socket（既是沙箱要求，也避免每份脚本自带一套网络库）。
 * 它们统一通过这里回到宿主注入的 [HttpGet] / [HttpPost]：
 *
 * - JAR 侧（catvod 契约）：`SpiderReq.get(...)` / `OkHttp.string(...)` 最终落到 Map 重载
 * - JS 侧：`req(url, {headers:{...}})`（由 JsSpiderHost 包一层转到这里）
 *
 * 这是宿主与脚本之间唯一的出入口，请求全部可记日志、可审计。
 */
object SpiderNetBridge {

    @Volatile
    private var http: HttpGet? = null

    @Volatile
    private var poster: HttpPost? = null

    /**
     * 注入 GET 通道；切回普通源时传 null，避免脚本逃逸后仍能发请求。
     * POST 通道用 [installPost] 或 [installAll] 一并管理。
     */
    @JvmStatic
    fun install(impl: HttpGet?) {
        http = impl
    }

    @JvmStatic
    fun installPost(impl: HttpPost?) {
        poster = impl
    }

    /** 一次装好两条通道：平台层通常是一个对象同时实现两个接口。 */
    @JvmStatic
    fun installAll(impl: Any?) {
        http = impl as? HttpGet
        poster = impl as? HttpPost
    }

    /** Java 侧（catvod 垫片）直接用 Map 传头，省掉一次 JSON 编解码。 */
    @JvmStatic
    fun req(url: String, headers: Map<String, String>): String {
        val impl = http ?: throw NetworkException("动态爬虫网络未注入，无法请求 $url")
        if (url.isBlank()) throw NetworkException("动态爬虫传入了空 url")
        NetworkPolicy.enforce(url)
        return impl.get(url, headers)
    }

    /** JAR / JS 侧传扁平 JSON 头：{"User-Agent":"x","Referer":"y"}。 */
    @JvmStatic
    fun req(url: String, headersJson: String): String = req(url, decodeHeaders(headersJson))

    @JvmStatic
    fun post(url: String, headers: Map<String, String>, body: String): String =
        post(url, headers, body, "application/x-www-form-urlencoded")

    @JvmStatic
    fun post(url: String, headers: Map<String, String>, body: String, contentType: String): String {
        val impl = poster ?: throw NetworkException("动态爬虫 POST 通道未注入，无法提交 $url")
        if (url.isBlank()) throw NetworkException("动态爬虫传入了空 url")
        NetworkPolicy.enforce(url)
        return impl.post(url, headers, body, contentType)
    }

    /** 请求头用扁平 JSON 对象表达：{"User-Agent":"x","Referer":"y"}。 */
    fun decodeHeaders(headersJson: String): Map<String, String> {
        if (headersJson.isBlank()) return emptyMap()
        val obj = Json.asObject(runCatching { Json.parse(headersJson) }.getOrNull())
        return obj.entries
            .mapNotNull { (k, v) ->
                val value = when (v) {
                    is String -> v
                    is Number -> v.toString()
                    else -> ""
                }
                if (k.isBlank() || value.isEmpty()) null else k to value
            }
            .toMap()
    }
}
