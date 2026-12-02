package com.example.mediahub.core.config

/**
 * 兼容 TVBox 旧格式的实际写法：带注释、带尾逗号的「类 JSON」配置。
 *
 * 线上流传的 TVBox 配置里 `//` 行注释和「斜杠星号 … 星号斜杠」的块注释非常普遍（官方示例本身就在
 * 注释里写字段说明），而 [Json] 是纯递归下降解析器，遇到注释直接抛异常。此前清单里
 * 「TVBox 旧格式能解析」一直不成立，就是因为少了这一层。
 *
 * 剥离必须**按字符扫描并跟踪字符串状态**，不能正则替换：
 * `"https://api.example.com"` 里的 `//` 是协议分隔符，正则一替换就把所有 URL 削成
 * `"https:`，配置能解析但站点全挂 —— 比直接报错更难查。
 */
object JsonComments {

    /** 剥注释 + 去尾逗号，返回可直接喂给 [Json.parse] 的文本。 */
    fun normalize(text: String): String = stripTrailingCommas(strip(text))

    /**
     * 剥离 `//` 行注释与块注释（斜杠星号 … 星号斜杠）。
     *
     * 行注释只吞到换行前、保留换行：若把换行一起吞掉，`"a": 1, // 说明` 与下一行会
     * 粘成 `"a": 1, "b": 2`（这本没错），但 `"a" // 说明` 换行 `: 1` 这种断行写法则会
     * 粘成 `"a" : 1` 之外的多余拼接，保留换行最稳。
     */
    fun strip(text: String): String {
        if (text.indexOf("//") < 0 && text.indexOf("/*") < 0) return text
        val sb = StringBuilder(text.length)
        var i = 0
        var inString = false
        while (i < text.length) {
            val c = text[i]
            if (inString) {
                if (c == '\\' && i + 1 < text.length) {
                    // 转义序列整体保留，否则 \" 会被当成字符串结束
                    sb.append(c).append(text[i + 1])
                    i += 2
                    continue
                }
                if (c == '"') inString = false
                sb.append(c)
                i++
                continue
            }
            when {
                c == '"' -> {
                    inString = true
                    sb.append(c)
                    i++
                }
                c == '/' && i + 1 < text.length && text[i + 1] == '/' -> {
                    i += 2
                    while (i < text.length && text[i] != '\n') i++
                }
                c == '/' && i + 1 < text.length && text[i + 1] == '*' -> {
                    i += 2
                    while (i + 1 < text.length && !(text[i] == '*' && text[i + 1] == '/')) i++
                    i = if (i + 1 < text.length) i + 2 else text.length
                }
                else -> {
                    sb.append(c)
                    i++
                }
            }
        }
        return sb.toString()
    }

    /**
     * 去掉 `,` 后面紧跟 `}` 或 `]` 的尾逗号。
     *
     * 同样要避开字符串：`"a,b"`、`"结尾],"` 这类内容里的逗号不能删。判断方式是遇到
     * 逗号后向后跳过空白与已被剥掉的注释残渣，看到闭合括号才认定它是尾逗号。
     */
    fun stripTrailingCommas(text: String): String {
        val sb = StringBuilder(text.length)
        var i = 0
        var inString = false
        while (i < text.length) {
            val c = text[i]
            if (inString) {
                if (c == '\\' && i + 1 < text.length) {
                    sb.append(c).append(text[i + 1])
                    i += 2
                    continue
                }
                if (c == '"') inString = false
                sb.append(c)
                i++
                continue
            }
            if (c == '"') {
                inString = true
                sb.append(c)
                i++
                continue
            }
            if (c == ',') {
                var j = i + 1
                while (j < text.length && text[j].isWhitespace()) j++
                if (j < text.length && (text[j] == '}' || text[j] == ']')) {
                    // 尾逗号：丢掉逗号本身，把后面的空白原样留下
                    i++
                    continue
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }
}
