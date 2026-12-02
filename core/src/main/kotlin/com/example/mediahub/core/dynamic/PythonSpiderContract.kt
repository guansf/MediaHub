package com.example.mediahub.core.dynamic

import com.example.mediahub.core.config.Json

/** Python 爬虫违反了 JSON 契约。单独一个类型，便于 UI 区分「脚本写错了」和「网络失败了」。 */
class PythonContractException(message: String) : RuntimeException(message)

/**
 * Python 爬虫返回值契约校验。
 *
 * 为什么要在宿主侧校验：`SpiderJsonMapper` 为了兼容真实采集站的脏数据，解析失败时
 * 返回空列表而不抛错。这个宽容对线上是必要的，但对**刚写的 Python 脚本**是灾难——
 * 脚本少写一层 `{"list": [...]}` 或者 `json.dumps` 少个括号，界面只会显示「0 条」，
 * 完全没有线索。所以在入口处先验一次形状，把「0 条」变成一句能照着改的话。
 *
 * 校验通过后返回**裁剪过的 JSON**：脚本常在 JSON 前后拼调试输出，直接交给下游也能解析，
 * 但裁剪后体积更小、日志更干净。
 */
object PythonSpiderContract {

    private val LIST_ENDPOINTS = setOf("home", "category", "detail", "search")

    /**
     * @param endpoint home / category / detail / search / player
     * @param raw 脚本返回的原始字符串
     * @return 裁剪后的合法 JSON（可直接交给 SpiderJsonMapper）
     * @throws PythonContractException 形状不对时，消息里说明「要什么、实际是什么」
     */
    fun validate(endpoint: String, raw: String): String {
        val text = raw.trim()
        if (text.isEmpty()) {
            throw PythonContractException(
                "Python 爬虫 $endpoint 返回空字符串：脚本函数是否忘了 return，或者异常被 except 吞掉了？",
            )
        }

        val sliced = sliceJson(text)
        // core 的 Json.parse 是宽容解析：截断的 `{"list":[{...}` 不会抛错，而是静默返回
        // 已经解析出来的那部分。对真机采集站这是必要的容错，但在这里会把「脚本拼字符串
        // 少了个括号」变成「片单少了几条」这种毫无线索的现象，所以先做一次括号配平检查。
        if (!balanced(sliced)) {
            throw PythonContractException(
                "Python 爬虫 $endpoint 返回值括号不配对，JSON 被截断了（前 120 字：${text.take(120)}）。" +
                    "如果脚本在拼字符串，请改用 mediahub_lib.dumps()。",
            )
        }
        val root = runCatching { Json.parse(sliced) }.getOrNull()
            ?: throw PythonContractException(
                "Python 爬虫 $endpoint 返回值不是合法 JSON（前 120 字：${text.take(120)}）。" +
                    "如果脚本拼字符串，请改用 mediahub_lib.dumps()。",
            )

        if (endpoint == "player") return validatePlayer(sliced, root)

        if (endpoint !in LIST_ENDPOINTS) return sliced

        if (root is List<*>) {
            throw PythonContractException(
                "Python 爬虫 $endpoint 返回的是数组，需要对象包一层：{\"list\": [...]}。",
            )
        }

        val obj = Json.asObject(root)
        if (!obj.containsKey("list")) {
            val keys = obj.keys.take(6).joinToString(", ").ifEmpty { "（空对象）" }
            throw PythonContractException(
                "Python 爬虫 $endpoint 返回值缺少 list 字段，当前字段：$keys。",
            )
        }
        val list = Json.asArray(obj["list"])
        if (endpoint == "detail" && list.isEmpty()) {
            throw PythonContractException(
                "Python 爬虫 detail 返回的 list 是空的：请求指定了 id 却查不到条目，" +
                    "检查脚本里 detail(vid) 的参数有没有被当成字符串丢了。",
            )
        }
        return sliced
    }

    private fun validatePlayer(sliced: String, root: Any?): String {
        val obj = Json.asObject(root)
        val url = Json.str(obj["url"])
        if (url.isBlank()) {
            val keys = obj.keys.take(6).joinToString(", ").ifEmpty { "（空对象）" }
            throw PythonContractException(
                "Python 爬虫 player 返回的 url 为空，当前字段：$keys。" +
                    "要么给出可播地址，要么把播放地址透传给宿主。",
            )
        }
        return sliced
    }

    /**
     * 切出最外层 `{...}` / `[...]`。
     *
     * 与 `SpiderJsonMapper.safeParse` 同源：脚本里 `print` 调试输出很常见，
     * 与其要求脚本作者保证纯净，不如在宿主这边容错。
     */
    private fun sliceJson(text: String): String {
        val start = text.indexOfFirst { it == '{' || it == '[' }
        if (start < 0) return text
        val end = text.lastIndexOfAny(charArrayOf('}', ']'))
        if (end <= start) return text
        return text.substring(start, end + 1)
    }

    /**
     * 括号配平检查（跳过字符串内部）。
     *
     * 只查配对，不做完整语法分析：目标是拦住「被截断」这一类最常见、也最难自查的错误，
     * 真正的语法错误由 `Json.parse` 兜底。
     */
    private fun balanced(text: String): Boolean {
        var depth = 0
        var inString = false
        var escaped = false
        for (c in text) {
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{', '[' -> depth++
                '}', ']' -> {
                    depth--
                    if (depth < 0) return false
                }
            }
        }
        return depth == 0 && !inString
    }
}
