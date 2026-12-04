package com.example.mediahub.core.vod

import com.example.mediahub.core.config.Site
import com.example.mediahub.core.model.PlayerContent
import com.example.mediahub.core.model.Vod
import com.example.mediahub.core.net.HttpGet

/**
 * 多站点采集爬虫：按顺序试配置里的采集接口，第一个能出片单的就锁定。
 *
 * 为什么需要它：TVBox 生态的配置普遍挂十几个采集接口（小马 15 个、老刘备 15 个），
 * 而 `SourceFactory` 原先只取第一个。第一个站挂了（实测小马的「电影天堂」连接超时），
 * 整份配置就表现为「片单拉取失败」——用户看到的是 62 个站点的配置用不了，
 * 实际后面还有 14 个能用的。
 *
 * 三条约束：
 * 1. **只在没锁定前换站**。锁定后不再漂移：detail 的 id 是站点内标识，
 *    换站去查必然查不到，还会让片单和详情来自两个站。
 * 2. **失败过的站排到后面**。同一会话里不重复撞同一个超时，第二次刷新快得多。
 * 3. **全挂才抛错**，且错误里带每个站的原因，方便判断是配置问题还是网络问题。
 */
class MultiSiteSpider(
    private val sites: List<Site>,
    private val http: HttpGet,
    private val extraParams: (Site) -> Map<String, String> = { emptyMap() },
    private val log: (String) -> Unit = {},
) : Spider {

    private val lock = Any()

    @Volatile
    private var active: JsonApiSpider? = null

    @Volatile
    private var activeSite: Site? = null

    /** 本会话内失败过的站点 api，下次选站排到最后。 */
    private val doomed = mutableSetOf<String>()

    override val name: String
        get() = activeSite?.name ?: "多站（${sites.size}）"

    override val categories: List<VodCategory>
        get() = active?.categories.orEmpty()

    override fun homeContent(): List<Vod> {
        active?.let { return it.homeContent() }
        synchronized(lock) {
            active?.let { return it.homeContent() }
            val errors = mutableListOf<String>()
            // 先试没失败过的，再试失败过的：优先用「还没撞过墙」的站
            val ordered = sites.sortedBy { if (doomed.contains(it.api)) 1 else 0 }
            for (site in ordered) {
                val spider = JsonApiSpider(
                    api = site.api,
                    http = http,
                    name = site.name,
                    extraParams = extraParams(site),
                )
                val list = try {
                    spider.homeContent()
                } catch (e: Exception) {
                    doomed += site.api
                    errors += "${site.name}: ${e.javaClass.simpleName} ${e.message.orEmpty().take(60)}"
                    log("multi-site skip ${site.name}: ${e.message}")
                    continue
                }
                if (list.isEmpty()) {
                    // 能连通但没内容，也算不能用：片单空和白屏对用户没区别
                    doomed += site.api
                    errors += "${site.name}: 返回空片单"
                    continue
                }
                activeSite = site
                active = spider
                log("multi-site picked ${site.name} api=${site.api} tried=${errors.size + 1}")
                return list
            }
            throw IllegalStateException(
                "${sites.size} 个采集接口都拿不到片单：\n" + errors.joinToString("\n"),
            )
        }
    }

    override fun categoryContent(category: String): List<Vod> = current().categoryContent(category)

    override fun categoryPage(category: VodCategory, page: Int): VodPage =
        current().categoryPage(category, page)

    override fun loadCategories(): List<VodCategory> = current().loadCategories()

    override fun detailContent(id: String): VodDetail? = current().detailContent(id)

    override fun searchContent(keyword: String): List<Vod> = current().searchContent(keyword)

    override fun playerContent(flag: String, url: String): PlayerContent =
        current().playerContent(flag, url)

    /** 还没锁定就先跑一次 home：详情/搜索进来的调用方也得先有站。 */
    private fun current(): JsonApiSpider {
        active?.let { return it }
        homeContent()
        return active ?: throw IllegalStateException("没有可用的采集接口")
    }
}
