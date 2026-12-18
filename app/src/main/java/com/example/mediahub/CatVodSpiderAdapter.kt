package com.example.mediahub

import android.content.Context
import com.example.mediahub.core.dynamic.DynamicSpiderAbi
import com.github.catvod.crawler.Spider

/** 宿主垫片基类的全限定名。方法声明在它上面，就说明站点没有覆写、只是继承了空实现。 */
private const val SHIM_SPIDER_FQCN = "com.github.catvod.crawler.Spider"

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

    /**
     * 用反射判断这个站有没有实现详情和播放。
     *
     * 为什么不能靠「试一次」：没实现的站调用会立刻返回空串（基类默认实现），
     * 和「网络慢」从调用侧看不出区别；而装配阶段又不能为 47 个站各发一次真请求。
     * 类的覆写关系是静态的，看一眼就知道，代价为零。
     */
    override fun supportsVideo(): Boolean = overrides("detailContent") && overrides("playerContent")

    /** 类（含继承链）上是否覆写了某个 catvod 方法，还是落回宿主垫片的空实现。 */
    private fun overrides(name: String): Boolean = overrides(name, -1)

    /** 按方法名 + 参数个数判断：searchContent 有两个重载，只看名字会把两者混为一谈。 */
    private fun overrides(name: String, paramCount: Int): Boolean = runCatching {
        spider.javaClass.methods.any {
            it.name == name &&
                (paramCount < 0 || it.parameterCount == paramCount) &&
                it.declaringClass.name != SHIM_SPIDER_FQCN
        }
    }.getOrDefault(false)

    override fun home(): String {
        val plain = call("homeContent(filter=false)") { spider.homeContent(false) }
        // 只记长度和「list 是否有内容」：分类能出、片单是 0 时，这两项就能区分
        // 「站点只给了分类」和「解析失败」，不必把整段 JSON 打进日志。
        log("catvod home: len=${plain.length} hasItems=${hasItems(plain)}")
        // 有片单就直接用；只有分类（list 为空）说明推荐位在另一个入口
        if (hasItems(plain)) return plain

        val filtered = if (plain.isBlank()) {
            call("homeContent(filter=true)") { spider.homeContent(true) }
        } else {
            plain
        }
        if (hasItems(filtered)) return filtered

        // catvod 的真实行为：homeContent 给分类，homeVideoContent 给首页推荐。
        // 我们要的是「一个能出片单的 JSON」，所以这里把推荐列表并进分类 JSON。
        // 只合并不替换：丢了 class 就没有分类标签可点了。
        val extra = call("homeVideoContent()") { spider.homeVideoContent() }
        return mergeHome(filtered, extra)
    }

    /** JSON 里的 list 是否有内容。解析失败一律当「没有」，交给下一个入口。 */
    private fun hasItems(json: String): Boolean {
        if (json.isBlank()) return false
        return try {
            val list = org.json.JSONObject(json).optJSONArray("list")
            list != null && list.length() > 0
        } catch (t: Throwable) {
            false
        }
    }

    private fun mergeHome(base: String, extra: String): String {
        if (base.isBlank()) return extra
        if (extra.isBlank()) return base
        return try {
            val root = org.json.JSONObject(base)
            val list = org.json.JSONObject(extra).optJSONArray("list") ?: return base
            if (list.length() == 0) return base
            root.put("list", list)
            log("catvod home merged: ${list.length()} items from homeVideoContent")
            root.toString()
        } catch (t: Throwable) {
            base
        }
    }

    override fun category(tid: String, page: Int): String =
        call("categoryContent(tid=$tid,pg=$page)") {
            spider.categoryContent(tid, page.toString(), false, HashMap())
        }.also { body ->
            // 空分类页的响应很短，几乎就是站点自报的元信息；打印全文才能看出
            // 它到底是「不认这个 tid」还是「这一页确实没内容」
            if (body.length <= 400) log("catvod categoryContent body=$body")
        }

    override fun detail(id: String): String =
        call("detailContent(ids=[$id])") { spider.detailContent(listOf(id)) }

    override fun search(keyword: String): String {
        // 只调用 jar 真正实现的那一个重载，不再串行兜底。
        //
        // 以前是 quick=false → 带页码 pg=1 → quick=true 依次试，本意是兼容
        // 「只实现了某一个入口」的 jar。但这个 jar 两个重载都覆写了，而且
        // 每个入口都会真的发一次网络请求：第一下超时后还要再等后面两轮，
        // 单次搜索从 2 秒拖成 6 秒以上；用户等不及连点几次还会把源站打到限流。
        // 用反射静态判断覆写了哪个入口，一次搜索只发一次请求。
        return when {
            overrides("searchContent", 3) && !overrides("searchContent", 2) ->
                call("searchContent(pg=1)") { spider.searchContent(keyword, false, "1") }
            overrides("searchContent", 2) ->
                call("searchContent(quick=false)") { spider.searchContent(keyword, false) }
            else -> ""
        }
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
