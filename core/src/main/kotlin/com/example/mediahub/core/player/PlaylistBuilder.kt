package com.example.mediahub.core.player

import com.example.mediahub.core.vod.VodDetail

/**
 * 把详情页的剧集结构压成播放器要的清单。
 *
 * 抽到 core 是为了让两条路径共用同一份逻辑：
 * - 详情页点集 → 随播放请求直接带进播放器
 * - 首页「继续观看」→ 起播后异步拉详情补上（那边没有详情页可用）
 * 两处各写一份的结果是索引对不齐，连播会跳集。
 */
object PlaylistBuilder {

    /**
     * 强制按集索引对齐（用 map 而不是 mapNotNull）：某条线路缺集时那一集的 lines 为空，
     * 位置仍然保留。丢条目会让后面所有集整体错位，连播就会跳集。
     */
    fun from(detail: VodDetail): VodPlaylist {
        val max = detail.lines.maxOfOrNull { it.episodes.size } ?: 0
        val episodes = (0 until max).map { index ->
            val lines = detail.lines.mapNotNull { line ->
                line.episodes.getOrNull(index)?.let { EpisodeLine(line.flag, it.url) }
            }
            val name = detail.lines.firstNotNullOfOrNull { it.episodes.getOrNull(index) }?.name
                ?: "第${index + 1}集"
            EpisodeRef(name = name, lines = lines)
        }
        return VodPlaylist(title = detail.vod.name, episodes = episodes)
    }
}
