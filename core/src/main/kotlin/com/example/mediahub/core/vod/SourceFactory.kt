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
    ): AssembledSource {
        val flags = config.flags.ifEmpty { listOf("VIP") }
        val site = pickSite(config.sites)

        val spider: Spider = if (http != null && site != null) {
            JsonApiSpider(
                api = site.api,
                http = http,
                name = site.name,
                extraParams = parseExt(site.ext),
            )
        } else {
            MockSpider(siteNames = config.sites.map { it.name }, flags = flags)
        }

        val resolvers = buildResolvers(config.parses, http, flags.toSet(), sniffBridge)
        val dispatcher = ParseDispatcher(resolvers = resolvers, vipFlags = flags.toSet())

        return AssembledSource(spider, dispatcher, site, config.parses, flags)
    }

    /** 优先选 type=1（JSON API），其次任意带 api 的站点。 */
    private fun pickSite(sites: List<Site>): Site? =
        sites.firstOrNull { it.type == 1 && it.api.isNotBlank() }
            ?: sites.firstOrNull { it.api.isNotBlank() }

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
    fun isReal(source: AssembledSource): Boolean = source.spider is JsonApiSpider
}
