package com.example.mediahub.core.shim

/**
 * jsoup 垫片的 DOM 层：一个够用的 HTML 解析器。
 *
 * 为什么不用 Android 自带的 Html.fromHtml：它产出的是 Spanned，没有树结构，
 * `select("div.list a")` 这种采集站最常见的取数方式根本无从实现。
 * 又不引入真 jsoup：宿主 APK 多一个 300KB 的依赖，只为跑几个测试 jar 不划算。
 *
 * 覆盖真实爬虫实际用到的部分：嵌套标签、属性、script/style 忽略、实体还原、
 * 文档顺序的 text()、相对链接绝对化。不做容错 HTML 修复（真实站点基本都合规）。
 */
class ShimNode(
    val tag: String,
    val attrs: MutableMap<String, String> = LinkedHashMap(),
    val parent: ShimNode? = null,
    val baseUri: String = "",
) {
    /** String 或 ShimNode，按文档顺序保存，text() 依赖它。 */
    val content = ArrayList<Any>()

    /** 只含子节点，选择器遍历用。与 content 里的 ShimNode 是同一批对象。 */
    val children = ArrayList<ShimNode>()

    /** script/style 的文本不参与 text()，与 jsoup 行为一致。 */
    val hidden: Boolean = tag == "script" || tag == "style"
}

object HtmlDom {

    private val VOID_TAGS = setOf(
        "area", "base", "br", "col", "embed", "hr", "img", "input",
        "link", "meta", "param", "source", "track", "wbr",
    )

    @JvmStatic
    @JvmOverloads
    fun parse(html: String, baseUri: String = ""): ShimNode {
        val root = ShimNode("#root", baseUri = baseUri)
        val stack = ArrayList<ShimNode>().apply { add(root) }
        var i = 0

        while (i < html.length) {
            if (html[i] != '<') {
                val next = html.indexOf('<', i)
                val end = if (next < 0) html.length else next
                val text = html.substring(i, end)
                if (text.isNotEmpty()) appendText(stack.last(), decodeEntities(text))
                i = end
                continue
            }
            if (html.startsWith("<!--", i)) {
                val end = html.indexOf("-->", i + 4)
                i = if (end < 0) html.length else end + 3
                continue
            }
            if (html.startsWith("<!", i) || html.startsWith("<?", i)) {
                val end = html.indexOf('>', i + 2)
                i = if (end < 0) html.length else end + 1
                continue
            }
            if (html.startsWith("</", i)) {
                val end = html.indexOf('>', i + 2)
                if (end < 0) break
                val name = html.substring(i + 2, end).trim().lowercase()
                while (stack.size > 1 && stack.last().tag != name) stack.removeAt(stack.lastIndex)
                if (stack.size > 1 && stack.last().tag == name) stack.removeAt(stack.lastIndex)
                i = end + 1
                continue
            }

            val end = findTagEnd(html, i + 1)
            if (end < 0) break
            var body = html.substring(i + 1, end).trim()
            val selfClosing = body.endsWith('/')
            if (selfClosing) body = body.dropLast(1).trimEnd()
            val (tag, attrs) = parseTag(body)
            if (tag.isEmpty()) { i = end + 1; continue }

            val node = ShimNode(tag, attrs, stack.last(), baseUri)
            val parent = stack.last()
            parent.content.add(node)
            parent.children.add(node)
            if (!selfClosing && tag !in VOID_TAGS) stack.add(node)
            i = end + 1
        }
        return root
    }

    /** 属性值里的 `>` 不能当成标签结束，否则带 title="a > b" 的节点会整棵解析错。 */
    private fun findTagEnd(html: String, from: Int): Int {
        var quote = 0.toChar()
        for (i in from until html.length) {
            val c = html[i]
            if (quote != 0.toChar()) {
                if (c == quote) quote = 0.toChar()
            } else when (c) {
                '"', '\'' -> quote = c
                '>' -> return i
            }
        }
        return -1
    }

    private fun parseTag(body: String): Pair<String, MutableMap<String, String>> {
        val attrs = LinkedHashMap<String, String>()
        val tokens = tokenizeAttrs(body)
        val tag = tokens.firstOrNull()?.first?.lowercase().orEmpty()
        for ((key, value) in tokens.drop(1)) {
            if (key.isNotEmpty()) attrs[key.lowercase()] = value
        }
        return tag to attrs
    }

    /** 返回 (名字, 值) 列表；第一个元素是标签名，值为空。 */
    private fun tokenizeAttrs(body: String): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        var i = 0
        while (i < body.length) {
            while (i < body.length && body[i].isWhitespace()) i++
            if (i >= body.length) break
            val start = i
            while (i < body.length && !body[i].isWhitespace() && body[i] != '=') i++
            val name = body.substring(start, i)
            while (i < body.length && body[i].isWhitespace()) i++
            var value = ""
            if (i < body.length && body[i] == '=') {
                i++
                while (i < body.length && body[i].isWhitespace()) i++
                if (i < body.length && (body[i] == '"' || body[i] == '\'')) {
                    val q = body[i++]
                    val vstart = i
                    while (i < body.length && body[i] != q) i++
                    value = body.substring(vstart, i.coerceAtMost(body.length))
                    if (i < body.length) i++
                } else {
                    val vstart = i
                    while (i < body.length && !body[i].isWhitespace()) i++
                    value = body.substring(vstart, i)
                }
            }
            out += name to value
        }
        return out
    }

    private fun appendText(node: ShimNode, text: String) {
        node.content.add(text)
        // 合并相邻文本，避免 select().text() 出现一堆碎片
        val last = node.content.lastOrNull()
        if (last is String && node.content.size >= 2 && node.content[node.content.size - 2] is String) {
            val prev = node.content[node.content.size - 2] as String
            node.content[node.content.size - 2] = prev + last
            node.content.removeAt(node.content.lastIndex)
        }
    }

    @JvmStatic
    fun text(node: ShimNode): String {
        if (node.hidden) return ""
        val sb = StringBuilder()
        collect(node, sb)
        return collapseWhitespace(sb.toString())
    }

    @JvmStatic
    fun ownText(node: ShimNode): String {
        val sb = StringBuilder()
        node.content.forEach { if (it is String) sb.append(it) }
        return collapseWhitespace(sb.toString())
    }

    private fun collect(node: ShimNode, out: StringBuilder) {
        if (node.hidden) return
        node.content.forEach {
            when (it) {
                is String -> out.append(it)
                is ShimNode -> collect(it, out)
            }
        }
    }

    @JvmStatic
    fun isVoidTag(tag: String): Boolean = tag.lowercase() in VOID_TAGS

    @JvmStatic
    fun attr(node: ShimNode, name: String): String = node.attrs[name.lowercase()].orEmpty()

    @JvmStatic
    fun hasAttr(node: ShimNode, name: String): Boolean = node.attrs.containsKey(name.lowercase())

    /**
     * 相对链接绝对化。采集站详情页大量写 `/detail/123.html`，
     * 不拼 base 就得到一个播放器根本访问不了的相对地址。
     */
    @JvmStatic
    fun absUrl(node: ShimNode, name: String, baseUri: String): String {
        val raw = attr(node, name)
        if (raw.isEmpty()) return ""
        if (raw.startsWith("http://", true) || raw.startsWith("https://", true) ||
            raw.startsWith("data:", true) || raw.startsWith("javascript:", true)
        ) return raw
        val base = baseUri.ifBlank { node.baseUri }
        if (base.isEmpty()) return raw
        val schemeEnd = base.indexOf("://")
        if (schemeEnd < 0) return raw
        val scheme = base.substring(0, schemeEnd)
        val rest = base.substring(schemeEnd + 3)
        val slash = rest.indexOf('/')
        val origin = if (slash < 0) "$scheme://$rest" else "$scheme://${rest.substring(0, slash)}"
        return when {
            raw.startsWith("//") -> "$scheme:$raw"
            raw.startsWith("/") -> origin + raw
            else -> {
                val dir = if (slash < 0) "$origin/" else base.substringBeforeLast('/') + "/"
                dir + raw
            }
        }
    }

    @JvmStatic
    fun collapseWhitespace(text: String): String {
        val sb = StringBuilder()
        var pendingSpace = false
        for (c in text) {
            when {
                c.isWhitespace() || c == '\u00a0' -> pendingSpace = sb.isNotEmpty()
                pendingSpace -> { sb.append(' '); pendingSpace = false; sb.append(c) }
                else -> sb.append(c)
            }
        }
        return sb.toString().trim()
    }

    @JvmStatic
    fun decodeEntities(text: String): String {
        if ('&' !in text) return text
        val sb = StringBuilder()
        var i = 0
        while (i < text.length) {
            if (text[i] != '&') { sb.append(text[i++]); continue }
            val end = text.indexOf(';', i + 1)
            if (end < 0 || end - i > 12) { sb.append(text[i++]); continue }
            val entity = text.substring(i + 1, end)
            val decoded = when (entity) {
                "nbsp" -> " "
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos", "#39" -> "'"
                else -> when {
                    entity.startsWith("#x", true) ->
                        entity.drop(2).toIntOrNull(16)?.toChar()?.toString()
                    entity.startsWith("#") ->
                        entity.drop(1).toIntOrNull(10)?.toChar()?.toString()
                    else -> null
                }
            }
            if (decoded == null) sb.append(text, i, end + 1) else sb.append(decoded)
            i = end + 1
        }
        return sb.toString()
    }
}
