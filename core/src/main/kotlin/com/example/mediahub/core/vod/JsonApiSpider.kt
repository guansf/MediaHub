package com.example.mediahub.core.vod

import java.net.URLEncoder

import com.example.mediahub.core.config.Json
import com.example.mediahub.core.model.PlayerContent
import com.example.mediahub.core.model.Vod
import com.example.mediahub.core.net.HttpGet
import com.example.mediahub.core.net.get
import com.example.mediahub.core.util.HtmlText

/**
 * 真实 JSON API 爬虫，对接 TVBox 生态最常见的采集站协议（type=1）。
 *
 * 接口契约（与 TVBoxOS SourceViewModel 一致）：
 * - 首页/分类：{api}?ac=videolist&t={type_id}&pg={page}
 * - 分类表：  {api}?ac=list（只有这个 ac 会带 class 数组）
 * - 搜索：    {api}?wd={keyword}&ac=detail
 * - 详情：    {api}?ac=detail&ids={id}
 * 返回 { "list": [ { vod_id, vod_name, vod_type, vod_pic, vod_content,
 *                    vod_year, vod_play_from, vod_play_url } ], ... }
 *
 * 分页元数据在顶层：`page` / `pagecount` / `limit` / `total`。缺了 pagecount 的站
 * 只能按「本页是否装满」推断，见 [VodPage.hasMore]。
 *
 * 网络层通过 HttpGet 注入，core 不依赖任何 HTTP 库，桌面端 / Android 共用同一套解析。
 */
class JsonApiSpider(
    private val api: String,
    private val http: HttpGet,
    override val name: String = "JSON API 站",
    /** 搜索接口用哪个 ac：采集站普遍用 detail，少数用 videolist。 */
    private val searchAc: String = "detail",
    /** 详情接口用哪个 ac：常见 detail，部分站用 videolist。 */
    private val detailAc: String = "detail",
    /** 额外查询参数（来自站点 ext），透传给每个请求。 */
    private val extraParams: Map<String, String> = emptyMap(),
) : Spider {

    /**
     * 分类表。注意 [VodCategory.id] 必须是站点的 type_id：
     * 采集站按 type_id 过滤，传分类名一律返回空列表。
     */
    @Volatile
    private var cachedCategories: List<VodCategory> = emptyList()

    override val categories: List<VodCategory> get() = cachedCategories

    @Volatile
    private var cachedHome: List<Vod>? = null

    override fun homeContent(): List<Vod> {
        cachedHome?.let { return it }
        val body = http.get(buildUrl("ac" to "videolist", "pg" to "1"))
        val list = parseList(body)
        cachedHome = list
        // 少数站的 videolist 也顺带返回 class，有就先用上，省掉一次 ac=list；
        // 没有（公网大多数）就等 loadCategories 去取，绝不拿片名当分类 id 硬造。
        if (cachedCategories.isEmpty()) cachedCategories = parseCategories(body)
        return list
    }

    /**
     * 苹果CMS 的分类表只在 `ac=list` 的响应里，`ac=videolist` 不带。
     *
     * 这一步是「分类浏览」能不能用的前提：没有 type_id 就只能按名字查，
     * 而按名字查在真实站上是必然返回空的（实测 `t=剧情片` → 0 条，`t=11` → 998 页）。
     */
    override fun loadCategories(): List<VodCategory> {
        if (cachedCategories.isNotEmpty()) return cachedCategories
        val body = try {
            http.get(buildUrl("ac" to "list", "pg" to "1"))
        } catch (_: Exception) {
            // 分类表拿不到不该让片单跟着失败：退到底下那条兜底，实在没有就返回空
            null
        }
        val parsed = body?.let { parseCategories(it) }.orEmpty()
        if (parsed.isNotEmpty()) {
            cachedCategories = parsed
            return cachedCategories
        }
        // 最后兜底：从已加载的片单里推分类。这条路拿不到 type_id，只能把名字当 id，
        // 对苹果CMS 这类站是必然查空的 —— 所以它是兜底，不是主路径（主路径是 ac=list）。
        cachedCategories = (cachedHome ?: emptyList())
            .map { it.category }
            .filter { it.isNotBlank() && it != "默认" }
            .distinct()
            .map(VodCategory::ofName)
        return cachedCategories
    }

    override fun categoryContent(category: String): List<Vod> {
        // 首页已缓存分类时直接用；否则回源按 t 参数取
        if (category.isBlank()) return homeContent()
        val body = http.get(buildUrl("ac" to "videolist", "t" to category, "pg" to "1"))
        val list = parseList(body)
        return list.ifEmpty { homeContent().filter { it.category == category } }
    }

    /**
     * 分类分页。第 1 页故意不做「按名字回筛首页」的兜底：
     * 分类请求打错（比如父分类没有直属内容）时，宁可如实显示「该分类暂无内容」，
     * 也不要拿首页里同名分类的零星几条去冒充这个分类的完整列表。
     */
    override fun categoryPage(category: VodCategory, page: Int): VodPage {
        val body = http.get(buildUrl("ac" to "videolist", "t" to category.id, "pg" to page.toString()))
        val root = Json.asObject(runCatching { Json.parse(body) }.getOrNull())
        return VodPage(
            items = parseList(body),
            page = page,
            pageCount = Json.int(root["pagecount"]),
            total = Json.int(root["total"]),
            pageSize = Json.int(root["limit"]),
        )
    }

    override fun detailContent(id: String): VodDetail? {
        val body = http.get(buildUrl("ac" to detailAc, "ids" to id))
        val obj = Json.asArray(Json.asObject(Json.parse(body))["list"]).firstOrNull()
            ?.let { Json.asObject(it) }
            ?: return null
        val vod = toVod(obj)
        val lines = PlayUrlParser.parseLines(
            Json.str(obj["vod_play_from"]),
            Json.str(obj["vod_play_url"]),
        )
        return VodDetail(vod, lines)
    }

    override fun searchContent(keyword: String): List<Vod> {
        val body = http.get(buildUrl("wd" to keyword, "ac" to searchAc))
        return parseList(body)
    }

    /**
     * 采集站的剧集地址通常已在 vod_play_url 里给出，这里直接透传。
     * 是否解析由 flag（VIP）和 parse 标记决定，交给 ParseDispatcher 统一处理。
     */
    override fun playerContent(flag: String, url: String): PlayerContent =
        PlayerContent(url = url, parse = 0, title = url)

    private fun parseList(body: String): List<Vod> =
        Json.asArray(Json.asObject(Json.parse(body))["list"])
            .map { Json.asObject(it) }
            .filter { Json.str(it["vod_id"]).isNotEmpty() || it["vod_id"] is Number }
            .map(::toVod)

    /**
     * 解析 `class` 数组为分类表。
     *
     * 两个刻意的处理：
     * 1. **只留叶子分类**。苹果CMS 的分类是父子树（电影片 pid=0 → 动作片/剧情片… pid=1），
     *    而父节点在多数站上查不出内容（实测 `t=1` 电影片 → 0 条）。留着它们等于给用户
     *    摆一排点了必空的分裂，所以把「被别的条目认作父节点」的 id 全部剔掉。
     * 2. **id 缺失就整条丢弃**。这里不能退化成用名字当 id —— 那正是分类浏览一直空着的病因。
     */
    private fun parseCategories(body: String): List<VodCategory> {
        val root = Json.asObject(runCatching { Json.parse(body) }.getOrNull())
        val raw = Json.asArray(root["class"]).mapNotNull { item ->
            val obj = Json.asObject(item)
            val name = Json.str(obj["type_name"]).trim()
            val id = when (val raw = obj["type_id"]) {
                is Number -> raw.toInt().toString()
                else -> Json.str(raw).trim()
            }.takeIf { it.isNotEmpty() && it != "0" }
            if (name.isEmpty() || id == null) null else Triple(id, name, Json.int(obj["type_pid"]))
        }
        if (raw.isEmpty()) return emptyList()
        val parentIds = raw.map { it.third }.filter { it != 0 }.map { it.toString() }.toSet()
        val leaves = raw.filter { it.first !in parentIds }
        // 站点没给 pid（全 0）时 parentIds 为空，leaves 就是全部，正好是想要的行为
        return leaves.map { VodCategory(it.first, it.second) }.distinctBy { it.id }
    }

    private fun toVod(obj: Map<String, Any?>): Vod {
        val id = when (val raw = obj["vod_id"]) {
            is Number -> raw.toString()
            else -> Json.str(raw)
        }
        // 采集站分类字段不统一：标准协议用 vod_type，多数真实站用 type_name，
        // 少数用 vod_class（逗号分隔多分类，取第一个）。
        val category = listOf("vod_type", "type_name", "vod_class")
            .map { Json.str(obj[it]) }
            .firstOrNull { it.isNotEmpty() }
            ?.substringBefore(",")
            ?.trim()
            ?.ifEmpty { "默认" }
            ?: "默认"
        return Vod(
            id = id,
            name = Json.str(obj["vod_name"]).ifEmpty { "(未命名)" },
            category = category,
            desc = cleanHtml(Json.str(obj["vod_content"])),
            year = Json.str(obj["vod_year"]),
            pic = Json.str(obj["vod_pic"]),
        )
    }

    /** 采集站简介通常是 HTML 片段（<p>&nbsp;...），归一成纯文本供 UI 直接展示。 */
    private fun cleanHtml(raw: String): String = HtmlText.clean(raw)

    private fun buildUrl(vararg params: Pair<String, String>): String {
        val all = (params.toList() + extraParams.toList())
        val query = all.joinToString("&") { (k, v) ->
            "$k=${URLEncoder.encode(v, "UTF-8")}"
        }
        val sep = if ("?" in api) "&" else "?"
        return "$api$sep$query"
    }
}
