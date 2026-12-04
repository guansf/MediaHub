package com.example.mediahub.core

import com.example.mediahub.core.dynamic.DynamicSpider
import com.example.mediahub.core.dynamic.DynamicSpiderAbi
import com.example.mediahub.core.net.HttpGet
import com.example.mediahub.core.vod.JsonApiSpider
import com.example.mediahub.core.vod.MockSpider
import com.example.mediahub.core.vod.VodCategory
import com.example.mediahub.core.vod.VodPage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 分类浏览 + 分页的单测。
 *
 * 这一层的核心不是「翻页能不能翻」，而是**分类 id 到底传了什么**：
 * 真实采集站只认 `type_id`，把分类名当 `t` 传一律返回空列表 ——
 * 这种错误不抛异常、不报错，界面只是安静地空着，所以在单测里把 URL 钉死。
 */
private class PagedHttp(private val handler: (String) -> String) : HttpGet {
    val calls = mutableListOf<String>()
    override fun get(url: String, headers: Map<String, String>): String {
        calls += url
        return handler(url)
    }
}

class CategoryPagingTest {

    private val api = "https://api.example.com/vod"

    /** 苹果CMS 的 class 是父子树；父分类（电影片/连续剧）在多数站上查不出内容。 */
    private val classJson = """
        {"code":1,"page":1,"pagecount":1,"total":5,
         "class":[
           {"type_id":1,"type_pid":0,"type_name":"电影片"},
           {"type_id":6,"type_pid":1,"type_name":"动作片"},
           {"type_id":11,"type_pid":1,"type_name":"剧情片"},
           {"type_id":2,"type_pid":0,"type_name":"连续剧"},
           {"type_id":13,"type_pid":2,"type_name":"国产剧"}
         ],
         "list":[{"vod_id":9,"vod_name":"某片","type_name":"动作片"}]}
    """.trimIndent()

    private fun pageJson(count: Int, page: Int = 1, pageCount: Int = 0, total: Int = 0): String {
        val items = (1..count).joinToString(",") { i ->
            """{"vod_id":$i,"vod_name":"片$i","type_name":"剧情片"}"""
        }
        val extra = if (pageCount > 0) ""","pagecount":$pageCount,"total":$total,"page":$page""" else ""
        return """{"code":1,"list":[$items]$extra}"""
    }

    @Test
    fun `分类表取自 ac=list 并剔除查不出内容的父分类`() {
        val http = PagedHttp { classJson }
        val spider = JsonApiSpider(api, http)

        val cats = spider.loadCategories()

        assertEquals(
            listOf(VodCategory("6", "动作片"), VodCategory("11", "剧情片"), VodCategory("13", "国产剧")),
            cats,
            "父分类（有子节点）必须剔除，否则分类条上会出现点了必定空的格子",
        )
        assertTrue("ac=list" in http.calls.first(), "class 只在 ac=list 的响应里")
        assertEquals(cats, spider.categories, "取过一次之后要缓存，不能每帧都发请求")
    }

    @Test
    fun `分类翻页按 type_id 与 pg 请求并解析 pagecount`() {
        val http = PagedHttp { pageJson(20, page = 3, pageCount = 998, total = 19954) }
        val spider = JsonApiSpider(api, http)

        val page = spider.categoryPage(VodCategory("11", "剧情片"), 3)

        val url = http.calls.single()
        assertTrue("t=11" in url, "必须传 type_id，传分类名真实站一律返回空: $url")
        assertTrue("pg=3" in url, "页码要带上去: $url")
        assertTrue("ac=videolist" in url)
        assertEquals(20, page.items.size)
        assertEquals(998, page.pageCount)
        assertEquals(19954, page.total)
        assertEquals(3, page.page)
        assertTrue(page.hasMore)
    }

    @Test
    fun `站点不报 pagecount 时按每页是否装满推断还有没有下一页`() {
        val full = JsonApiSpider(api, PagedHttp { pageJson(20) }).categoryPage(VodCategory("6", "动作片"), 1)
        assertTrue(full.hasMore, "装满一页就当还有下一页，猜错的代价只是多点一次拿到空页")

        val partial = JsonApiSpider(api, PagedHttp { pageJson(7) }).categoryPage(VodCategory("6", "动作片"), 1)
        assertFalse(partial.hasMore, "没装满说明到底了")
    }

    @Test
    fun `最后一页与空页都不再显示加载更多`() {
        assertFalse(VodPage(emptyList(), page = 3, pageCount = 3).hasMore, "page 等于 pageCount 是最后一页")
        assertTrue(VodPage(emptyList(), page = 2, pageCount = 3).hasMore)
        assertFalse(VodPage(emptyList(), page = 2).hasMore, "空页永远视为到底，否则会无限请求")
        assertFalse(VodPage(List(20) { com.example.mediahub.core.model.Vod("$it", "n$it", "c") }, 1, 1).hasMore)
    }

    @Test
    fun `分类表取不到时不影响片单`() {
        val http = PagedHttp { url ->
            if ("ac=list" in url) throw IllegalStateException("该站不支持 ac=list") else pageJson(2)
        }
        val spider = JsonApiSpider(api, http)

        assertEquals(emptyList(), spider.loadCategories(), "连片单都还没拿到时只能返回空，让 UI 隐藏分类条")
        assertEquals(2, spider.homeContent().size, "分类表挂了不能拖垮片单")
    }

    @Test
    fun `videolist 自带 class 时不必再发 ac=list`() {
        val withClass = """{"class":[{"type_id":7,"type_pid":0,"type_name":"喜剧片"}],
            "list":[{"vod_id":1,"vod_name":"片1","type_name":"喜剧片"}]}"""
        val http = PagedHttp { withClass }
        val spider = JsonApiSpider(api, http)

        spider.homeContent()
        val cats = spider.loadCategories()

        assertEquals(listOf(VodCategory("7", "喜剧片")), cats)
        assertEquals(1, http.calls.size, "首页响应里已经有 class，不该再打一次 ac=list")
    }

    @Test
    fun `动态源把 tid 与页码原样透传给脚本`() {
        val seen = mutableListOf<Pair<String, Int>>()
        val abi = object : DynamicSpiderAbi {
            override fun init(ext: String) = Unit
            override fun home() = """{"class":[{"type_id":"7","type_name":"喜剧片"}],"list":[]}"""
            override fun category(tid: String, page: Int): String {
                seen += tid to page
                return pageJson(20, page = page, pageCount = 5, total = 100)
            }
            override fun detail(id: String) = ""
            override fun search(keyword: String) = ""
            override fun player(flag: String, url: String) = ""
        }
        val spider = DynamicSpider(abi, "分页脚本")

        val page = spider.categoryPage(VodCategory("7", "喜剧片"), 4)

        assertEquals(listOf("7" to 4), seen, "脚本的 category(tid,page) 两个参数都要按顺序给")
        assertEquals(5, page.pageCount)
        assertEquals(100, page.total)
        assertTrue(page.hasMore)
    }

    @Test
    fun `演示源也能翻页且页边界正确`() {
        val spider = MockSpider()
        // 演示片单里「电影」有两条，页大小 2，正好一整页
        val first = spider.categoryPage(VodCategory.ofName("电影"), 1)
        assertEquals(2, first.items.size)
        assertEquals(1, first.pageCount)
        assertFalse(first.hasMore)

        val second = spider.categoryPage(VodCategory.ofName("电影"), 2)
        assertEquals(0, second.items.size, "越界页返回空列表而不是异常")
    }

    // ── 站点把 2147483647 当「未知」的哨兵值 ──
    // 真机饭太硬（光影站）的分类页就报这个数，界面成了「第 2/2147483647 页」「加载更多（第 3/2147483647 页）」。
    // 这不是站坏了，是 pagecount 字段被拿去当「无限」占位。

    @Test
    fun `pagecount 是 Int 最大值时当作未知`() {
        val page = VodPage(
            items = List(20) { com.example.mediahub.core.model.Vod("$it", "n$it", "c") },
            page = 1,
            pageCount = Int.MAX_VALUE,
            total = Int.MAX_VALUE,
        )

        assertEquals(0, page.knownPageCount, "2147483647 不能当真实页数显示")
        assertEquals(0, page.knownTotal, "total 同样是哨兵值")
        assertEquals(Int.MAX_VALUE, page.pageCount, "原始值保留给日志，排查时还能看见站点报了什么")
        assertTrue(page.hasMore, "满页仍要能继续翻：退回按装满推断")
    }

    @Test
    fun `哨兵 pagecount 下空页不再提示加载更多`() {
        // 真机上第 2 页返回 0 条，但原逻辑按 2 < 2147483647 认为还有第 3 页
        val page = VodPage(emptyList(), page = 2, pageCount = Int.MAX_VALUE, total = Int.MAX_VALUE)

        assertFalse(page.hasMore, "空页就是到底了，不能再摆一个加载更多")
    }

    @Test
    fun `正常页数照常显示`() {
        val page = VodPage(emptyList(), page = 2, pageCount = 998, total = 19954)

        assertEquals(998, page.knownPageCount)
        assertEquals(19954, page.knownTotal)
        assertTrue(page.hasMore)
    }

    @Test
    fun `站点返回 Int 最大值时整条链路都不显示天文数字`() {
        val http = PagedHttp { pageJson(20, page = 1, pageCount = Int.MAX_VALUE, total = Int.MAX_VALUE) }
        val page = JsonApiSpider(api, http).categoryPage(VodCategory("6", "动作片"), 1)

        assertEquals(Int.MAX_VALUE, page.pageCount, "解析层不改原始值，只由展示层收口")
        assertEquals(0, page.knownPageCount)
        assertEquals(0, page.knownTotal)
        assertTrue(page.hasMore)
    }

    // ── 每页条数：站点自报的 limit 只在比默认值更小时才采信 ──
    // 光影站声明 limit=90，实际一页只给 20 条；信 90 会把「20 条不满 90」当成到底，
    // 从而漏掉真实存在的第 2 页。

    @Test
    fun `谎报大 limit 时不采信`() {
        val full = VodPage(List(20) { com.example.mediahub.core.model.Vod("$it", "n$it", "c") }, 1, pageSize = 90)
        assertTrue(full.hasMore, "20 条已装满默认页，不能因为站点说 90 条就判定到底")

        val short = VodPage(List(19) { com.example.mediahub.core.model.Vod("$it", "n$it", "c") }, 1, pageSize = 90)
        assertFalse(short.hasMore, "不满 20 条说明这页就是最后一点")
    }

    @Test
    fun `声明小 limit 的站点按它的页大小判断`() {
        val ten = VodPage(List(10) { com.example.mediahub.core.model.Vod("$it", "n$it", "c") }, 1, pageSize = 10)
        assertTrue(ten.hasMore, "一页 10 条的站，正好 10 条说明还有下一页")

        val nine = VodPage(List(9) { com.example.mediahub.core.model.Vod("$it", "n$it", "c") }, 1, pageSize = 10)
        assertFalse(nine.hasMore, "9 条不满 10 条一页，到底了")
    }

    @Test
    fun `limit 离谱时退回默认 20`() {
        val page = VodPage(List(30) { com.example.mediahub.core.model.Vod("$it", "n$it", "c") }, 1, pageSize = 999_999)

        assertTrue(page.hasMore, "30 条 ≥ 默认 20，按默认判断仍有下一页")
    }

    @Test
    fun `解析层把响应里的 limit 带进 pageSize`() {
        val http = PagedHttp {
            """{"page":"1","limit":90,"list":[{"vod_id":1,"vod_name":"片1"}]}"""
        }
        val page = JsonApiSpider(api, http).categoryPage(VodCategory("21", "动作片"), 1)

        assertEquals(90, page.pageSize, "原始值照实带上来，信不信由 hasMore 决定")
        assertFalse(page.hasMore, "1 条远不满一页")
    }
}
