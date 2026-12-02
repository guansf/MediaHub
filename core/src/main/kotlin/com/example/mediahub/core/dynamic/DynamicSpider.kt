package com.example.mediahub.core.dynamic

import com.example.mediahub.core.model.PlayerContent
import com.example.mediahub.core.model.Vod
import com.example.mediahub.core.vod.Spider
import com.example.mediahub.core.vod.VodCategory
import com.example.mediahub.core.vod.VodDetail
import com.example.mediahub.core.vod.VodPage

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
        cachedCategories = declared.ifEmpty {
            list.map { VodCategory.ofName(it.category) }.filter { it.name.isNotBlank() }.distinct()
        }
        log("dynamic home: ${list.size} items, categories=${cachedCategories.map { it.name }}")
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
        val json = call("detail") { abi.detail(id) } ?: return null
        val detail = SpiderJsonMapper.toDetail(json)
        log("dynamic detail id=$id: lines=${detail?.lines?.size ?: 0}")
        return detail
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
