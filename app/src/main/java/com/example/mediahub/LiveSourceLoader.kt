package com.example.mediahub

import com.example.mediahub.core.live.PlaylistParser
import com.example.mediahub.core.live.TvBoxConfig
import com.example.mediahub.core.model.Channel
import java.net.IDN
import java.net.URI

/**
 * 加载自定义直播源。
 *
 * 用户能接触到的「直播地址」其实有三种形态，必须一种一种认，否则会把
 * 有效地址误判成无效：
 *
 * 1. **播放列表**：m3u / txt / json，打开就是频道列表 —— 直接解析。
 * 2. **影视仓配置地址**：形如 `http://www.饭太硬.net/tv`。它是一份 JSON，
 *    里面的 `lives` 数组才是直播源。影视仓里填同一个地址既能点播也能看直播，
 *    所以用户会理所当然地把它当「直播源」给我们 —— 必须拆出 `lives` 再拉一层。
 * 3. **多仓配置**：JSON 里没有 `lives` 只有 `urls`（子配置列表）。要进子配置再找。
 *
 * 还有两个必踩的坑：[TvBoxConfig] 的注释里写了图片伪装和 JSON 注释，
 * 这里补另外两个：
 * - **中文域名**：`www.饭太硬.cc` 直接丢给 HttpURLConnection 会 getaddrinfo failed，
 *   必须先 punycode 成 `xn--` 形式。
 * - **按 UA 分流**：同一个地址，浏览器 UA 拿到 302/导航页，只有 `okhttp/3.x`
 *   这类 TVBox 客户端 UA 才给配置本体。所以要按内容判定而不是按状态码判定，
 *   并在拿到网页时换下一个 UA 重试。
 */
object LiveSourceLoader {

    sealed class Result {
        data class Ok(
            val channels: List<Channel>,
            val raw: String,
            val finalUrl: String,
            /** 实际用的是配置里的哪条直播源（综合 / 虎牙一起看 …），播放列表为空串。 */
            val sourceName: String = "",
            /** 该直播源的真实 m3u 地址，便于排查。 */
            val liveUrl: String = "",
        ) : Result()

        data class Fail(val message: String) : Result()
    }

    /** 浏览器 UA：绝大多数 m3u 直链只认它。 */
    private const val UA_BROWSER =
        "Mozilla/5.0 (Linux; Android 9; MediaHub/0.1) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"

    /** TVBox 客户端 UA：配置地址常常只对这个放行。 */
    private const val UA_TVBOX = "okhttp/3.15.0"

    private const val MAX_REPO_DEPTH = 1
    private const val MAX_LIVE_TRIES = 4

    fun load(urlInput: String, headers: Map<String, String> = emptyMap()): Result {
        val url = urlInput.trim()
        if (url.isBlank()) return Result.Fail("订阅地址为空")

        val ascii = try {
            toAsciiUrl(url)
        } catch (e: Exception) {
            return Result.Fail("地址格式不对：$url（${e.message}）")
        }
        return loadResolved(ascii, headers, depth = 0)
    }

    private fun loadResolved(ascii: String, headers: Map<String, String>, depth: Int): Result {
        var lastReason = ""

        for (ua in uaChain(headers)) {
            val bytes = try {
                fetch(ascii, ua, headers)
            } catch (e: Exception) {
                lastReason = "拉取失败：${e.message ?: e.javaClass.simpleName}"
                continue
            }
            if (bytes.isEmpty()) {
                lastReason = "订阅源返回空内容"
                continue
            }

            when (val payload = classify(bytes)) {
                is Payload.Playlist -> return parsePlaylist(payload.text, ascii)

                is Payload.Config -> {
                    val live = fromConfig(payload.json, ascii, headers)
                    // 配置本身有效但子层拉不到时，换 UA 重试没有意义，直接返回原因
                    if (live is Result.Ok) return live
                    if (depth < MAX_REPO_DEPTH) {
                        val deeper = fromMultiRepo(payload.json, headers, depth)
                        if (deeper != null) return deeper
                    }
                    return live
                }

                is Payload.WebPage -> {
                    lastReason = "这个地址返回的是网页，不是直播订阅源（可能是导航页或被 UA 拦截）。" +
                        "影视仓「配置地址」通常也要用客户端 UA 才给 JSON。"
                    continue
                }

                is Payload.Image -> {
                    lastReason = "这个地址返回的是图片，里面没有可解码的配置数据。"
                    continue
                }

                is Payload.Unknown -> {
                    lastReason = "无法识别的内容格式（不是 m3u/txt/json，也不是影视仓配置）"
                    continue
                }
            }
        }
        return Result.Fail(lastReason.ifEmpty { "拉取失败，地址不可达" })
    }

    // ---------------------------------------------------------------- 配置地址

    private fun fromConfig(json: String, baseUrl: String, headers: Map<String, String>): Result {
        val lives = TvBoxConfig.parseLives(json)
        if (lives.isEmpty()) {
            return if (TvBoxConfig.hasLivesKey(json)) {
                Result.Fail("这是影视仓配置，但 lives 是空的，没有可用直播源。")
            } else {
                Result.Fail(
                    "这是影视仓「配置地址」，里面只有点播站点、没有直播源（lives）。" +
                        "换成带直播源的配置，或直接填直播 m3u 列表地址。"
                )
            }
        }

        val ordered = lives.sortedBy { livePriority(it.name) }
        val errors = mutableListOf<String>()
        for (live in ordered.take(MAX_LIVE_TRIES)) {
            val ua = live.ua ?: UA_BROWSER
            val text = try {
                String(fetch(live.url, ua, emptyMap()), Charsets.UTF_8)
            } catch (e: Exception) {
                errors += "${live.name}：${e.message ?: e.javaClass.simpleName}"
                continue
            }
            val channels = runCatching { PlaylistParser.parse(text) }.getOrDefault(emptyList())
            if (channels.isEmpty()) {
                errors += "${live.name}：没解析出频道"
                continue
            }
            return Result.Ok(
                channels = channels,
                raw = text,
                finalUrl = baseUrl,
                sourceName = live.name,
                liveUrl = live.url,
            )
        }
        return Result.Fail("配置里的直播源都拉不到 —— ${errors.joinToString("；")}")
    }

    /** 多仓配置：`urls` 里挑前几个子配置继续找 `lives`。 */
    private fun fromMultiRepo(json: String, headers: Map<String, String>, depth: Int): Result? {
        val repos = TvBoxConfig.parseRepos(json)
        if (repos.isEmpty()) return null
        val errors = mutableListOf<String>()
        for (repo in repos.take(3)) {
            val sub = try {
                loadResolved(toAsciiUrl(repo.url), headers, depth + 1)
            } catch (e: Exception) {
                errors += "${repo.name}：${e.message ?: e.javaClass.simpleName}"
                continue
            }
            if (sub is Result.Ok) return sub
            if (sub is Result.Fail) errors += "${repo.name}：${sub.message}"
        }
        return Result.Fail("这是影视仓多仓配置，试了几个子配置都没有可用直播源 —— ${errors.joinToString("；")}")
    }

    /** 名字带「综合/央视」的优先：那才是 IPTV 直播；虎牙/斗鱼是轮播，不适合当电视看。 */
    private fun livePriority(name: String): Int = when {
        name.contains("综合") -> 0
        name.contains("央视") || name.contains("CCTV", ignoreCase = true) -> 1
        name.contains("虎牙") || name.contains("斗鱼") || name.contains("YY") -> 3
        else -> 2
    }

    // ---------------------------------------------------------------- 内容判定

    private sealed class Payload {
        class Playlist(val text: String) : Payload()
        class Config(val json: String) : Payload()
        object WebPage : Payload()
        object Image : Payload()
        object Unknown : Payload()
    }

    private fun classify(bytes: ByteArray): Payload {
        // 图片伪装优先：真图片和「图 + base64 配置」都是图片魔数，区别在尾部能不能解出 JSON
        if (TvBoxConfig.isImage(bytes)) {
            val json = TvBoxConfig.extractJson(bytes) ?: return Payload.Image
            return Payload.Config(json)
        }

        val text = String(bytes, Charsets.UTF_8)
        val head = text.trimStart()
        if (head.isEmpty()) return Payload.Unknown

        if (looksLikeHtml(head.take(300))) return Payload.WebPage

        if (head.startsWith("#EXTM3U", ignoreCase = true)) return Payload.Playlist(text)

        if (head.startsWith("{") || head.startsWith("[")) {
            val json = TvBoxConfig.extractJson(bytes) ?: return Payload.Unknown
            // 配置 = 有 lives / urls / sites；否则按 JSON 播放列表（本项目的分组结构）
            if (TvBoxConfig.hasLivesKey(json) || hasKey(json, "urls") || hasKey(json, "sites")) {
                return Payload.Config(json)
            }
            return Payload.Playlist(text)
        }

        // 其余按 TXT 订阅，但要有「名字,地址」这种带协议的行，否则当未知
        if (Regex("""(?m)^[^#\r\n]+,\s*(https?|rtmp|rtsp|rtp)://""").containsMatchIn(text)) {
            return Payload.Playlist(text)
        }
        return Payload.Unknown
    }

    private fun hasKey(json: String, key: String): Boolean =
        Regex("\"$key\"\\s*:").containsMatchIn(TvBoxConfig.stripComments(json))

    private fun parsePlaylist(text: String, url: String): Result {
        val channels = try {
            PlaylistParser.parse(text)
        } catch (e: Exception) {
            return Result.Fail("解析失败：${e.message ?: e.javaClass.simpleName}")
        }
        if (channels.isEmpty()) {
            return Result.Fail("没解析出任何频道，确认地址是 m3u/txt/json 订阅而不是网页或图片")
        }
        return Result.Ok(channels, text, url)
    }

    // ---------------------------------------------------------------- 网络

    private fun uaChain(headers: Map<String, String>): List<String> {
        val explicit = headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value
        return buildList {
            if (!explicit.isNullOrBlank()) add(explicit)
            add(UA_BROWSER)
            add(UA_TVBOX)
        }.distinct()
    }

    private fun fetch(url: String, ua: String?, headers: Map<String, String>): ByteArray {
        val merged = LinkedHashMap<String, String>()
        headers.forEach { (k, v) -> if (!k.equals("User-Agent", ignoreCase = true)) merged[k] = v }
        if (!ua.isNullOrBlank()) merged["User-Agent"] = ua
        return AndroidHttp.download(url, merged)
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
