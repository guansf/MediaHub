package com.example.mediahub.core.live

import com.example.mediahub.core.model.Channel
import com.example.mediahub.core.model.Program

/**
 * 节目详情弹层里的一行。时间保留为 epoch 毫秒，由平台层格式化，
 * 这样纯逻辑不依赖时区/本地化，单测可直接断言。
 */
data class DetailLine(
    val index: Int,
    val title: String,
    val start: Long,
    val end: Long,
    /** 该条正在播出（仅当日、且 now 落在 [start, end) 内）。 */
    val isLive: Boolean,
    /** 已结束且频道具备回看能力。 */
    val canCatchup: Boolean,
)

/**
 * OK 键节目详情弹层的完整内容模型。
 * 视图层只负责渲染，所有判定（直播中、可回看、进度）都在这里算好。
 */
data class ProgramDetail(
    val channelId: String,
    val channelName: String,
    val group: String,
    val dayOffset: Int,
    val lines: List<DetailLine>,
    /** 正在播出的行号；非当日或此刻无排期时为 null。 */
    val liveIndex: Int?,
) {
    val isEmpty: Boolean get() = lines.isEmpty()
    val liveLine: DetailLine? get() = liveIndex?.let { lines.getOrNull(it) }

    /** 正在播出那一条的播放进度 0f..1f；无直播或排期异常时为 null。 */
    fun progress(now: Long): Float? {
        val line = liveLine ?: return null
        val span = line.end - line.start
        if (span <= 0L) return null
        val ratio = (now - line.start).toFloat() / span.toFloat()
        return ratio.coerceIn(0f, 1f)
    }

    /** 标题栏副标题：有直播条目给「正在播出：X」，否则给当天节目数。 */
    fun headline(): String = liveLine?.let { "正在播出：${it.title}" }
        ?: if (isEmpty) "当日暂无节目单" else "当日共 ${lines.size} 档节目"
}

/**
 * 由频道 + 节目单构造详情模型。判定规则与首页节目单保持一致：
 * 只有「当日」的条目才可能标记为直播中。
 */
object ProgramDetailBuilder {

    fun build(channel: Channel, programs: List<Program>, now: Long, dayOffset: Int): ProgramDetail {
        val lines = programs.mapIndexed { index, program ->
            DetailLine(
                index = index,
                title = program.title,
                start = program.start,
                end = program.end,
                isLive = dayOffset == 0 && now in program.start until program.end,
                canCatchup = CatchupResolver.canCatchup(
                    channelUrl = channel.primaryUrl,
                    rule = channel.catchup,
                    programEnd = program.end,
                    now = now,
                ),
            )
        }
        return ProgramDetail(
            channelId = channel.id,
            channelName = channel.name,
            group = channel.group,
            dayOffset = dayOffset,
            lines = lines,
            liveIndex = lines.firstOrNull { it.isLive }?.index,
        )
    }

    /** 正在播出的节目下标：仅当日有效，重叠排期取第一条。 */
    fun liveIndex(programs: List<Program>, now: Long, dayOffset: Int): Int? {
        if (dayOffset != 0) return null
        val found = programs.indexOfFirst { now in it.start until it.end }
        return if (found >= 0) found else null
    }
}
