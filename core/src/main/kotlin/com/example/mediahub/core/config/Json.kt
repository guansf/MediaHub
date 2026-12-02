package com.example.mediahub.core.config

/**
 * 极简 JSON 解析器（递归下降，零第三方依赖）。
 * 只覆盖配置场景需要的类型：object / array / string / number / bool / null。
 * 真实项目可直接换成 kotlinx.serialization 或 Moshi，这里保持 core 模块纯净。
 */
object Json {

    fun parse(text: String): Any? {
        val p = Parser(text)
        return p.parseValue()
    }

    @Suppress("UNCHECKED_CAST")
    fun asObject(value: Any?): Map<String, Any?> = value as? Map<String, Any?> ?: emptyMap()

    @Suppress("UNCHECKED_CAST")
    fun asArray(value: Any?): List<Any?> = value as? List<Any?> ?: emptyList()

    fun str(value: Any?): String = value as? String ?: ""

    fun int(value: Any?): Int = when (value) {
        is Number -> value.toInt()
        is String -> value.toIntOrNull() ?: 0
        else -> 0
    }

    fun bool(value: Any?): Boolean = value as? Boolean ?: false

    private class Parser(private val src: String) {
        private var pos = 0

        fun parseValue(): Any? {
            skipWs()
            if (pos >= src.length) return null
            return when (src[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> { expect("true"); true }
                'f' -> { expect("false"); false }
                'n' -> { expect("null"); null }
                else -> parseNumber()
            }
        }

        private fun parseObject(): Map<String, Any?> {
            pos++ // {
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (pos < src.length && src[pos] == '}') { pos++; return map }
            while (pos < src.length) {
                skipWs()
                val key = parseString()
                skipWs()
                if (pos < src.length && src[pos] == ':') pos++
                val value = parseValue()
                map[key] = value
                skipWs()
                when {
                    pos < src.length && src[pos] == ',' -> pos++
                    pos < src.length && src[pos] == '}' -> { pos++; break }
                    else -> break
                }
            }
            return map
        }

        private fun parseArray(): List<Any?> {
            pos++ // [
            val list = ArrayList<Any?>()
            skipWs()
            if (pos < src.length && src[pos] == ']') { pos++; return list }
            while (pos < src.length) {
                list.add(parseValue())
                skipWs()
                when {
                    pos < src.length && src[pos] == ',' -> pos++
                    pos < src.length && src[pos] == ']' -> { pos++; break }
                    else -> break
                }
            }
            return list
        }

        private fun parseString(): String {
            skipWs()
            if (pos >= src.length || src[pos] != '"') return ""
            pos++
            val sb = StringBuilder()
            while (pos < src.length) {
                val c = src[pos++]
                if (c == '"') break
                if (c == '\\' && pos < src.length) {
                    when (val e = src[pos++]) {
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        // 采集站 JSON 里的中文经常被写成 \uXXXX，不还原会让片名变成字面量
                        'u' -> {
                            val hex = if (pos + 4 <= src.length) src.substring(pos, pos + 4) else ""
                            val code = hex.toIntOrNull(16)
                            if (code != null) {
                                sb.append(code.toChar())
                                pos += 4
                            } else sb.append(e)
                        }
                        else -> sb.append(e)
                    }
                } else sb.append(c)
            }
            return sb.toString()
        }

        private fun parseNumber(): Any? {
            val start = pos
            while (pos < src.length && src[pos] in "-+0123456789.eE") pos++
            val token = src.substring(start, pos)
            return token.toIntOrNull() ?: token.toDoubleOrNull() ?: token
        }

        private fun expect(word: String) {
            if (src.startsWith(word, pos)) pos += word.length
        }

        private fun skipWs() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }
    }
}
