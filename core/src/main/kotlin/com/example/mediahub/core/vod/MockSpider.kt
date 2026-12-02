package com.example.mediahub.core.vod

import com.example.mediahub.core.model.Episode
import com.example.mediahub.core.model.PlayerContent
import com.example.mediahub.core.model.Vod
import com.example.mediahub.core.model.VodLine

/**
 * 内置 mock 爬虫：完全离线验证「片单 → 详情 → 选集 → 播放」链路。
 * 播放地址指向本地测试视频，不依赖外网与任何第三方站点。
 */
class MockSpider(
    private val siteNames: List<String> = DEFAULT_SITE_NAMES,
    private val flags: List<String> = DEFAULT_FLAGS,
) : Spider {

    override val name = "Mock 演示站"

    /** 演示源的分类 id 就用名字：它没有服务端，`categoryPage` 直接按名字筛内存列表。 */
    override val categories get() = catalog.map { VodCategory.ofName(it.category) }.distinct()

    private val localVideo = "android.resource://com.example.mediahub/raw/testclip"

    /** 按站点名生成片单：切换仓库后站点不同，片单随之变化，让多仓切换在 UI 上可见。 */
    private val catalog: List<Vod> = buildCatalog(siteNames)

    private val detailLines: Map<String, List<VodLine>> = buildDetailLines(catalog, flags)

    override fun homeContent(): List<Vod> = catalog

    override fun categoryContent(category: String): List<Vod> =
        catalog.filter { it.category == category }

    /**
     * 演示源的分类也走同一套分页协议，页大小刻意取小（2 条），
     * 这样离线状态下「加载更多」也能被真实点出来，不用非得连上网。
     */
    override fun categoryPage(category: VodCategory, page: Int): VodPage {
        val all = catalog.filter { it.category == category.name }
        val pageSize = DEMO_PAGE_SIZE
        val from = ((page - 1).coerceAtLeast(0)) * pageSize
        val items = all.drop(from).take(pageSize)
        val pageCount = if (all.isEmpty()) 0 else (all.size + pageSize - 1) / pageSize
        return VodPage(items = items, page = page, pageCount = pageCount, total = all.size)
    }

    override fun detailContent(id: String): VodDetail? {
        val vod = catalog.firstOrNull { it.id == id } ?: return null
        return VodDetail(vod, detailLines[id].orEmpty())
    }

    override fun searchContent(keyword: String): List<Vod> =
        catalog.filter { keyword in it.name || keyword in it.desc || keyword in it.category }

    /**
     * VIP 线路返回 parse=1 与一个「待解析」占位地址，模拟真实站点的加密/跳转流。
     * 普通线路返回直链。UI 层把 parse=1 的结果交给 ParseDispatcher 解析后才是真直链。
     */
    override fun playerContent(flag: String, url: String): PlayerContent {
        val isVip = flags.any { it in flag }
        return PlayerContent(
            url = if (isVip) "https://vip.example.com/parse?ep=$url" else localVideo,
            parse = if (isVip) 1 else 0,
            title = url,
        )
    }

    companion object {
        private val DEFAULT_SITE_NAMES = listOf("主站电影", "主站剧集", "主站纪录")
        private val DEFAULT_FLAGS = listOf("VIP")

        /** 演示源每页条数。取小是为了让「加载更多」在只有 4 条演示片单时也能点出来。 */
        private const val DEMO_PAGE_SIZE = 2

        /** 按站点名前缀生成片单，不同仓库呈现不同内容。 */
        private fun buildCatalog(siteNames: List<String>): List<Vod> {
            val prefix = siteNames.firstOrNull()?.take(2) ?: "主站"
            return listOf(
                Vod("m1", "$prefix · 花朵的一生", "电影", "一部关于花朵开放的纪录片", "2026"),
                Vod("m2", "$prefix · 城市夜色", "电影", "城市夜景延时摄影", "2025"),
                Vod("t1", "$prefix · 四季", "电视剧", "春夏秋冬四集连续剧", "2026"),
                Vod("d1", "$prefix · 微观世界", "纪录片", "显微镜下的世界", "2024"),
            )
        }

        private fun buildDetailLines(catalog: List<Vod>, flags: List<String>): Map<String, List<VodLine>> {
            val vipFlag = flags.firstOrNull() ?: "VIP"
            return catalog.associate { vod ->
                val base = when (vod.id) {
                    "t1" -> listOf(Episode("第1集", "e_t1_1"), Episode("第2集", "e_t1_2"))
                    "d1" -> listOf(Episode("上集", "e_d1_1"), Episode("下集", "e_d1_2"))
                    else -> listOf(Episode("正片", "e_${vod.id}"))
                }
                val lines = mutableListOf(VodLine("线路1", base))
                if (vod.id == "t1") {
                    lines.add(VodLine("${vipFlag}线路", base))
                }
                vod.id to lines
            }
        }
    }
}
