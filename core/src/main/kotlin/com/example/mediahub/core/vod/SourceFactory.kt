package com.example.mediahub.core.vod

import com.example.mediahub.core.config.AppConfig
import com.example.mediahub.core.config.Site
import com.example.mediahub.core.model.Vod
import com.example.mediahub.core.net.HttpGet
import com.example.mediahub.core.parse.JsonApiParseResolver
import com.example.mediahub.core.parse.MockParseResolver
import com.example.mediahub.core.parse.ParseDispatcher
import com.example.mediahub.core.parse.ParseResolver
import com.example.mediahub.core.parse.SharePageParseResolver
import com.example.mediahub.core.parse.SniffBridge
import com.example.mediahub.core.parse.WebViewSniffResolver

/**
 * 源装配：把远程配置（sites / parses / flags）组装成可运行的爬虫 + 解析调度器。
 * 这是「配置层 → 业务层」的接缝，Android 与桌面端共用，切线路时整包重建。
 */
data class AssembledSource(
    val spider: Spider,
    val dispatcher: ParseDispatcher,
    val site: Site?,
    val parseEndpoints: List<String>,
    val vipFlags: List<String>,
)

object SourceFactory {

    /**
     * @param http 真实网络。演示模式传 null，回退到纯离线 MockSpider + MockParseResolver。
     * @param sniffBridge WebView 嗅探桥。平台层实现并传入；演示/单测传 null 则不注册嗅探器。
     */
    fun assemble(
        config: AppConfig,
        http: HttpGet? = null,
        sniffBridge: SniffBridge? = null,
        log: (String) -> Unit = {},
    ): AssembledSource {
        val flags = config.flags.ifEmpty { listOf("VIP") }
        val site = pickSite(config.sites)
        // 配了多个采集接口就用多站爬虫：第一个挂了自动换下一个。
        // 按 type=1 优先排：type=0 是早期 XML 接口，实测大多已停，不该占第一顺位。
        // 单个接口时保持 JsonApiSpider，少一层间接，日志也更直白。
        val collectSites = config.sites.filter { isDirectApi(it) }.sortedBy { if (it.type == 1) 0 else 1 }

        val spider: Spider = when {
            http == null -> MockSpider(siteNames = config.sites.map { it.name }, flags = flags)
            collectSites.size > 1 -> MultiSiteSpider(
                sites = collectSites,
                http = http,
                extraParams = { parseExt(it.ext) },
                log = log,
            )
            site != null -> JsonApiSpider(
                api = site.api,
                http = http,
                name = site.name,
                extraParams = parseExt(site.ext),
            )
            else -> MockSpider(siteNames = config.sites.map { it.name }, flags = flags)
        }

        val resolvers = buildResolvers(config.parses, http, flags.toSet(), sniffBridge)
        val dispatcher = ParseDispatcher(resolvers = resolvers, vipFlags = flags.toSet())

        return AssembledSource(spider, dispatcher, site, config.parses, flags)
    }

    /**
     * 优先选 type=1（JSON API），其次任意能直连的采集接口。
     *
     * 判据必须是「api 是 http(s) 地址」，不能只看非空：TVBox 生态里 `csp_Xxx`
     * 和 `xxx.js` 也写在 api 字段里，它们靠 spider jar / JS 引擎执行，不是可请求的
     * 接口地址。旧实现把 `csp_DouDouGuard` 当 URL 塞进 [JsonApiSpider]，真机表现
     * 就是片单报 `bad url: csp_DouDouGuard?ac=videolist&pg=1`。
     */
    private fun pickSite(sites: List<Site>): Site? =
        sites.firstOrNull { it.type == 1 && isDirectApi(it) }
            ?: sites.firstOrNull { isDirectApi(it) }

    /**
     * api 是可直接 HTTP 请求的采集接口地址（苹果CMS 那种 `.../api.php/provide/vod`）。
     *
     * 两道排除，都是真机上踩出来的：
     * 1. `csp_Xxx` 根本不是 URL，是 spider jar 里的类名；
     * 2. drpy 站点也把脚本地址写在 api 里（`https://.../drpy2.min.js`），它确实是
     *    合法 http 地址，但请求回来是 JS 源码，JSON 解析必然失败。
     */
    private fun isDirectApi(site: Site): Boolean {
        val api = site.api.trim()
        if (!api.startsWith("http://", ignoreCase = true) &&
            !api.startsWith("https://", ignoreCase = true)
        ) return false
        return !isScriptFile(api)
    }

    /** 地址路径部分，去掉 query / hash，用来判断扩展名。 */
    private fun apiPath(api: String): String =
        api.trim().substringBefore('?').substringBefore('#').lowercase()

    /** 指向脚本文件的地址：`*.js` / `*.mjs`，或路径里带 drpy 引擎。 */
    private fun isScriptFile(api: String): Boolean {
        val path = apiPath(api)
        return path.endsWith(".js") || path.endsWith(".mjs") || path.contains("drpy")
    }

    /** 站点能力统计：本 App 点播只认 type=1 的 HTTP 采集接口。 */
    data class SiteCapability(
        /** 配置里站点总数。 */
        val total: Int,
        /** 能直接用的采集接口数量。 */
        val collect: Int,
        /** 依赖 spider jar 的脚本爬虫（`csp_*`）。 */
        val jar: Int,
        /** 依赖外部 JS 引擎的站点（`drpy`、`*.js`）。 */
        val script: Int,
        /** 认不出的其它写法。 */
        val other: Int,
    ) {
        val usable: Boolean get() = collect > 0
    }

    fun inspect(config: AppConfig): SiteCapability {
        var collect = 0
        var jar = 0
        var script = 0
        var other = 0
        for (site in config.sites) {
            val api = site.api.trim()
            when {
                isDirectApi(site) -> collect++
                api.startsWith("csp_", ignoreCase = true) -> jar++
                isScriptFile(api) -> script++
                else -> other++
            }
        }
        return SiteCapability(config.sites.size, collect, jar, script, other)
    }

    /**
     * 配置一个能用的站点都没有时，给用户看的原因。
     *
     * 说得越具体越好懂：告诉他有几个站、为什么用不了、下一步该换什么。
     * 绝不退回演示源假装成功——那会让人以为在看真实片单。
     */
    fun explainUnsupported(config: AppConfig): String {
        val cap = inspect(config)
        if (cap.total == 0) return "配置里没有任何站点，换个配置地址试试"
        val reasons = buildList {
            if (cap.jar > 0) add("${cap.jar} 个脚本爬虫（需要配套 spider jar）")
            if (cap.script > 0) add("${cap.script} 个 JS 站点（需要内置 JS 引擎）")
            if (cap.other > 0) add("${cap.other} 个未知类型")
        }.joinToString("、")
        return "这份配置的 ${cap.total} 个站点都不支持：$reasons。" +
            "本 App 点播只接采集接口（type=1），换一份含采集接口的配置即可"
    }

    /** ext 支持两类写法：a=1&b=2，或独立 url。后者跳过，避免污染查询串。 */
    private fun parseExt(ext: String): Map<String, String> {
        if (ext.isBlank() || ext.startsWith("http")) return emptyMap()
        return ext.split("&").mapNotNull { pair ->
            val kv = pair.split("=", limit = 2)
            if (kv.size == 2 && kv[0].isNotBlank()) kv[0].trim() to kv[1].trim() else null
        }.toMap()
    }

    private fun buildResolvers(
        endpoints: List<String>,
        http: HttpGet?,
        flags: Set<String>,
        sniffBridge: SniffBridge? = null,
    ): List<ParseResolver> {
        // 分享页解析器排在 JSON API 之前：真实采集站的分享页地址（/share/<hash>）
        // 若先送到 parse 接口，本地 mock 会返回一个不相干的测试地址，把真正嵌在
        // 页面 HTML 里的 m3u8 挡掉。它的 canHandle 只认页面形态，不会抢直链。
        val sharePage = if (http != null) listOf(SharePageParseResolver(http, vipFlags = flags)) else emptyList()
        val real = if (http != null) {
            endpoints.filter { it.isNotBlank() }.map { endpoint ->
                JsonApiParseResolver(endpointTemplate = endpoint, http = http, vipFlags = flags)
            }
        } else emptyList()
        // WebView 嗅探作为更重的兜底：接口和分享页源码都抠不出时才启 WebView。
        val sniff = if (sniffBridge != null) listOf(WebViewSniffResolver(sniffBridge, vipFlags = flags)) else emptyList()
        // 始终保留 mock 兜底：真实解析接口全挂时仍能走通链路，避免 UI 崩在无人接手
        return sharePage + real + sniff + listOf(MockParseResolver())
    }

    /** 供 UI 展示：当前源是真实站还是演示站。 */
    /**
     * 供 UI 展示：当前源是真实站还是演示站。
     *
     * 判据是「不是 MockSpider」，而不是「是某几种已知的真实爬虫」：真实爬虫
     * 有三种形态（JSON 采集接口、多站采集、动态 jar/csp），以后还会有第四种。
     * 挨个 `is` 判断的结果就是漏一种 —— csp 装配成功后标题还写着「演示源」，
     * 片单却已经在正常出，用户看到的是自相矛盾的界面。
     */
    fun isReal(source: AssembledSource): Boolean = source.spider !is MockSpider
}
