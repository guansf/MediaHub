package com.example.mediahub

import com.example.mediahub.core.dynamic.ContentRange
import com.example.mediahub.core.dynamic.TransferFailures
import com.example.mediahub.core.net.HttpGet
import com.example.mediahub.core.net.HttpPost
import com.example.mediahub.core.net.NetworkException
import com.example.mediahub.core.net.UrlIdn
import com.example.mediahub.shim.ShimHttpBridge
import java.net.HttpURLConnection
import java.net.URL

/** 一次分段响应里我们关心的元信息。续传判定全靠它。 */
data class TransferMeta(
    val code: Int,
    val etag: String = "",
    val lastModified: String = "",
    val contentRange: ContentRange? = null,
    val contentLength: Long = -1L,
) {
    /** 服务端声明的总长：206 从 Content-Range 取，200 从 Content-Length 取。 */
    val totalBytes: Long get() = contentRange?.total?.takeIf { it > 0 } ?: contentLength

    val isPartial: Boolean get() = code == 206
}

/**
 * 非 2xx 响应。
 *
 * 单独成类而不是塞进 [NetworkException]：重试策略要按状态码分流
 * （404 立刻放弃、503 退避重试、429 限流后重试），只有异常带上状态码才能区分。
 */
class HttpStatusException(val code: Int, url: String) : java.io.IOException("HTTP $code for $url") {
    val failure get() = TransferFailures.classify(code, this)
}

/**
 * HttpGet / HttpPost 的 Android 实现：纯 JDK HttpURLConnection，不引第三方网络库。
 * 必须在 IO 线程调用（调用方用 Dispatchers.IO 包裹）。
 *
 * POST 是给 catvod 垫片用的：采集站的搜索大量走表单提交，只有 GET 会让
 * 「JAR 爬虫能出片单但搜不出东西」，而这种缺陷在本地 mock 上根本暴露不出来。
 */
object AndroidHttp : HttpGet, HttpPost {

    private const val CONNECT_TIMEOUT = 12_000
    private const val READ_TIMEOUT = 15_000
    private const val UA = "Mozilla/5.0 (Linux; Android 9; MediaHub/0.1)"

    override fun get(url: String, headers: Map<String, String>): String =
        open("GET", url, headers, null, null)

    override fun post(
        url: String,
        headers: Map<String, String>,
        body: String,
        contentType: String,
    ): String = open("POST", url, headers, body, contentType)

    /**
     * 第三方垫片（gson/jsoup/okhttp3 的 HTTP 部分）共用的请求通道。
     *
     * 不能复用 [get]：它只返回正文，丢掉了状态码和响应头，而 okhttp3 的
     * `Response.code()` / jsoup 的 `HttpStatusException.statusCode` 都依赖它们。
     * 用 IOException 而不是 NetworkException 抛出，是为了对齐 okhttp 的契约
     * （`Call.execute()` 声明抛 IOException）。
     */
    fun exchange(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?,
        contentType: String?,
        timeoutMs: Int,
    ): ShimHttpBridge.ShimResult {
        val conn = try {
            URL(UrlIdn.toAscii(url)).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            throw java.io.IOException("bad url: $url", e)
        }
        conn.connectTimeout = CONNECT_TIMEOUT
        conn.readTimeout = timeoutMs.coerceIn(1, 120_000)
        conn.requestMethod = method.uppercase()
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Accept", "application/json, text/html, */*")
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        try {
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", contentType?.ifBlank { null }
                    ?: "application/x-www-form-urlencoded")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val responseHeaders = LinkedHashMap<String, String>()
            for (i in 0..64) {
                val key = conn.getHeaderFieldKey(i) ?: continue
                val value = conn.getHeaderField(i) ?: continue
                responseHeaders[key] = value
            }
            val charset = responseHeaders["Content-Type"]
                ?.substringAfter("charset=", "")
                ?.substringBefore(";")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: "UTF-8"
            val text = conn.inputStream.bufferedReader(CharsetLookup.forName(charset)).use { it.readText() }
            return ShimHttpBridge.ShimResult(code, text, responseHeaders)
        } catch (e: java.io.IOException) {
            throw e
        } catch (e: Exception) {
            throw java.io.IOException("$method failed: $url (${e.message})", e)
        } finally {
            conn.disconnect()
        }
    }

    /**
     * 二进制下载（jar / zip 下发）。
     *
     * 不能复用 [get]：它按文本读，会把 dex 字节按字符集解码再拼回来，jar 直接损坏
     * —— 而且失效方式很隐蔽（不是报错，是「md5 对不上 / dex 加载失败」）。
     * 所以这里单独开一条按字节读的通道。
     */
    fun download(url: String, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 30_000): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        streamRange(url, offset = 0, ifRange = "", timeoutMs = timeoutMs, headers = headers) { _, input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
            }
        }
        val bytes = out.toByteArray()
        if (bytes.isEmpty()) throw NetworkException("下载内容为空: $url")
        return bytes
    }

    /**
     * 分段流式下载，是断点续传的落地点。
     *
     * 三个设计要点，每一个都对应一类实际会踩的坑：
     * 1. **边读边写**，不是读完再返回。中途断流时已经收到的字节必须留在磁盘上，
     *    否则「断点续传」永远没有断点可用 —— 一次 3MB 的下载在第 2.9MB 处失败，
     *    下次还得从 0 开始。
     * 2. **响应头先交给调用方判断**。服务端可能返回 200 全量（不支持 Range 或文件换了），
     *    这时把 body 追加到半成品后面会得到翻倍的废文件，必须由调用方决定是否丢弃。
     * 3. Range 与 If-Range 同时带。If-Range 让服务端在内容变化时**主动**回 200，
     *    这是唯一可靠的方式：客户端无法自己判断远端那份文件是否还是原来那份。
     */
    fun streamRange(
        url: String,
        offset: Long,
        ifRange: String,
        timeoutMs: Int = 30_000,
        headers: Map<String, String> = emptyMap(),
        consume: (TransferMeta, java.io.InputStream) -> Unit,
    ): TransferMeta {
        val conn = try {
            URL(UrlIdn.toAscii(url)).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            throw NetworkException("bad url: $url", e)
        }
        conn.connectTimeout = CONNECT_TIMEOUT
        conn.readTimeout = timeoutMs
        conn.requestMethod = "GET"
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Accept", "*/*")
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        if (offset > 0L) {
            conn.setRequestProperty("Range", "bytes=$offset-")
            if (ifRange.isNotBlank()) conn.setRequestProperty("If-Range", ifRange)
        }

        try {
            val code = conn.responseCode
            if (code !in 200..299) throw HttpStatusException(code, url)
            val meta = TransferMeta(
                code = code,
                etag = conn.getHeaderField("ETag").orEmpty(),
                lastModified = conn.getHeaderField("Last-Modified").orEmpty(),
                contentRange = ContentRange.parse(conn.getHeaderField("Content-Range")),
                contentLength = conn.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L,
            )
            conn.inputStream.use { input -> consume(meta, input) }
            return meta
        } catch (e: HttpStatusException) {
            throw e
        } catch (e: Exception) {
            throw NetworkException("download failed: $url (${e.message})", e)
        } finally {
            conn.disconnect()
        }
    }

    private fun open(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?,
        contentType: String?,
    ): String {
        val conn = try {
            URL(UrlIdn.toAscii(url)).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            throw NetworkException("bad url: $url", e)
        }
        conn.connectTimeout = CONNECT_TIMEOUT
        conn.readTimeout = READ_TIMEOUT
        conn.requestMethod = method
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Accept", "application/json, text/plain, */*")
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }

        return try {
            if (body != null) {
                // 必须先声明再 write：HttpURLConnection 一旦 connect 就不能再加头
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", contentType ?: "application/x-www-form-urlencoded")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            if (code !in 200..299) throw NetworkException("HTTP $code for $url")
            val charset = runCatching { conn.contentType?.substringAfter("charset=", "")?.substringBefore(";")?.trim() }
                .getOrNull()?.takeIf { it.isNotEmpty() } ?: "UTF-8"
            conn.inputStream.bufferedReader(CharsetLookup.forName(charset)).use { it.readText() }
        } catch (e: NetworkException) {
            throw e
        } catch (e: Exception) {
            throw NetworkException("$method failed: $url (${e.message})", e)
        } finally {
            conn.disconnect()
        }
    }
}

private object CharsetLookup {
    fun forName(name: String): java.nio.charset.Charset = try {
        java.nio.charset.Charset.forName(name)
    } catch (e: Exception) {
        java.nio.charset.StandardCharsets.UTF_8
    }
}
