package com.example.mediahub.core.vod

import com.example.mediahub.core.model.Vod

/**
 * 搜索服务：包装 Spider.searchContent，补上关键词清洗、去重、历史记录。
 * 爬虫只负责取数据，搜索体验相关的逻辑放这里，安卓端和未来的桌面端共用。
 */
class SearchService(private val spider: Spider) {

    private val _history = mutableListOf<String>()
    val history: List<String> get() = _history.toList()

    /** 归一化：去首尾空格、压缩中间空白、忽略大小写差异。 */
    fun normalize(keyword: String): String =
        keyword.trim().replace(Regex("\\s+"), " ")

    fun search(rawKeyword: String): SearchOutcome {
        val keyword = normalize(rawKeyword)
        if (keyword.isEmpty()) {
            return SearchOutcome(keyword, emptyList(), "empty")
        }
        val results = spider.searchContent(keyword)
        // 同名结果去重（很多站点搜索接口会返回重复条目）
        val distinct = results.distinctBy { it.name }
        remember(keyword)
        return SearchOutcome(keyword, distinct, "ok")
    }

    fun remember(keyword: String) {
        val key = normalize(keyword)
        if (key.isEmpty()) return
        _history.remove(key)
        _history.add(0, key)
        if (_history.size > MAX_HISTORY) _history.removeAt(_history.size - 1)
    }

    fun clearHistory() = _history.clear()

    companion object {
        private const val MAX_HISTORY = 10
    }
}

data class SearchOutcome(
    val keyword: String,
    val results: List<Vod>,
    val state: String,
)
