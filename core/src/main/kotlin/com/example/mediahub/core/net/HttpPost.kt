package com.example.mediahub.core.net

/**
 * HTTP POST 抽象，与 [HttpGet] 配对由平台注入。
 *
 * 为什么必须有：catvod 生态的采集站常用 `POST + 表单` 提交搜索（`wd=xx&ac=detail`），
 * 只有 GET 的话，JAR 爬虫的搜索会在真实站点上必然失败 —— 而这种失败在本地 mock 上体现不出来。
 */
fun interface HttpPost {
    /**
     * @param body 已编码好的请求体（x-www-form-urlencoded 或 JSON）
     * @param contentType 由调用方声明，宿主不猜
     */
    fun post(url: String, headers: Map<String, String>, body: String, contentType: String): String
}
