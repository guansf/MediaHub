package com.example.mediahub.core.shim

import com.example.mediahub.core.config.Json

/**
 * gson 垫片的纯逻辑层。
 *
 * 真实 TVBox 爬虫用 gson 的方式高度集中在「parseString → getAsJsonObject →
 * getAsJsonArray → getAsString/getAsInt」，以及 `fromJson(json, Map.class)`。
 * 所以这里只做一棵 Map/List 树，不碰 POJO 反射 —— 后者要连 TypeToken、
 * @SerializedName、泛型擦除一起实现，成本远超收益，而且真实爬虫几乎不用。
 *
 * 刻意不依赖 Android：core 是 JVM 模块，这一层能被单测直接覆盖。
 */
object GsonTree {

    @JvmStatic
    fun parse(text: String): Any? = Json.parse(text)

    @JvmStatic
    fun asMap(value: Any?): Map<String, Any?> = Json.asObject(value)

    @JvmStatic
    fun asList(value: Any?): List<Any?> = Json.asArray(value)

    @JvmStatic
    fun get(value: Any?, key: String): Any? = (value as? Map<*, *>)?.get(key)

    @JvmStatic
    fun at(value: Any?, index: Int): Any? = (value as? List<*>)?.getOrNull(index)

    @JvmStatic
    fun has(value: Any?, key: String): Boolean = (value as? Map<*, *>)?.containsKey(key) == true

    @JvmStatic
    fun string(value: Any?): String = when (value) {
        is String -> value
        is Number -> value.toString()
        is Boolean -> value.toString()
        else -> ""
    }

    @JvmStatic
    fun int(value: Any?): Int = when (value) {
        is Number -> value.toInt()
        is String -> value.toIntOrNull() ?: 0
        else -> 0
    }

    /** Java 侧别名：int / long 是 Java 保留字，Java 源码里无法写 `GsonTree.int(x)`。 */
    @JvmStatic
    fun asInt(value: Any?): Int = int(value)

    @JvmStatic
    fun asLong(value: Any?): Long = long(value)

    @JvmStatic
    fun long(value: Any?): Long = when (value) {
        is Number -> value.toLong()
        is String -> value.toLongOrNull() ?: 0L
        else -> 0L
    }

    @JvmStatic
    fun bool(value: Any?): Boolean = when (value) {
        is Boolean -> value
        is Number -> value.toInt() != 0
        is String -> value.equals("true", ignoreCase = true) || value == "1"
        else -> false
    }

    @JvmStatic
    fun isNull(value: Any?): Boolean = value == null

    /** 把 Map/List/基本类型写回 JSON。数字不加引号，null 写 null。 */
    @JvmStatic
    fun serialize(value: Any?): String = buildString { write(value, this) }

    private fun write(value: Any?, out: StringBuilder) {
        when (value) {
            null -> out.append("null")
            is String -> quote(value, out)
            is Boolean, is Number -> out.append(value.toString())
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((k, v) in value) {
                    if (!first) out.append(',')
                    first = false
                    quote(k?.toString().orEmpty(), out)
                    out.append(':')
                    write(v, out)
                }
                out.append('}')
            }
            is Iterable<*> -> {
                out.append('[')
                var first = true
                for (v in value) {
                    if (!first) out.append(',')
                    first = false
                    write(v, out)
                }
                out.append(']')
            }
            else -> quote(value.toString(), out)
        }
    }

    private fun quote(text: String, out: StringBuilder) {
        out.append('"')
        for (c in text) when (c) {
            '"' -> out.append("\\\"")
            '\\' -> out.append("\\\\")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            '\t' -> out.append("\\t")
            '\b' -> out.append("\\b")
            '\u000c' -> out.append("\\f")
            else -> if (c < ' ') {
                out.append("\\u")
                out.append(c.code.toString(16).padStart(4, '0'))
            } else out.append(c)
        }
        out.append('"')
    }
}
