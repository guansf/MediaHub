package com.example.mediahub.core.vod

import com.example.mediahub.core.model.PlayerContent
import com.example.mediahub.core.model.Vod
import com.example.mediahub.core.model.VodLine

/**
 * 爬虫统一接口。对齐 TVBox 生态的 Spider 契约，但用 Kotlin 类型替代 JSON 字符串，
 * 后续接 QuickJS / JAR 爬虫时，适配器把脚本返回转成这套结构即可。
 */
interface Spider {
    val name: String

    /** 分类列表。必须带站点侧的 id —— 采集站的分类请求只认 type_id，按名字查一律返回空。 */
    val categories: List<VodCategory>

    fun homeContent(): List<Vod>

    /** 分类单页（按分类名，兼容老入口与只认名字的脚本）。 */
    fun categoryContent(category: String): List<Vod>

    /**
     * 分类分页。默认实现退化成「单页 + 到底」，真正能翻页的爬虫覆盖它。
     * 默认的 pageCount 取 page：`hasMore` 因此为 false，避免 UI 反复请求同一页。
     */
    fun categoryPage(category: VodCategory, page: Int): VodPage =
        VodPage(items = categoryContent(category.name), page = page, pageCount = page)

    /**
     * 去站点取分类表。可能要发一次请求（苹果CMS 的 class 只在 `ac=list` 里给），
     * 所以不能做成属性；取不到就返回空，UI 直接隐藏分类条，不摆一排点了必空的壳子。
     */
    fun loadCategories(): List<VodCategory> = categories

    fun detailContent(id: String): VodDetail?

    fun searchContent(keyword: String): List<Vod>

    fun playerContent(flag: String, url: String): PlayerContent
}

data class VodDetail(
    val vod: Vod,
    val lines: List<VodLine>,
)

/**
 * 分类。[id] 是站点侧的分类标识（苹果CMS 为 `type_id`），[name] 只用于展示。
 *
 * 这两个字段不能合并：真实站的分类请求按 id 走，实测公网站 `t=剧情片` 返回 0 条，
 * 而 `t=11` 返回 998 页 —— 用名字当参数的话，分类浏览看起来能用，其实永远是空的。
 */
data class VodCategory(
    val id: String,
    val name: String,
) {
    /** 站点没给 id 时用名字顶上：至少让只认名字的爬虫还能被调用。 */
    companion object {
        fun ofName(name: String): VodCategory = VodCategory(name, name)
    }
}

/**
 * 分类的一页结果。
 *
 * [pageCount] 为 0 表示站点没自报总页数，此时只能按「本页是否装满」推断还有没有下一页；
 * 猜错的代价只是多点一次「加载更多」拿到空页，比永远不显示这个按钮要好。
 */
data class VodPage(
    val items: List<Vod>,
    val page: Int = 1,
    val pageCount: Int = 0,
    val total: Int = 0,
) {
    val hasMore: Boolean
        get() = if (pageCount > 0) page < pageCount else items.size >= ASSUMED_PAGE_SIZE

    companion object {
        /** 采集站默认 limit=20；站点不报 pagecount 时用它判断「这页是不是装满」。 */
        const val ASSUMED_PAGE_SIZE = 20

        fun empty(page: Int = 1): VodPage = VodPage(emptyList(), page)
    }
}
