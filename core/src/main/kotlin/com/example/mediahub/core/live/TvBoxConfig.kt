package com.example.mediahub.core.live

import com.example.mediahub.core.config.Json
import java.util.Base64

/**
 * 影视仓 / TVBox「配置地址」解析。
 *
 * 这类地址不是播放列表，而是一份 JSON；里面的 `lives` 数组才是直播源列表，
 * 形如 `{"name":"综合","url":"http://...","ua":"bingcha/1.1 (mianfeifenxiang)"}`。
 * 影视仓自己会把配置拆成「点播站点 + 直播源」两块，所以同一个地址在影视仓里
 * 既能点播也能看直播 —— 我们的 App 只需要 `lives` 这一块。
 *
 * 三个真实世界的坑，每一个都会让「直接当 m3u 解析」彻底失败：
 * 1. **按 UA 分流**：浏览器 UA 常常拿到 302/导航页，只有 `okhttp/3.x` 这类
 *    TVBox 客户端 UA 才返回配置本体。所以拉取侧要有 UA 尝试链。
 * 2. **图片伪装**：不少站点把配置做成 `.bmp`/`.webp`，实际是「JPEG 图头 +
 *    base64 JSON 拼在尾部」，用来绕开网关的关键字过滤。要按图片魔数识别、
 *    剥掉图、再解 base64。
 * 3. **JSON 带注释**：配置里常出现 `//{"key":"原创"...}` 这样的整行注释。
 *    严格 JSON 解析器会直接失败，而 URL 里也有 `//`，不能简单字符串替换 ——
 *    必须按字符串字面量状态逐字符剥离。
 */
object TvBoxConfig {

    /** `lives` 里的一条直播源。 */
    data class LiveSource(val name: String, val url: String, val ua: String?)

    /** 多仓配置里的一个子配置地址。 */
    data class Repo(val name: String, val url: String)

    private val IMAGE_MAGICS: List<ByteArray> = listOf(
        byteArrayOf(0xFF.toByte(), 0xD8.toByte()), // JPEG
        byteArrayOf(0x42, 0x4D), // BM -> BMP
        byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47), // PNG
        byteArrayOf(0x47, 0x49, 0x46, 0x38), // GIF8
        byteArrayOf(0x52, 0x49, 0x46, 0x46), // RIFF -> WEBP
    )

    /** 判断响应体是不是图片（配置伪装成图片时成立）。 */
    fun isImage(bytes: ByteArray): Boolean = IMAGE_MAGICS.any { magic ->
        bytes.size >= magic.size && magic.indices.all { bytes[it] == magic[it] }
    }

    /**
     * 从响应字节里取出配置 JSON。
     *
     * 纯文本直接返回从第一个 `{`/`[` 开始的正文；图片伪装则剥图、解 base64。
     * 返回 null 表示「这不是配置」（比如真图片、HTML、m3u 列表）。
     */
    fun extractJson(bytes: ByteArray): String? {
        if (!isImage(bytes)) {
            val text = String(bytes, Charsets.UTF_8).trim()
            val brace = text.indexOfFirst { it == '{' || it == '[' }
            if (brace < 0) return null
            // 只看前 4KB：后面可能是别的内容
            return text.substring(brace)
        }
        val tail = base64Region(bytes)
        if (tail.length < 32) return null
        return decodeAnyPhase(tail)
    }

    /**
     * 取出图片尾部那段 base64 文本。
     *
     * JPEG 用最后一个 `FF D9` 结束标记定位（base64 字母表里没有 0xFF，
     * 所以结尾标记不会出现在尾部正文里，这个判据是可靠的）。
     * BMP/PNG 没有统一结束标记，改为从尾部往回扫「连续的 base64 字符」——
     * 图片是二进制，几乎不可能出现长串合法 base64 字符，所以能扫到正确边界。
     */
    private fun base64Region(bytes: ByteArray): String {
        val start = if (bytes.size > 1 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) {
            val end = lastIndexOf(bytes, 0xFF.toByte(), 0xD9.toByte())
            if (end >= 0) end + 2 else 0
        } else {
            // 没有 JPEG 结束标记时，从尾部倒退找边界
            var boundary = bytes.size
            while (boundary > 0) {
                val c = (bytes[boundary - 1].toInt() and 0xFF).toChar()
                if (isBase64Char(c) || c == '\r' || c == '\n' || c == ' ' || c == '\t') boundary-- else break
            }
            boundary
        }
        if (start >= bytes.size) return ""
        val sb = StringBuilder(bytes.size - start)
        for (i in start until bytes.size) {
            val c = (bytes[i].toInt() and 0xFF).toChar()
            if (isBase64Char(c)) sb.append(c)
        }
        return sb.toString()
    }

    /**
     * 从 4 个可能的相位各试一次 base64 解码。
     *
     * 伪装脚本常在 base64 前面塞几个噪声字符（本项目实测是 `gaXicZbE**`），
     * 过滤掉非字母表字符后，剩余串相对 4 字节组的对齐可能整体偏移。
     * base64 以 4 字符为一组，所以只需试 0~3 这 4 种偏移。
     */
    private fun decodeAnyPhase(clean: String): String? {
        for (phase in 0..3) {
            if (clean.length - phase < 32) continue
            val body = clean.substring(phase)
            val padded = body + "=".repeat((4 - body.length % 4) % 4)
            val raw = runCatching { Base64.getDecoder().decode(padded) }.getOrNull() ?: continue
            val text = String(raw, Charsets.UTF_8)
            val brace = text.indexOf('{')
            if (brace < 0) continue
            if (text.indexOf('"', brace) < 0) continue
            return text.substring(brace)
        }
        return null
    }

    /** 剥离 `//` 行注释与 `/* */` 块注释，字符串字面量内的 `//` 保留。 */
    fun stripComments(json: String): String {
        val out = StringBuilder(json.length)
        var i = 0
        var inString = false
        var escaped = false
        while (i < json.length) {
            val c = json[i]
            if (inString) {
                out.append(c)
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                i++
                continue
            }
            when {
                c == '"' -> {
                    inString = true
                    out.append(c)
                    i++
                }
                c == '/' && i + 1 < json.length && json[i + 1] == '/' -> {
                    while (i < json.length && json[i] != '\n') i++
                }
                c == '/' && i + 1 < json.length && json[i + 1] == '*' -> {
                    i += 2
                    while (i + 1 < json.length && !(json[i] == '*' && json[i + 1] == '/')) i++
                    i += 2
                }
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString()
    }

    /** 配置里是否声明了 `lives` 字段（区分「配置但没直播源」与「根本不是配置」）。 */
    fun hasLivesKey(json: String): Boolean =
        Regex("\"lives\"\\s*:").containsMatchIn(stripComments(json))

    /** 提取 `lives` 数组。解析失败、没有该字段都返回空列表。 */
    fun parseLives(json: String): List<LiveSource> {
        val root = parseRoot(json) ?: return emptyList()
        val array = Json.asArray(root["lives"])
        val out = ArrayList<LiveSource>(array.size)
        for (element in array) {
            val obj = Json.asObject(element)
            val url = Json.str(obj["url"]).trim()
            if (url.isEmpty()) continue
            val name = Json.str(obj["name"]).trim().ifEmpty { "直播源" }
            val ua = Json.str(obj["ua"]).trim().ifEmpty { null }
            out.add(LiveSource(name = name, url = url, ua = ua))
        }
        return out
    }

    /** 提取多仓配置的 `urls` 数组（子配置列表）。单仓配置返回空。 */
    fun parseRepos(json: String): List<Repo> {
        val root = parseRoot(json) ?: return emptyList()
        val array = Json.asArray(root["urls"])
        val out = ArrayList<Repo>(array.size)
        for (element in array) {
            val obj = Json.asObject(element)
            val url = Json.str(obj["url"]).trim()
            if (url.isEmpty()) continue
            out.add(Repo(name = Json.str(obj["name"]).trim().ifEmpty { "子配置" }, url = url))
        }
        return out
    }

    private fun parseRoot(json: String): Map<String, Any?>? =
        runCatching { Json.asObject(Json.parse(stripComments(json))) }.getOrNull()

    private fun lastIndexOf(bytes: ByteArray, first: Byte, second: Byte): Int {
        var i = bytes.size - 2
        while (i >= 0) {
            if (bytes[i] == first && bytes[i + 1] == second) return i
            i--
        }
        return -1
    }

    private fun isBase64Char(c: Char): Boolean =
        c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '+' || c == '/' || c == '='
}
