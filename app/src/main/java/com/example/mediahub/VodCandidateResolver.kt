package com.example.mediahub

import android.util.Log
import com.example.mediahub.core.parse.ParseDispatcher
import com.example.mediahub.core.player.EpisodeRef
import com.example.mediahub.core.player.PlayCandidate
import com.example.mediahub.core.player.Quality
import com.example.mediahub.core.vod.Spider

/**
 * 把一集的多条线路解析成播放候选。
 *
 * 三条入口共用同一条链路，保证「线路数、清晰度识别、失败换线」口径一致：
 * - 详情页点集（[VodActivity]）
 * - 自动连播下一集（[PlaybackService]）
 * - 首页「继续观看」异步补线路（[HomeActivity]）
 *
 * 每条线路独立容错：一条解析失败不影响其它线路，全部失败返回空列表。
 * 阻塞调用，调用方自己保证在 IO 线程执行。
 */
object VodCandidateResolver {

    fun resolve(
        spider: Spider,
        dispatcher: ParseDispatcher,
        episode: EpisodeRef,
    ): List<PlayCandidate> = episode.lines.mapNotNull { line ->
        runCatching {
            val content = spider.playerContent(line.flag, line.url)
            val result = dispatcher.dispatch(content, line.flag)
            Log.i(
                PlayerActivity.TAG,
                "[CHECK] vod play line=${line.flag} episode=${episode.name} " +
                    "needParse=${dispatcher.needParse(content, line.flag)} " +
                    "mode=${result.mode} via=${result.via} url=${result.url}",
            )
            PlayCandidate(
                title = episode.name,
                url = result.url,
                lineFlag = line.flag,
                headers = result.headers,
                parseMode = result.mode,
                via = result.via,
                quality = Quality.detect(line.flag),
            )
        }.onFailure {
            Log.e(
                PlayerActivity.TAG,
                "[CHECK] vod play line=${line.flag} episode=${episode.name} resolve failed: ${it.message}",
            )
        }.getOrNull()
    }
}
