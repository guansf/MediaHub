package com.example.mediahub.core.dynamic

import com.example.mediahub.core.config.Json
import com.example.mediahub.core.model.PlayerContent
import com.example.mediahub.core.model.Vod
import com.example.mediahub.core.util.HtmlText
import com.example.mediahub.core.vod.PlayUrlParser
import com.example.mediahub.core.vod.VodCategory
import com.example.mediahub.core.vod.VodDetail
import com.example.mediahub.core.vod.VodPage

/**
 * 脚本返回 JSON → 领域模型。JAR 与 JS 共用一份，字段容错规则也只维护一份。
 *
 * 字段宽容顺序按真实采集站的分布定：标准协议用 vod_type，多数站用 type_name，
 * 少数把多个分类塞进 vod_class（逗号分隔，取第一个）。
 */
object SpiderJsonMapper {

    fun toVods(json: String): List<Vod> {
        val root = safeParse(json) ?: return emptyList()
        return Json.asArray(Json.asObject(root)["list"])
            .map { Json.asObject(it) }
            .filter { hasId(it) }
            .map(::toVod)
    }

    /** 首页的分类列表：`{"class":[{"type_id":"1","type_name":"电影"}]}`，也接受纯字符串数组。 */
    fun toCategories(json: String): List<VodCategory> {
        val root = safeParse(json) ?: return emptyList()
        val arr = Json.asArray(Json.asObject(root)["class"])
        return arr.mapNotNull { item ->
            when (item) {
                is String -> item.takeIf { it.isNotBlank() }?.let(VodCategory::ofName)
                is Map<*, *> -> {
                    val obj = Json.asObject(item)
                    // type_id 的 JSON 类型全看站点心情：加引号是字符串，不加就是数字。
                    // 只认字符串会让数字 id 退化成 type_name，于是分类请求带着中文 tid 出去，
                    // 站点查不到东西 —— 表现就是「分类点进去全空，首页片单却正常」。
                    val rawId = textOf(obj["type_id"])
                    val name = Json.str(obj["type_name"]).ifEmpty { rawId }
                    if (name.isBlank()) return@mapNotNull null
                    VodCategory(rawId.ifEmpty { name }, name)
                }
                else -> null
            }
        }.distinctBy { it.id }
    }

    /** 字符串、数字、布尔都取成文本；其余（对象、数组、null）为空。 */
    private fun textOf(value: Any?): String = when (value) {
        is String -> value.trim()
        is Number -> value.toLong().toString()
        is Boolean -> value.toString()
        else -> ""
    }

    /**
     * 分类分页：把脚本返回的 `{list, pagecount, total}` 转成 [VodPage]。
     *
     * 页码用调用方传进来的 [page] 而不是响应里的 `page` —— 有些脚本不回显页码，
     * 以响应为准会让「第 2 页」被记成「第 1 页」，翻页状态跟着错乱。
     */
    fun toPage(json: String, page: Int): VodPage {
        val root = safeParse(json) ?: return VodPage.empty(page)
        val obj = Json.asObject(root)
        return VodPage(
            items = toVods(json),
            page = page,
            pageCount = Json.int(obj["pagecount"]),
            total = Json.int(obj["total"]),
            // limit 是站点自己声明的页大小（见过 90 的），拿它判断「这页有没有装满」比默认 20 准
            pageSize = Json.int(obj["limit"]),
        )
    }

    fun toDetail(json: String): VodDetail? {
        val root = safeParse(json) ?: return null
        val obj = Json.asArray(Json.asObject(root)["list"])
            .firstOrNull()
            ?.let { Json.asObject(it) }
            ?: return null
        val lines = PlayUrlParser.parseLines(
            Json.str(obj["vod_play_from"]),
            Json.str(obj["vod_play_url"]),
        )
        return VodDetail(toVod(obj), lines)
    }

    fun toPlayer(json: String): PlayerContent? {
        val root = safeParse(json) ?: return null
        val obj = Json.asObject(root)
        val url = Json.str(obj["url"])
        if (url.isBlank()) return null
        // headers 有两种写法：`headers` 对象，或 TVBox 旧版的 `header` 字符串
        val fromObject = Json.asObject(obj["headers"]).entries
            .mapNotNull { (k, v) -> (v as? String)?.let { k to it } }
            .toMap()
        val fromString = Json.str(obj["header"])
            .split('&', ';')
            .mapNotNull { pair ->
                val kv = pair.split('=', limit = 2)
                if (kv.size == 2 && kv[0].isNotBlank()) kv[0].trim() to kv[1].trim() else null
            }
            .toMap()
        return PlayerContent(
            url = url,
            parse = Json.int(obj["parse"]),
            headers = fromObject.ifEmpty { fromString },
            title = Json.str(obj["title"]),
        )
    }

    fun toVod(obj: Map<String, Any?>): Vod = Vod(
        id = rawId(obj),
        name = Json.str(obj["vod_name"]).ifEmpty { "(未命名)" },
        category = category(obj),
        desc = HtmlText.clean(Json.str(obj["vod_content"])),
        year = Json.str(obj["vod_year"]),
        pic = Json.str(obj["vod_pic"]).ifEmpty { Json.str(obj["vod_pic_thumb"]) },
    )

    private fun hasId(obj: Map<String, Any?>): Boolean =
        obj["vod_id"] is Number || Json.str(obj["vod_id"]).isNotEmpty()

    private fun rawId(obj: Map<String, Any?>): String = when (val raw = obj["vod_id"]) {
        is Number -> raw.toString()
        else -> Json.str(raw)
    }

    private fun category(obj: Map<String, Any?>): String =
        listOf("vod_type", "type_name", "vod_class")
            .map { Json.str(obj[it]) }
            .firstOrNull { it.isNotEmpty() }
            ?.substringBefore(",")
            ?.trim()
            ?.ifEmpty { "默认" }
            ?: "默认"

    private fun safeParse(json: String): Any? {
        if (json.isBlank()) return null
        // 脚本经常在 JSON 前后拼日志或多余空白，切到最外层括号再解析
        val start = json.indexOfFirst { it == '{' || it == '[' }
        if (start < 0) return null
        val end = json.lastIndexOfAny(charArrayOf('}', ']'))
        if (end <= start) return null
        return runCatching { Json.parse(json.substring(start, end + 1)) }.getOrNull()
    }
}
