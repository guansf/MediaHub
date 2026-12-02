package com.example.mediahub.core.net

/**
 * HTTP GET 抽象：core 保持零第三方依赖，网络由平台层注入。
 * Android 用 HttpURLConnection 实现，桌面端 JVM 用 java.net.http 实现，单测用内存 fake。
 *
 * 返回值是响应体文本；失败必须抛异常（调用方据此降级），不要静默返回空串。
 */
fun interface HttpGet {
    fun get(url: String, headers: Map<String, String>): String
}

/** 无请求头的便捷重载（fun interface 的抽象方法不允许默认值）。 */
fun HttpGet.get(url: String): String = get(url, emptyMap())

/** 网络层统一异常，便于 UI 区分「源不可用」和「解析失败」。 */
class NetworkException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
