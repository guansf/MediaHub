package com.example.mediahub.core.config

/**
 * 内置 mock 配置源：用字符串模拟远程配置文件，完全离线。
 * 三条线路返回不同站点，让多仓切换在 UI 上有可见差异。
 */
object MockConfigSource {

    const val ROOT_URL = "https://mock.mediahub.local/tv.json"
    const val LINE_A = "https://mock.mediahub.local/lineA.json"
    const val LINE_B = "https://mock.mediahub.local/lineB.json"
    const val LINE_C = "https://mock.mediahub.local/lineC.json"
    const val SINGLE_URL = "https://mock.mediahub.local/single.json"

    /** 按 URL 返回配置文本，模拟远程 fetch。 */
    fun fetch(url: String): String = when (url) {
        ROOT_URL -> ROOT_CONFIG
        LINE_A -> LINE_A_CONFIG
        LINE_B -> LINE_B_CONFIG
        LINE_C -> LINE_C_CONFIG
        SINGLE_URL -> SINGLE_CONFIG
        else -> "{}"
    }

    /** 多仓集合：只有 urls，没有 sites。 */
    val ROOT_CONFIG = """
        {
          "urls": [
            {"name": "主线A", "url": "$LINE_A"},
            {"name": "备用B", "url": "$LINE_B"},
            {"name": "测试C", "url": "$LINE_C"}
          ]
        }
    """.trimIndent()

    /** 单仓 A：4 个站点，含 VIP 线路标识。 */
    val LINE_A_CONFIG = """
        {
          "sites": [
            {"key": "a_movie", "name": "A站电影", "type": 1, "api": "api.a.local", "searchable": true},
            {"key": "a_tv", "name": "A站剧集", "type": 1, "api": "api.a.local/tv", "searchable": true},
            {"key": "a_doc", "name": "A站纪录", "type": 1, "api": "api.a.local/doc", "searchable": false}
          ],
          "spider": "spider.a.jar",
          "parses": ["parse.a"],
          "flags": ["VIP"],
          "lives": ["live.a.m3u"]
        }
    """.trimIndent()

    /** 单仓 B：2 个站点，不同 spider 与 flags。 */
    val LINE_B_CONFIG = """
        {
          "sites": [
            {"key": "b_movie", "name": "B站精选", "type": 3, "api": "api.b.local", "ext": "ext-b", "playerType": 1},
            {"key": "b_live", "name": "B站直播", "type": 1, "api": "api.b.local/live", "searchable": false}
          ],
          "spider": "spider.b.js",
          "parses": ["parse.b1", "parse.b2"],
          "flags": ["VIP", "会员"]
        }
    """.trimIndent()

    /** 单仓 C：1 个站点，用于验证线路数最少的边界。 */
    val LINE_C_CONFIG = """
        {
          "sites": [
            {"key": "c_only", "name": "C站单点", "type": 1, "api": "api.c.local"}
          ]
        }
    """.trimIndent()

    /** 单仓直连配置（无 urls），验证 SINGLE 分支。 */
    val SINGLE_CONFIG = """
        {
          "sites": [
            {"key": "single", "name": "直连单仓", "type": 1, "api": "api.single.local"}
          ]
        }
    """.trimIndent()
}
