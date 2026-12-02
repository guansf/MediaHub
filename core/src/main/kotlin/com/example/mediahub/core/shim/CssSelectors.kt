package com.example.mediahub.core.shim

/**
 * jsoup 垫片的 CSS 选择器子集。
 *
 * 采集站爬虫最常用的是 `div.list li a`、`.title`、`#content`、`a[href]`、
 * `div.item > a` 以及逗号分组。这里覆盖这几种，配套的 write 操作（增删改）
 * 一律不做 —— 爬虫只读。
 */
data class CssStep(
    val tag: String = "",
    val id: String = "",
    val classes: List<String> = emptyList(),
    val attr: String = "",
    val attrValue: String? = null,
    /** 空表示第一步；">" 表示直接子元素；" " 表示任意后代。 */
    val combinator: String = "",
)

object CssSelectors {

    @JvmStatic
    fun select(root: ShimNode, css: String): List<ShimNode> {
        val groups = parse(css)
        if (groups.isEmpty()) return emptyList()
        val out = LinkedHashSet<ShimNode>()
        for (chain in groups) {
            var current = descendants(root).filter { matches(chain[0], it) }
            for (i in 1 until chain.size) {
                val step = chain[i]
                val next = ArrayList<ShimNode>()
                for (node in current) {
                    val candidates = if (step.combinator == ">") node.children else descendants(node)
                    next.addAll(candidates.filter { matches(step, it) })
                }
                current = next
                if (current.isEmpty()) break
            }
            out.addAll(current)
        }
        return out.toList()
    }

    @JvmStatic
    fun selectFirst(root: ShimNode, css: String): ShimNode? = select(root, css).firstOrNull()

    @JvmStatic
    fun matches(step: CssStep, node: ShimNode): Boolean {
        if (step.tag.isNotEmpty() && !step.tag.equals(node.tag, ignoreCase = true)) return false
        if (step.id.isNotEmpty() && step.id != HtmlDom.attr(node, "id")) return false
        if (step.classes.isNotEmpty()) {
            val present = HtmlDom.attr(node, "class").split(Regex("\\s+")).toSet()
            if (!step.classes.all { it in present }) return false
        }
        if (step.attr.isNotEmpty()) {
            if (!HtmlDom.hasAttr(node, step.attr)) return false
            if (step.attrValue != null && HtmlDom.attr(node, step.attr) != step.attrValue) return false
        }
        return true
    }

    fun parse(css: String): List<List<CssStep>> {
        val groups = ArrayList<List<CssStep>>()
        for (rawGroup in css.split(',')) {
            val group = parseGroup(rawGroup.trim())
            if (group.isNotEmpty()) groups += group
        }
        return groups
    }

    private fun parseGroup(raw: String): List<CssStep> {
        if (raw.isEmpty()) return emptyList()
        val steps = ArrayList<CssStep>()
        // `div.item>a` 与 `div.item > a` 都要认；属性选择器里不支持 '>'，先归一再切
        val tokens = raw.replace(">", " > ").split(Regex("\\s+"))
        var combinator = ""
        for (token in tokens) {
            if (token == ">") { combinator = ">"; continue }
            if (token.isEmpty()) continue
            steps += parseSingle(token, combinator)
            combinator = " "
        }
        return steps
    }

    /** 支持 tag、.class、#id、[attr]、[attr=value] 的任意组合。 */
    private fun parseSingle(token: String, combinator: String): CssStep {
        var tag = ""
        var id = ""
        val classes = ArrayList<String>()
        var attr = ""
        var attrValue: String? = null
        var i = 0
        while (i < token.length) {
            when (token[i]) {
                '#' -> {
                    val end = findTokenEnd(token, i + 1)
                    id = token.substring(i + 1, end)
                    i = end
                }
                '.' -> {
                    val end = findTokenEnd(token, i + 1)
                    classes += token.substring(i + 1, end)
                    i = end
                }
                '[' -> {
                    val end = token.indexOf(']', i + 1)
                    if (end < 0) { i = token.length; continue }
                    val inside = token.substring(i + 1, end)
                    val eq = inside.indexOf('=')
                    if (eq < 0) {
                        attr = inside.trim()
                    } else {
                        attr = inside.substring(0, eq).trim()
                        attrValue = inside.substring(eq + 1).trim().trim('"', '\'')
                    }
                    i = end + 1
                }
                else -> {
                    val end = findTokenEnd(token, i)
                    tag = token.substring(i, end)
                    i = end
                }
            }
        }
        return CssStep(tag, id, classes, attr, attrValue, combinator)
    }

    private fun findTokenEnd(text: String, from: Int): Int {
        var i = from
        while (i < text.length && text[i] !in "#.[") i++
        return i
    }

    private fun descendants(node: ShimNode): List<ShimNode> {
        val out = ArrayList<ShimNode>()
        fun walk(parent: ShimNode) {
            for (child in parent.children) {
                out += child
                walk(child)
            }
        }
        walk(node)
        return out
    }
}
