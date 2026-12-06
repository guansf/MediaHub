package com.example.mediahub

import android.util.Log
import com.example.mediahub.core.player.PlaylistBuilder
import com.example.mediahub.core.player.VodPlaylist
import com.example.mediahub.core.vod.Spider

/**
 * 把「一条播放地址 / 一个标题」还原成整部剧的剧集清单。
 *
 * 为什么需要它：「继续观看」记录里只有播放地址（老记录连站点 id 都没有），
 * 而自动连播必须有清单才知道下一集是什么。两条路：
 * - 有站点 id → 直接问详情，准
 * - 没有 id → 用剧名搜一次，再问详情。老记录的兜底，没有它升级前看过的剧永远补不上清单
 *
 * 全是阻塞调用，调用方自己保证在 IO 线程执行；任何失败都返回 null，绝不抛出。
 */
object PlaylistRecovery {

    private const val TAG = "MediaHub"

    /** 标题里的剧名分隔符：详情页拼的是「剧名 · 第N集」。 */
    private const val TITLE_SEPARATOR = " · "

    /**
     * @param vodId 站点 id，空则按 [title] 里的剧名搜索
     * @return 剧集清单；取不到返回 null
     */
    fun resolve(spider: Spider, title: String, vodId: String = ""): VodPlaylist? {
        val id = vodId.ifBlank { searchId(spider, title).orEmpty() }
        if (id.isBlank()) {
            Log.i(TAG, "[CHECK] playlist recovery: no vod id for title=$title")
            return null
        }
        return runCatching { spider.detailContent(id) }
            .onFailure { Log.e(TAG, "[CHECK] playlist recovery detail failed id=$id: ${it.message}") }
            .getOrNull()
            ?.let(PlaylistBuilder::from)
            ?.takeIf { it.episodes.isNotEmpty() }
            ?.also { Log.i(TAG, "[CHECK] playlist recovery: ${it.title} id=$id eps=${it.episodes.size}") }
    }

    /** 从「剧名 · 第N集」里取出剧名去搜一次；标题里没有分隔符就当搜不到。 */
    private fun searchId(spider: Spider, title: String): String? {
        val keyword = title.substringBefore(TITLE_SEPARATOR).trim()
        if (keyword.isEmpty() || keyword == title) {
            Log.i(TAG, "[CHECK] playlist recovery skipped: 标题里没有剧名 title=$title")
            return null
        }
        val hits = runCatching { spider.searchContent(keyword) }
            .onFailure { Log.e(TAG, "[CHECK] playlist recovery search failed keyword=$keyword: ${it.message}") }
            .getOrNull()
            .orEmpty()
        // 先认完全同名的，没有再退到包含关系：搜索会返回一堆同系列，取错会接错剧
        val hit = hits.firstOrNull { it.name == keyword } ?: hits.firstOrNull { it.name.contains(keyword) }
        Log.i(TAG, "[CHECK] playlist recovery search: keyword=$keyword hits=${hits.size} pick=${hit?.name}/${hit?.id}")
        return hit?.id
    }
}
