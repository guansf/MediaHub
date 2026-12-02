package com.example.mediahub

import android.content.Context
import com.example.mediahub.core.dynamic.DynamicSpiderAbi
import com.github.catvod.crawler.Spider

/**
 * catvod 契约 → 本工程 ABI 的适配器。
 *
 * 有了它，TVBox 生态的 jar 不需要改一行代码就能被宿主当成普通动态爬虫使用：
 * jar 实现 `com.github.catvod.crawler.Spider`，宿主实现 `DynamicSpiderAbi`，
 * 中间这层负责三件事：
 *
 * 1. **签名弥合**：本工程是 `category(tid, page: Int)`，catvod 是
 *    `categoryContent(tid, pg: String, filter: Boolean, extend: HashMap)`——页码要转字符串、
 *    参数位要补齐。
 * 2. **补偿式调用**：真实的 jar 实现哪几个方法全看作者心情。只写 `homeVideoContent` 不写
 *    `homeContent` 的、只写带页码搜索的、只覆写一参 `init` 的，都有。这里按「主入口 → 备选入口」
 *    依次试，直到拿到非空结果，而不是取第一个方法的返回就完事。
 * 3. **异常隔离**：jar 抛出的 Throwable 一律在这里吃掉并记日志。catvod 自己也这么干
 *    （失败给空串），因为 jar 里普遍没有 try/catch。
 */
class CatVodSpiderAdapter(
    private val spider: Spider,
    private val context: Context,
    private val vipFlags: List<String> = emptyList(),
    private val log: (String) -> Unit = {},
) : DynamicSpiderAbi {

    override fun init(ext: String) {
        // 只调两参入口：垫片里两参默认转调一参，所以老 jar（只覆写 init(Context)）同样会被调起
        spider.init(context, ext)
        log("catvod shim init: context=${context.javaClass.name} ext=${ext.take(80)}")
    }

    override fun home(): String {
        val plain = call("homeContent(filter=false)") { spider.homeContent(false) }
        if (plain.isNotBlank()) return plain

        val filtered = call("homeContent(filter=true)") { spider.homeContent(true) }
        if (filtered.isNotBlank()) return filtered

        return call("homeVideoContent()") { spider.homeVideoContent() }
    }

    override fun category(tid: String, page: Int): String =
        call("categoryContent(tid=$tid,pg=$page)") {
            spider.categoryContent(tid, page.toString(), false, HashMap())
        }

    override fun detail(id: String): String =
        call("detailContent(ids=[$id])") { spider.detailContent(listOf(id)) }

    override fun search(keyword: String): String {
        val quick = call("searchContent(quick=false)") { spider.searchContent(keyword, false) }
        if (quick.isNotBlank()) return quick

        val paged = call("searchContent(pg=1)") { spider.searchContent(keyword, false, "1") }
        if (paged.isNotBlank()) return paged

        return call("searchContent(quick=true)") { spider.searchContent(keyword, true) }
    }

    override fun player(flag: String, url: String): String =
        call("playerContent(flag=$flag)") { spider.playerContent(flag, url, vipFlags) }

    private inline fun call(action: String, block: () -> String?): String = try {
        val text = block() ?: ""
        log("catvod $action -> ${text.length} chars")
        // 空结果的日志单独标出来：继续试下一个入口，还是就此降级，排查时这点很关键
        if (text.isBlank()) log("catvod $action returned empty, trying next entry")
        text
    } catch (e: Throwable) {
        log("catvod $action failed: ${e.javaClass.simpleName}: ${e.message}")
        ""
    }
}
