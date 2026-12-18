package com.example.mediahub.core.dynamic

import com.example.mediahub.core.model.PlayerContent
import com.example.mediahub.core.model.Vod
import com.example.mediahub.core.vod.Spider
import com.example.mediahub.core.vod.VodCategory
import com.example.mediahub.core.vod.VodDetail
import com.example.mediahub.core.vod.VodPage

/** TVBox 生态里「只能靠搜索定位」的伪 id 前缀，格式 `msearch:###名称###海报`。 */
private const val MSEARCH_PREFIX = "msearch:"

/**
 * 动态爬虫的 Spider 实现：把 ABI 的 JSON 返回转成领域模型，并兜住脚本的各种失败。
 *
 * 容错原则：脚本是外来的、不可信的，任何异常都不能穿透到 UI。
 * - 首页/分类/搜索失败 → 空列表（页面显示「暂无内容」，不是崩溃）
 * - 详情失败 → null（停留在列表页）
 * - 播放失败 → 退回直链（至少给用户一次自己试的机会）
 */
class DynamicSpider(
    private val abi: DynamicSpiderAbi,
    override val name: String,
    private val log: (String) -> Unit = {},
) : Spider {

    private var cachedCategories: List<VodCategory> = emptyList()
    private var closed = false

    override val categories: List<VodCategory> get() = cachedCategories

    override fun homeContent(): List<Vod> {
        val json = call("home") { abi.home() } ?: return emptyList()
        val list = SpiderJsonMapper.toVods(json)
        // 很多采集站的 videolist 响应压根没有 class 字段，
        // 这时按片单里的分类去重，UI 仍有分类可切，而不是空列表
        val declared = SpiderJsonMapper.toCategories(json)
        // 取不到分类时保留上一次的分类表：脚本偶尔返回空响应（超时/偶发失败），
        // 此时把 cachedCategories 清空，会让分类条整条消失，
        // 用户看到的就是「切了个分类，其它分类全不见了」。
        val parsed = declared.ifEmpty {
            list.map { VodCategory.ofName(it.category) }.filter { it.name.isNotBlank() }.distinct()
        }
        if (parsed.isNotEmpty()) cachedCategories = parsed
        log("dynamic home: ${list.size} items, categories=${cachedCategories.map { it.name }}")
        // 分类 id 从哪来的，决定 categoryContent(tid) 能不能查到东西：
        // 站点自报 class 时 id 是它自己的 type_id；没有 class 就只好拿片单的分类名当 id，
        // 而多数站点的 categoryContent 并不认中文名 —— 点进去必然空。
        log(
            if (declared.isEmpty()) {
                "dynamic home: no class field, category ids are list names -> ${cachedCategories.map { it.id }}"
            } else {
                "dynamic home: declared class ids=${cachedCategories.map { "${it.id}|${it.name}" }}"
            },
        )
        // 分类 id 的类型（数字还是中文）是排查「分类全空」的关键，留一小段原文备查
        val classAt = json.indexOf("\"class\"")
        if (classAt >= 0) {
            log("dynamic home class raw=" + json.substring(classAt, minOf(json.length, classAt + 240)))
        }
        // 首页推荐位为空时落到第一个分类。
        // 典型场景是豆瓣榜单类站点（饭太硬的 DouDou）：它返回的 list 只有 vod_name / vod_pic /
        // vod_remarks，**没有 vod_id** —— 这种条目点了也没有详情可查，被 toVods 过滤掉是对的。
        // 但不该让用户一进点播页就看到「片单 0 条」，分类里明明有内容。
        if (list.isEmpty() && cachedCategories.isNotEmpty()) {
            val first = cachedCategories.first()
            log("dynamic home empty, fallback to category=${first.name}")
            return categoryContent(first.id)
        }
        return list
    }

    override fun categoryContent(category: String): List<Vod> {
        if (category.isBlank()) return homeContent()
        val json = call("category") { abi.category(category, 1) } ?: return emptyList()
        val list = SpiderJsonMapper.toVods(json)
        log("dynamic category=$category: ${list.size} items")
        return list
    }

    override fun categoryPage(category: VodCategory, page: Int): VodPage {
        val json = call("category") { abi.category(category.id, page) } ?: return VodPage.empty(page)
        val pageResult = SpiderJsonMapper.toPage(json, page)
        log(
            "dynamic category=${category.name} tid=${category.id} page=$page: " +
                "${pageResult.items.size} items pagecount=${pageResult.pageCount} total=${pageResult.total}",
        )
        return pageResult
    }

    override fun detailContent(id: String): VodDetail? {
        // TVBox 的「搜索式条目」约定：id 形如 `msearch:###名称###海报`。
        // 这类条目来自站点自己的榜单/推荐，没有真实 vod_id —— 客户端必须先按名称搜一次，
        // 拿到真实 id 再查详情。直接把伪 id 丢给 detailContent，站点不认，返回空串
        // （实测一次网络请求都不会发），表现就是「点进去什么也没有」。
        val realId = if (id.startsWith(MSEARCH_PREFIX)) resolveSearchId(id) ?: return null else id
        val json = call("detail") { abi.detail(realId) } ?: return null
        val detail = SpiderJsonMapper.toDetail(json)
        log("dynamic detail id=$realId: lines=${detail?.lines?.size ?: 0}")
        return detail
    }

    /** `msearch:###名称###海报` → 名称。格式不规范时退化成「去掉前缀整段当名称」。 */
    private fun searchKeyOf(raw: String): String? {
        val parts = raw.removePrefix(MSEARCH_PREFIX).split("###")
        val name = if (parts.size >= 2) parts[1] else parts.firstOrNull()
        return name?.trim()?.takeIf { it.isNotBlank() }
    }

    /** 按名称搜一次，取最像的那条的真实 id。 */
    private fun resolveSearchId(raw: String): String? {
        val key = searchKeyOf(raw) ?: return null
        val json = call("search") { abi.search(key) } ?: return null
        val hits = SpiderJsonMapper.toVods(json)
        log("dynamic msearch key=$key hits=${hits.size}")
        if (hits.isEmpty()) return null
        // 优先同名：搜索结果里常混着同名不同季/不同版本，取第一条会张冠李戴
        return (hits.firstOrNull { it.name == key }
            ?: hits.firstOrNull { it.name.contains(key) || key.contains(it.name) }
            ?: hits.first()).id
    }

    override fun searchContent(keyword: String): List<Vod> {
        val json = call("search") { abi.search(keyword) } ?: return emptyList()
        val list = SpiderJsonMapper.toVods(json)
        log("dynamic search keyword=$keyword: ${list.size} items")
        return list
    }

    override fun playerContent(flag: String, url: String): PlayerContent {
        val json = call("player") { abi.player(flag, url) }
        val content = json?.let { SpiderJsonMapper.toPlayer(it) }
            ?: return PlayerContent(url = url, parse = 0, title = url).also {
                log("dynamic player fallback to direct url=$url")
            }
        log("dynamic player flag=$flag parse=${content.parse} url=${content.url}")
        return content
    }

    /** 释放脚本侧资源（JS 引擎线程、JAR 里的连接池）。切源时必须调。 */
    fun close() {
        if (closed) return
        closed = true
        runCatching {
            (abi as? AutoCloseable)?.close()
        }
    }

    private inline fun call(action: String, block: () -> String): String? {
        if (closed) return null
        return try {
            block()
        } catch (e: Throwable) {
            // 脚本抛出的任何异常都不该让 App 崩：只记一条带动作名的日志
            log("dynamic $action failed: ${e::class.simpleName}: ${e.message}")
            null
        }
    }
}
