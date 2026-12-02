package com.example.mediahub.core.diagnostics

/**
 * 稳定性压测的配置与判定。
 *
 * 之所以放在 core：判定阈值（PSS 增长多少算泄漏）是纯规则，
 * 不该埋在 Activity 里，否则每次调整阈值都得靠真机跑一小时来回归。
 */
data class SoakConfig(
    /** 换台轮数。 */
    val switchRounds: Int = 50,
    /** 每次进播放页后驻留多久再退出（毫秒）。 */
    val dwellMillis: Long = 6_000,
    /** 长稳播放分钟数。 */
    val holdMinutes: Int = 54,
    /** 判定时剔除的预热采样数：冷态到热态的固定开销不算泄漏。 */
    val warmupSamples: Int = 2,
) {
    /** 相邻两次换台之间的空档，留给播放器释放解码器。 */
    val gapMillis: Long = 1_200

    /** 换台阶段预计总耗时。 */
    val switchPhaseMillis: Long get() = switchRounds * (dwellMillis + gapMillis)

    /** 整场压测预计总耗时。 */
    val totalMillis: Long get() = switchPhaseMillis + holdMinutes * 60_000L
}

object SoakPlan {
    /**
     * 换台顺序：在 [channelCount] 个频道上轮转。
     * 保证每个频道都被覆盖，且人少时也不会空转。
     */
    fun switchOrder(channelCount: Int, rounds: Int): List<Int> {
        if (channelCount <= 0 || rounds <= 0) return emptyList()
        return (0 until rounds).map { it % channelCount }
    }
}

/** 一次内存采样。PSS 单位 KB（`Debug.MemoryInfo.totalPss` 的原生单位）。 */
data class MemorySample(
    val elapsedSeconds: Long,
    val pssKb: Int,
    val javaHeapKb: Int = 0,
)

enum class SoakVerdict { PASS, WARN, FAIL }

data class MemoryReport(
    val baselinePssKb: Int,
    val peakPssKb: Int,
    val lastPssKb: Int,
    val growthKb: Int,
    val verdict: SoakVerdict,
    val sampleCount: Int,
    /** 被当作预热剔除的样本数。 */
    val warmupSkipped: Int = 0,
) {
    val growthMb: Int get() = growthKb / 1024
    val peakMb: Int get() = peakPssKb / 1024
    val baselineMb: Int get() = baselinePssKb / 1024

    fun summary(): String {
        val sign = if (growthKb >= 0) "+" else ""
        return "baseline=${baselineMb}MB peak=${peakMb}MB last=${lastPssKb / 1024}MB " +
            "growth=$sign${growthKb / 1024}MB samples=$sampleCount warmup=$warmupSkipped verdict=$verdict"
    }
}

object MemoryTrend {

    /** 增长 40MB 起警告，80MB 判定失败。一小时压测里超过这两条线基本就是真泄漏。 */
    const val WARN_KB = 40 * 1024
    const val FAIL_KB = 80 * 1024

    /**
     * @param warmup 剔除的预热样本数。起播前采的 PSS 是冷态（解码器、渲染器、Compose 播放页
     *   都还没分配），拿它当基线会让任何一次压测都显示几十 MB「增长」——那是固定开销不是泄漏。
     *   真机实测：冷态 72MB，第一轮起播后 100MB，之后稳定在 103~105MB。
     */
    fun analyze(samples: List<MemorySample>, warmup: Int = 0): MemoryReport? {
        if (samples.isEmpty()) return null
        val skip = warmup.coerceIn(0, samples.size - 1)
        val effective = samples.drop(skip)
        val baseline = effective.first().pssKb
        val last = effective.last().pssKb
        val peak = effective.maxOf { it.pssKb }
        val growth = last - baseline
        val verdict = when {
            growth >= FAIL_KB -> SoakVerdict.FAIL
            growth >= WARN_KB -> SoakVerdict.WARN
            else -> SoakVerdict.PASS
        }
        return MemoryReport(
            baselinePssKb = baseline,
            peakPssKb = peak,
            lastPssKb = last,
            growthKb = growth,
            verdict = verdict,
            sampleCount = samples.size,
            warmupSkipped = skip,
        )
    }
}
