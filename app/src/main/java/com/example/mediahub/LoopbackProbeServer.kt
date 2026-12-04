package com.example.mediahub

import android.content.Context
import android.util.Log
import com.example.mediahub.core.parse.ProxyLocal
import java.io.BufferedOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * 请求头验证用的回环 HTTP 服务（仅演练用，随 MainActivity 生命周期启停）。
 *
 * 为什么需要它：真实站点普遍校验 Referer / UA，而「把请求头打进日志」证明不了它们真的
 * 进了 HTTP 请求。如果把校验方放在电脑上，又会受防火墙入站拦截、adb reverse 被 daemon
 * 重启丢失等环境因素影响，验证结果不可重复。把校验端放进 App 自身最干净：
 *
 * - 播放器请求 `http://127.0.0.1:<port>/guarded/clip.mp4`
 * - 不带 `Referer: ...mediahub...` 返回 403（模拟防盗链）
 * - 带上就返回内置 raw 视频（支持 Range，避免 ExoPlayer 因 200 全量响应判定不可 seek）
 *
 * 于是「headers 是否真正挂到数据源上」变成一个离线可复现的二值结果。
 */
class LoopbackProbeServer(private val context: Context) {

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    var port: Int = 0
        private set

    private val running = AtomicBoolean(false)

    /** 断流演练的一次性开关（剩余次数 + 每次只发多少字节）。 */
    private val cutRemaining = java.util.concurrent.atomic.AtomicInteger(0)

    @Volatile
    private var cutEachBytes: Int = 1000

    /** 带防盗链校验的播放地址。 */
    val guardedUrl: String get() = "http://127.0.0.1:$port/guarded/clip.mp4"

    /** 不校验的对照组地址（用于区分「网络不通」和「头没带上」）。 */
    val openUrl: String get() = "http://127.0.0.1:$port/open/clip.mp4"

    /**
     * POST 回显端点：收到什么 body 就回什么。
     *
     * 用来验证 catvod 垫片里的 `SpiderReq.post` / `AndroidHttp.post` 真的把表单送出去了 ——
     * 采集站的搜索是表单 POST，只有 GET 的话「片单能出、搜索恒空」，而本地 mock 测不出来。
     * 回显而不是固定应答，是为了能同时核对 Content-Type 与 body 内容。
     */
    val postEchoUrl: String get() = "http://127.0.0.1:$port/catvod/post"

    /**
     * jar 下发端点：`spider` 字段里的远程地址。
     *
     * 为什么要在 App 内自己发：csp 链路的验证点是「下载 → md5 校验 → 拆包 → 类名推导」，
     * 而把 jar 放到电脑上起 HTTP 服务会被防火墙入站拦截、adb reverse 也会被 daemon 重启弄丢，
     * 每次都变成环境问题排查。放在回环地址上，这条链路就是离线可复现的。
     */
    fun jarUrl(name: String): String = "http://127.0.0.1:$port/jar/$name"

    /**
     * Python 爬虫演练源：TVBox JSON API 协议。
     *
     * 走回环而不是公网采集站的理由和 jar 下发一样——离线可复现。
     * 额外的好处是：Python 侧的 `req()` 走 `PyBridge → SpiderNetBridge`，
     * 这里的请求日志能直接证明「Python 的网络请求确实经过宿主出口」。
     */
    val pyApiUrl: String get() = "http://127.0.0.1:$port/py/api"

    /** gson 垫片的数据源（远端 JSON）。 */
    val shimJsonUrl: String get() = "http://127.0.0.1:$port/shim/json"

    /** jsoup 垫片的数据源（远端 HTML）。 */
    val shimHtmlUrl: String get() = "http://127.0.0.1:$port/shim/html"

    /**
     * proxyLocal 演练的「源站」地址：一个带防盗链的 m3u8。
     *
     * 直接请求会 403（无 Referer），走反代时由反代带上 Referer 才能取到 —— 这就把
     * 「反代是否真的转发了请求头」变成一个二值结论。m3u8 里刻意用相对路径的
     * 分片与 key，用来证明反代把每行 URI 都改写了（否则播放器会去 127.0.0.1 上
     * 找不存在的 /seg/ 路径）。
     */
    val proxySourceUrl: String get() = "http://127.0.0.1:$port/proxy-src/master.m3u8"

    /**
     * proxyLocal 反代端点的基址。
     *
     * 爬虫或播放器把真实播放地址包装成 `/proxy?go=live&type=...&url=...` 后请求这里，
     * 本服务从 query 取出 UA/Referer 等头去请求真实源，再把 m3u8 内的 URI 逐个改写成
     * 继续走本端点的地址。于是「防盗链」与「相对路径」两个问题一次解决。
     */
    val proxyBaseUrl: String get() = "http://127.0.0.1:$port/proxy"

    /** 构造一条指向本端点的反代地址（core 逻辑 + 本服务端口）。 */
    fun proxyUrl(type: String, target: String, headers: Map<String, String>): String =
        ProxyLocal.proxyUrl(proxyBaseUrl, type, target, headers)

    /**
     * WebView 嗅探演练的「待解析网页」。
     *
     * 模拟真实解析站返回的 parse=1 页面：HTML 里用 <video>/<source> 引用一条
     * .mp4 播放地址。WebView 加载它时会真的发出 /sniff/stream/clip.mp4 请求，
     * 于是 shouldInterceptRequest 能拦到一条符合视频格式判据的 URL —— 把
     * 「嗅探是否生效」变成一个二值结论，而不是靠 DOM 文本瞎猜。
     */
    val sniffPageUrl: String get() = "http://127.0.0.1:$port/sniff/page.html"

    /**
     * 让接下来 [times] 次 jar 请求在发到 [eachBytes] 字节处**强制断开**。
     *
     * 为什么不能用「另一个 URL」来模拟断流：半成品是按地址寻址的，换个地址就等于换了一份
     * 字节流，续传规划会正确地拒绝续（这是对的），于是演练永远触发不到续传。
     * 所以断流必须发生在**同一个 URL** 上，用一个一次性开关。
     */
    fun armCut(times: Int, eachBytes: Int) {
        cutEachBytes = eachBytes
        cutRemaining.set(times)
        Log.i(TAG, "[CHECK] probe cut armed: next $times request(s) 只发 $eachBytes 字节")
    }

    @Synchronized
    fun start() {
        if (running.get()) return
        // 先试 catvod 生态的约定端口 9978：spider jar 里 `ProxyOrigin` 会直接连这个端口
        // 问「反代地址是什么」，绑定不到就退回系统分配 —— 我们自己的地址始终走
        // LocalProxyBridge 注册的真实端口，不依赖这个数字。
        val ss = try {
            ServerSocket(PREFERRED_PORT, 8, InetAddress.getByName("127.0.0.1"))
        } catch (e: Exception) {
            try {
                ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
            } catch (e2: Exception) {
                Log.e(TAG, "[CHECK] probe server start failed: ${e2.message}")
                return
            }
        }
        serverSocket = ss
        port = ss.localPort
        // 告诉 catvod 垫片 / 播放器反代端点已经就绪（端口每次启动都不同）
        LocalProxyBridge.register(port)
        running.set(true)
        thread(isDaemon = true, name = "probe-accept") {
            while (running.get()) {
                try {
                    val client = ss.accept()
                    thread(isDaemon = true, name = "probe-conn") { handle(client) }
                } catch (e: Exception) {
                    if (running.get()) Log.w(TAG, "[CHECK] probe accept failed: ${e.message}")
                }
            }
        }
        Log.i(TAG, "[CHECK] probe server listening 127.0.0.1:$port guarded=${guardedUrl}")
    }

    @Synchronized
    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        LocalProxyBridge.clear()
        Log.i(TAG, "[CHECK] probe server stopped")
    }

    private fun handle(client: Socket) {
        try {
            client.soTimeout = 8000
            val reader = client.getInputStream().bufferedReader()
            val requestLine = reader.readLine() ?: return
            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
            }
            val path = requestLine.split(" ").getOrNull(1).orEmpty()
            val method = requestLine.split(" ").firstOrNull().orEmpty()
            val referer = headers["referer"].orEmpty()
            val ua = headers["user-agent"].orEmpty()
            val range = headers["range"]
            Log.i(TAG, "[CHECK] probe hit method=$method path=$path referer='$referer' ua='${ua.take(28)}' range=$range")

            val out = BufferedOutputStream(client.getOutputStream())

            // proxyLocal 演练源站：带防盗链的 m3u8，分片与 key 都是相对路径。
            // 直连无 Referer 返回 403，走反代带 Referer 才放行。
            if (path.startsWith("/proxy-src/")) {
                handleProxySource(path, referer, out)
                return
            }

            // WebView 嗅探演练源站：一个含 <video>/<source> 的 HTML 页面，外加它引用的 mp4。
            // 页面本身是 .html（会被 SniffRules 排除，不会误判成视频），只有 /sniff/stream/
            // 下的 .mp4 才是期望被拦到的目标。
            if (path.startsWith("/sniff/")) {
                handleSniff(path, range, out)
                return
            }

            // Python 爬虫演练源（TVBox JSON API 协议）。
            // 请求由 PyBridge → SpiderNetBridge 发出，所以这里一行日志就能证明
            // 「Python 的 HTTP 请求走的是宿主出口」，而不是 CPython 自己开的 socket。
            if (path.startsWith("/py/api")) {
                val payload = pyApiPayload(path)
                val bytes = payload.toByteArray(Charsets.UTF_8)
                Log.i(
                    TAG,
                    "[CHECK] probe py api path=${path.take(72)} bytes=${bytes.size} ua='${ua.take(24)}'",
                )
                out.write(
                    (
                        "HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\n" +
                            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                        ).toByteArray(),
                )
                out.write(bytes)
                out.flush()
                return
            }

            // catvod 的端口探测端点：`GET /proxy?do=ck`。
            // jar 启动时从 9978 起扫端口，逐个连上来问这一句；只有回 2xx 才认定
            // 「宿主反代就在这里」，否则继续往后扫，扫完都没命中就把端口置成 -1，
            // 播放地址变成 `http://127.0.0.1:-1/proxy?...`，播放器直接失败。
            // 这里回 200 + "ok" 把它钉在 9978 上。
            if (path.startsWith("/proxy") && isProxyCheck(path)) {
                val body = "ok".toByteArray()
                Log.i(TAG, "[CHECK] proxy check ok path=${path.take(60)}")
                out.write(
                    (
                        "HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=utf-8\r\n" +
                            "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                        ).toByteArray(),
                )
                out.write(body)
                out.flush()
                return
            }

            // proxyLocal 反代端点：从 query 取目标地址与请求头，带上去请求真实源。
            // m3u8 要把里面每一行 URI 再改写成反代地址，否则分片/key 会拼到 127.0.0.1
            // 上（本地服务根本没有这些路径），表现为「master 拿到了但播不出来」。
            if (path.startsWith("/proxy")) {
                handleProxy(path, headers, out)
                return
            }

            // POST 回显：catvod 垫片 SpiderReq.post 的落地验证点
            if (path.startsWith("/catvod")) {
                val len = headers["content-length"]?.toIntOrNull() ?: 0
                val buf = CharArray(len.coerceAtLeast(0))
                var read = 0
                while (read < len) {
                    val n = reader.read(buf, read, len - read)
                    if (n < 0) break
                    read += n
                }
                val body = String(buf, 0, read)
                Log.i(
                    TAG,
                    "[CHECK] probe post received body='$body' contentType='${headers["content-type"].orEmpty()}'",
                )
                val payload = "{\"ok\":true,\"method\":\"POST\",\"body\":\"${body.replace("\"", "'")}\"}"
                val bytes = payload.toByteArray()
                out.write(
                    (
                        "HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\n" +
                            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                        ).toByteArray(),
                )
                out.write(bytes)
                out.flush()
                return
            }

            // 第三方垫片的数据源：固定内容，不依赖外网。
            // gson 读 JSON、jsoup 读 HTML、okhttp3 负责把两者取回来 —— 三条路径
            // 都在这个端点上留下请求日志，才能证明它们真的走的是宿主垫片。
            if (path.startsWith("/shim/json") || path.startsWith("/shim/html")) {
                val isJson = path.startsWith("/shim/json")
                val payload = if (isJson) shimJson() else shimHtml()
                val bytes = payload.toByteArray(Charsets.UTF_8)
                Log.i(
                    TAG,
                    "[CHECK] probe shim served path=$path bytes=${bytes.size} " +
                        "ua='${ua.take(40)}' referer='$referer'",
                )
                out.write(
                    (
                        "HTTP/1.1 200 OK\r\nContent-Type: text/${if (isJson) "json" else "html"}; charset=utf-8\r\n" +
                            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                        ).toByteArray(),
                )
                out.write(bytes)
                out.flush()
                return
            }

            if (path.startsWith("/jar/")) {
                val name = path.removePrefix("/jar/").substringBefore('?')
                val bytes = jarBytes(name)
                if (bytes.isEmpty()) {
                    Log.e(TAG, "[CHECK] probe jar missing: $name")
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    out.flush()
                    return
                }
                val md5 = com.example.mediahub.core.dynamic.JarIntegrity.md5Hex(bytes)
                val etag = "\"$md5\""
                // If-Range 不匹配 = 服务端那份文件换过了，必须老实回 200 全量。
                // 真实 CDN 就是这样拒绝续传的，客户端要靠这个信号丢弃半成品
                val ifRange = headers["if-range"]
                val validatorOk = ifRange.isNullOrBlank() || ifRange == etag || ifRange == headers["if-modified-since"]
                val start = if (validatorOk) {
                    range?.removePrefix("bytes=")?.substringBefore("-")?.toLongOrNull() ?: -1L
                } else {
                    -1L
                }

                if (start > 0L) {
                    val from = start.toInt().coerceIn(0, bytes.size - 1)
                    val chunk = bytes.copyOfRange(from, bytes.size)
                    out.write(
                        (
                            "HTTP/1.1 206 Partial Content\r\nContent-Type: application/java-archive\r\n" +
                                "Accept-Ranges: bytes\r\nETag: $etag\r\n" +
                                "Content-Length: ${chunk.size}\r\n" +
                                "Content-Range: bytes $from-${bytes.size - 1}/${bytes.size}\r\n" +
                                "Connection: close\r\n\r\n"
                            ).toByteArray(),
                    )
                    out.write(chunk)
                    out.flush()
                    Log.i(TAG, "[CHECK] probe jar 206 name=$name $from-${bytes.size - 1}/${bytes.size} md5=$md5")
                    return
                }

                if (ifRange != null && !validatorOk) {
                    Log.i(TAG, "[CHECK] probe jar If-Range 不匹配 ifRange=$ifRange etag=$etag -> 回 200 全量")
                }
                out.write(
                    (
                        "HTTP/1.1 200 OK\r\nContent-Type: application/java-archive\r\n" +
                            "Accept-Ranges: bytes\r\nETag: $etag\r\n" +
                            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                        ).toByteArray(),
                )

                // 断流演练：头部照实声明总长，实际只写一部分就关连接。
                // 这样客户端读到的是「不完整流」，已经收到的字节留在落盘层，才有断点可续
                val cut = if (cutRemaining.getAndUpdate { if (it > 0) it - 1 else 0 } > 0) cutEachBytes else 0
                if (cut in 1 until bytes.size) {
                    out.write(bytes, 0, cut)
                    out.flush()
                    Log.w(TAG, "[CHECK] probe jar CUT name=$name 只发 $cut/${bytes.size}B 后断开（模拟中断）")
                    return
                }
                out.write(bytes)
                out.flush()
                Log.i(TAG, "[CHECK] probe jar served name=$name bytes=${bytes.size} md5=$md5")
                return
            }

            if (path.startsWith("/guarded") && !referer.contains("mediahub", ignoreCase = true)) {
                Log.w(TAG, "[CHECK] probe 403 rejected: referer='$referer' (防盗链生效)")
                out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                out.flush()
                return
            }

            val bytes = clipBytes()
            if (bytes.isEmpty()) {
                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                out.flush()
                return
            }

            val start = range?.removePrefix("bytes=")?.substringBefore("-")?.toLongOrNull()
            if (start != null && start > 0) {
                val from = start.toInt().coerceIn(0, bytes.size - 1)
                val chunk = bytes.copyOfRange(from, bytes.size)
                val head = "HTTP/1.1 206 Partial Content\r\n" +
                    "Content-Type: video/mp4\r\nAccept-Ranges: bytes\r\n" +
                    "Content-Length: ${chunk.size}\r\n" +
                    "Content-Range: bytes $from-${bytes.size - 1}/${bytes.size}\r\n" +
                    "Connection: close\r\n\r\n"
                out.write(head.toByteArray())
                out.write(chunk)
                Log.i(TAG, "[CHECK] probe 206 $from-${bytes.size - 1}/${bytes.size}")
            } else {
                val head = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: video/mp4\r\nAccept-Ranges: bytes\r\n" +
                    "Content-Length: ${bytes.size}\r\n" +
                    "Connection: close\r\n\r\n"
                out.write(head.toByteArray())
                out.write(bytes)
                Log.i(TAG, "[CHECK] probe 200 bytes=${bytes.size}")
            }
            out.flush()
        } catch (e: Exception) {
            Log.w(TAG, "[CHECK] probe connection error: ${e.message}")
        } finally {
            runCatching { client.close() }
        }
    }

    /**
     * WebView 嗅探演练源站。
     *
     * /sniff/page.html：一段最小 HTML，含三种可嗅探线索 —— <video src>、<source src>
     * 和一段 JS 里赋值的 player.src（供 onPageFinished 注入脚本兜底时抓取）。
     * 三者都指向同一个 /sniff/stream/clip.mp4，保证两种通道拿到同一条可播地址。
     *
     * /sniff/stream/clip.mp4：直接复用 clipBytes() 返回内置测试视频，支持 Range，
     * 不校验 Referer（嗅探阶段 WebView 请求头未必齐全，校验会让演练假失败）。
     */
    private fun handleSniff(path: String, range: String?, out: BufferedOutputStream) {
        if (path.startsWith("/sniff/page")) {
            val stream = "http://127.0.0.1:$port/sniff/stream/clip.mp4"
            val html = buildString {
                append("<!doctype html><html><head><meta charset=\"utf-8\"><title>sniff drill</title></head><body>")
                append("<h3>MediaHub WebView sniff drill</h3>")
                append("<video id=\"player\" controls preload=\"auto\" src=\"$stream\"></video>")
                append("<source src=\"$stream\" type=\"video/mp4\">")
                append("<script>var player={src:'$stream'};window.playerSrc='$stream';</script>")
                append("</body></html>")
            }
            val bytes = html.toByteArray(Charsets.UTF_8)
            Log.i(TAG, "[CHECK] sniff page served bytes=${bytes.size} stream=$stream")
            out.write(
                (
                    "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                        "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                    ).toByteArray(),
            )
            out.write(bytes)
            out.flush()
            return
        }
        if (path.startsWith("/sniff/stream/")) {
            val bytes = clipBytes()
            if (bytes.isEmpty()) {
                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                out.flush()
                return
            }
            val start = range?.removePrefix("bytes=")?.substringBefore("-")?.toLongOrNull()
            if (start != null && start > 0) {
                val from = start.toInt().coerceIn(0, bytes.size - 1)
                val chunk = bytes.copyOfRange(from, bytes.size)
                out.write(
                    (
                        "HTTP/1.1 206 Partial Content\r\nContent-Type: video/mp4\r\nAccept-Ranges: bytes\r\n" +
                            "Content-Length: ${chunk.size}\r\nContent-Range: bytes $from-${bytes.size - 1}/${bytes.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        ).toByteArray(),
                )
                out.write(chunk)
            } else {
                out.write(
                    (
                        "HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\nAccept-Ranges: bytes\r\n" +
                            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                        ).toByteArray(),
                )
                out.write(bytes)
            }
            out.flush()
            Log.i(TAG, "[CHECK] sniff stream served path=$path bytes=${bytes.size} range=$range")
            return
        }
        out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
        out.flush()
    }

    /**
     * 演练源站：只有一个 master.m3u8，内容引用相对分片与 key，并校验 Referer。
     *
     * 分片路径指向 /guarded/... 而不是真实存在的文件 —— 本轮验证的是「URI 有没有被
     * 改写成反代地址」和「请求头有没有透传」，不是真的解出画面。播放器请求改写后的
     * 分片时，反代会带着 Referer 命中 /guarded 分支拿到视频字节，链路仍然成立。
     */
    private fun handleProxySource(path: String, referer: String, out: BufferedOutputStream) {
        if (!referer.contains("mediahub", ignoreCase = true)) {
            Log.w(TAG, "[CHECK] proxy-src 403 无 Referer（防盗链生效）path=$path")
            writeHead(out, 403, "text/plain", 0)
            return
        }
        if (path.contains("/master.m3u8")) {
            // 刻意用相对路径的分片，验证反代把每行 URI 都改写了。
            // 不放 #EXT-X-KEY：key URI 改写已由单测覆盖（且上一轮演练已在真机验证
            // key 走 type=key 反代），这里让分片是明文，播放器才能真正播起来 ——
            // 否则 key 端点返回视频字节会被当 AES key，报 Unsupported key size。
            val m3u8 = buildString {
                append("#EXTM3U\n#EXT-X-VERSION:3\n")
                append("#EXT-X-TARGETDURATION:5\n#EXT-X-MEDIA-SEQUENCE:0\n")
                append("#EXTINF:5.000,\n")
                append("seg/0.ts\n")
                append("#EXTINF:5.000,\n")
                append("seg/1.ts\n")
                append("#EXT-X-ENDLIST\n")
            }
            val bytes = m3u8.toByteArray(Charsets.UTF_8)
            Log.i(TAG, "[CHECK] proxy-src served master.m3u8 bytes=${bytes.size} referer='$referer'")
            writeHead(out, 200, "application/vnd.apple.mpegurl; charset=utf-8", bytes.size)
            out.write(bytes)
            out.flush()
            return
        }
        // 分片/key：都回视频字节，够播放器消费即可（本轮不解密，仅验证链路）
        val bytes = clipBytes()
        writeHead(out, 200, "video/mp2t", bytes.size)
        out.write(bytes)
        out.flush()
    }

    /**
     * proxyLocal 反代实现。
     *
     * 三步：解析 query → 带请求头取真实源 → 按类型回传（m3u8 改写 URI / 其它透传字节）。
     * 全部异常都回 502 并带原因，不让播放器拿到空响应后报「解码失败」这种误导性错误。
     */
    private fun handleProxy(path: String, incoming: Map<String, String>, out: BufferedOutputStream) {
        val query = path.substringAfter('?', "")
        val req = ProxyLocal.parseQuery(query)
        if (req == null) {
            Log.w(TAG, "[CHECK] proxy 400 bad query: ${path.take(120)}")
            writeHead(out, 400, "text/plain", 0)
            return
        }
        val target = try {
            ProxyLocal.validateTarget(req.url)
        } catch (e: Exception) {
            Log.w(TAG, "[CHECK] proxy 400 invalid target: ${e.message}")
            writeHead(out, 400, "text/plain", 0)
            return
        }
        // Range 由播放器直接带在请求头上；core 的 headerQuery 也能把它编进 query，
        // 两处都收，避免播放器只认标准 header 时丢掉拖动进度能力
        val range = incoming["range"]?.takeIf { it.isNotBlank() } ?: req.headers["Range"]
        Log.i(
            TAG,
            "[CHECK] proxy hit type=${req.type} target=${target.take(110)} " +
                "headers=${req.headers.keys} range=$range",
        )

        val conn = try {
            URL(target).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            Log.w(TAG, "[CHECK] proxy 502 bad url: ${e.message}")
            writeHead(out, 502, "text/plain", 0)
            return
        }
        try {
            conn.connectTimeout = 12_000
            conn.readTimeout = 20_000
            conn.requestMethod = "GET"
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", req.headers["User-Agent"] ?: UA_PROXY)
            for ((k, v) in req.headers) {
                if (!k.equals("User-Agent", ignoreCase = true)) conn.setRequestProperty(k, v)
            }
            if (!range.isNullOrBlank()) conn.setRequestProperty("Range", range)

            val code = conn.responseCode
            if (code !in 200..299) {
                Log.w(TAG, "[CHECK] proxy upstream $code target=${target.take(90)}")
                writeHead(out, if (code in 400..599) code else 502, "text/plain", 0)
                return
            }

            if (req.type != "m3u8") {
                // media / key / ts：按字节透传。绝不能先按文本读一遍再重取 —— 二进制分片
                // 经字符集解码会损坏（和 jar 下载那个坑同源），且动态源两次请求内容可能不同。
                // 这里 conn 已打开，直接把它的输入流交给字节透传，只发一次请求。
                streamProxyBytes(conn, out)
                return
            }

            val finalUrl = conn.url?.toString() ?: target
            val charset = runCatching { conn.contentType?.substringAfter("charset=", "")?.substringBefore(';')?.trim() }
                .getOrNull()?.takeIf { it.isNotEmpty() } ?: "UTF-8"
            val cs = runCatching { java.nio.charset.Charset.forName(charset) }
                .getOrDefault(Charsets.UTF_8)
            val body = conn.inputStream.bufferedReader(cs).use { it.readText() }
            // base 用重定向后的最终地址，否则相对分片会拼到旧 host 上
            val rewritten = ProxyLocal.rewriteM3u8(body, finalUrl, proxyBaseUrl, req.headers)
            val bytes = rewritten.toByteArray(Charsets.UTF_8)
            Log.i(TAG, "[CHECK] proxy m3u8 rewritten bytes=${bytes.size} finalUrl=${finalUrl.take(90)} lines=${rewritten.lines().size}")
            writeHead(out, 200, "application/vnd.apple.mpegurl; charset=utf-8", bytes.size)
            out.write(bytes)
            out.flush()
        } catch (e: Exception) {
            Log.w(TAG, "[CHECK] proxy failed: ${e.message}")
            runCatching { writeHead(out, 502, "text/plain", 0) }
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    /** 二进制透传：复用已打开的连接按字节直读直写，回传 Content-Range / Accept-Ranges。 */
    private fun streamProxyBytes(conn: HttpURLConnection, out: BufferedOutputStream) {
        val code = conn.responseCode
        if (code !in 200..299) {
            writeHead(out, if (code in 400..599) code else 502, "text/plain", 0)
            return
        }
        val mime = conn.contentType?.ifBlank { null } ?: "application/octet-stream"
        val contentRange = conn.getHeaderField("Content-Range")
        val chunks = java.io.ByteArrayOutputStream()
        conn.inputStream.use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                chunks.write(buf, 0, n)
            }
        }
        val bytes = chunks.toByteArray()
        val head = StringBuilder("HTTP/1.1 $code ${if (code == 206) "Partial Content" else "OK"}\r\n")
            .append("Content-Type: $mime\r\n")
            .append("Accept-Ranges: bytes\r\n")
            .append("Content-Length: ${bytes.size}\r\n")
            .append("Connection: close\r\n")
        if (!contentRange.isNullOrBlank()) head.append("Content-Range: $contentRange\r\n")
        head.append("\r\n")
        out.write(head.toString().toByteArray())
        out.write(bytes)
        out.flush()
        Log.i(TAG, "[CHECK] proxy bytes code=$code size=${bytes.size} mime=$mime range=$contentRange")
    }

    /**
     * Python 演练源的响应体：TVBox JSON API 协议的一个子集。
     *
     * 支持三个查询参数，刚好覆盖 Python 爬虫要验的三条路径：
     * - `ac=detail&ids=<id>` 详情（返回单条，验证 detail 契约）
     * - `wd=<关键词>` 搜索
     * - `t=<分类 id>` 分类筛选
     *
     * 播放地址指向本服务的 `/open/clip.mp4`，离线也能真播，避免把
     * 「Python 跑通了」和「公网源今天挂了」两件事混在一起。
     */
    private fun pyApiPayload(path: String): String {
        data class Item(val id: String, val name: String, val typeId: String, val typeName: String)

        val query = path.substringAfter('?', "")
        fun param(key: String): String =
            query.split('&').firstOrNull { it.startsWith("$key=") }?.substringAfter('=').orEmpty()

        val all = listOf(
            Item("9101", "Python 爬虫演示·壹", "1", "Python 电影"),
            Item("9102", "Python 爬虫演示·贰", "1", "Python 电影"),
            Item("9103", "Chaquopy 剧场·壹", "2", "Python 剧集"),
            Item("9104", "Chaquopy 剧场·贰", "2", "Python 剧集"),
        )

        val typeId = param("t")
        val ids = param("ids")
        val word = param("wd")

        val chosen = all.filter { item ->
            (typeId.isEmpty() || item.typeId == typeId) &&
                (ids.isEmpty() || ids.split(',').contains(item.id)) &&
                (word.isEmpty() || item.name.contains(word, ignoreCase = true))
        }

        val playUrl = "第01集\$" + openUrl
        val list = chosen.joinToString(",") { item ->
            """{"vod_id":${item.id},"vod_name":"${item.name}","vod_type":"${item.typeName}",""" +
                """"vod_year":"2026","vod_pic":"","vod_remarks":"HD","vod_play_from":"py",""" +
                """"vod_play_url":"$playUrl","vod_content":"来自 Chaquopy 运行时的演示数据"}"""
        }

        return """{"code":1,"msg":"data ok","page":1,"pagecount":1,"limit":"20","total":${chosen.size},""" +
            """"class":[{"type_id":"1","type_name":"Python 电影"},{"type_id":"2","type_name":"Python 剧集"}],""" +
            """"list":[$list]}"""
    }

    /** query 里是否带 `do=ck`（catvod 的存活探测）。 */
    private fun isProxyCheck(path: String): Boolean =
        path.substringAfter('?', "")
            .split('&')
            .any { it == "do=ck" || it == "do=check" }

    private fun writeHead(out: BufferedOutputStream, code: Int, mime: String, length: Int) {
        val reason = when (code) {
            200 -> "OK"
            206 -> "Partial Content"
            400 -> "Bad Request"
            403 -> "Forbidden"
            404 -> "Not Found"
            502 -> "Bad Gateway"
            else -> "Error"
        }
        out.write("HTTP/1.1 $code $reason\r\nContent-Type: $mime\r\nContent-Length: $length\r\nConnection: close\r\n\r\n".toByteArray())
        out.flush()
    }

    /** 第三方垫片演练用的 JSON 片单（20 条，字段按 catvod homeContent 约定）。 */
    private fun shimJson(): String = buildString {
        append("{\"class\":[{\"type_id\":\"1\",\"type_name\":\"垫片分类\"}],\"list\":[")
        for (i in 1..20) {
            if (i > 1) append(',')
            append("{\"vod_id\":\"shim-$i\",\"vod_name\":\"gson 测试片 ").append(i)
                .append("\",\"vod_pic\":\"\",\"vod_remarks\":\"垫片来源\",\"type_name\":\"垫片分类\"}")
        }
        append("]}")
    }

    /** 第三方垫片演练用的 HTML 片单，结构是采集站常见的 ul > li > a。 */
    private fun shimHtml(): String = buildString {
        append("<html><head><title>jsoup shim fixture</title></head><body><ul class=\"list\">")
        for (i in 1..20) {
            append("<li class=\"item\"><a href=\"/detail/shim-").append(i)
                .append("\" class=\"title\">jsoup 测试片 ").append(i).append("</a></li>")
        }
        append("</ul></body></html>")
    }

    private fun clipBytes(): ByteArray = try {
        context.resources.openRawResource(R.raw.testclip).use { it.readBytes() }
    } catch (e: Exception) {
        Log.e(TAG, "[CHECK] probe clip load failed: ${e.message}")
        ByteArray(0)
    }

    /** 从 assets/spiders 下取 jar 字节（只允许这一层目录，避免路径穿越）。 */
    private fun jarBytes(name: String): ByteArray = try {
        if (name.contains("..") || name.contains('/')) {
            ByteArray(0)
        } else {
            context.assets.open("spiders/$name").use { it.readBytes() }
        }
    } catch (e: Exception) {
        Log.e(TAG, "[CHECK] probe jar load failed: $name ${e.message}")
        ByteArray(0)
    }

    companion object {
        private const val TAG = "MediaHub"
        private const val UA_PROXY = "Mozilla/5.0 (Linux; Android 9; MediaHub-Proxy/0.1)"

        /** catvod 生态里本地反代的约定端口。 */
        const val PREFERRED_PORT = 9978
    }
}
