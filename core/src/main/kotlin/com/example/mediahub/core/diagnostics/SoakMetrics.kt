package com.example.mediahub.core.diagnostics

import java.util.Locale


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
    /** 长稳播放分钟数。首跑 1 小时出现 31MB/h 线性上涨，3 小时复跑用于判收敛。 */
    val holdMinutes: Int = 180,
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
    /** 采样跨度（小时）。普通 analyze 不填，长跑分析才会算。 */
    val hours: Double = 0.0,
    /** 按小时归一化的增长 MB/h。 */
    val growthMbPerHour: Double = 0.0,
    /** 尾部（最后 1/3 采样）线性斜率 MB/h，正值为上涨。 */
    val tailSlopeMbPerHour: Double = 0.0,
    /** 尾部斜率已收敛到平台期。 */
    val tailConverged: Boolean = false,
) {
    val growthMb: Int get() = growthKb / 1024
    val peakMb: Int get() = peakPssKb / 1024
    val baselineMb: Int get() = baselinePssKb / 1024

    fun summary(): String {
        val sign = if (growthKb >= 0) "+" else ""
        val base = "baseline=${baselineMb}MB peak=${peakMb}MB last=${lastPssKb / 1024}MB " +
            "growth=$sign${growthKb / 1024}MB samples=$sampleCount warmup=$warmupSkipped verdict=$verdict"
        return if (hours > 0.0) {
            base + " growth/h=${"%.1f".format(Locale.US, growthMbPerHour)}MB" +
                " tailSlope=${"%.1f".format(Locale.US, tailSlopeMbPerHour)}MB/h" +
                " converged=$tailConverged"
        } else {
            base
        }
    }
}

object MemoryTrend {

    /** 增长 40MB 起警告，80MB 判定失败。一小时压测里超过这两条线基本就是真泄漏。 */
    const val WARN_KB = 40 * 1024
    const val FAIL_KB = 80 * 1024

    /** 长跑按小时归一化的阈值，口径与一小时判定一致。 */
    const val WARN_KB_PER_HOUR = WARN_KB
    const val FAIL_KB_PER_HOUR = FAIL_KB

    /** 尾部斜率低于此值（MB/h）视为进入平台期。 */
    const val CONVERGED_SLOPE_MB_PER_HOUR = 10.0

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

    /**
     * 长跑（3 小时）判定。40/80MB 是按一小时定的，直接套到 3 小时会把
     * 「早期缓存填充 + 后期平台」误判成泄漏，也会把首跑那种 31MB/h 慢涨
     * 因为总量没到线而放过。所以这里：
     *   1) 把增长按实际采样时长归一到每小时，再对照同一条阈值；
     *   2) 算最后 1/3 采样的线性斜率，判断是否真的收敛到平台期；
     *   3) 已收敛时降一档，避免把「缓存到顶」当泄漏。
     *
     * 原 [analyze] 行为保持不变，老单测与一小时口径仍可复现。
     */
    fun analyzeLongRun(samples: List<MemorySample>, warmup: Int = 0): MemoryReport? {
        val base = analyze(samples, warmup) ?: return null
        val skip = warmup.coerceIn(0, samples.size - 1)
        val effective = samples.drop(skip)
        val spanSeconds = effective.last().elapsedSeconds - effective.first().elapsedSeconds
        if (spanSeconds <= 0) return base

        val hours = spanSeconds / 3600.0
        // 不足半小时的样本（快速自检等）外推到一小时没有意义，沿用原判定。
        if (hours < 0.5) return base
        val growthPerHourKb = base.growthKb / hours
        val slope = tailSlopeMbPerHour(effective)
        val converged = slope < CONVERGED_SLOPE_MB_PER_HOUR

        val hourlyVerdict = when {
            growthPerHourKb >= FAIL_KB_PER_HOUR -> SoakVerdict.FAIL
            growthPerHourKb >= WARN_KB_PER_HOUR -> SoakVerdict.WARN
            else -> SoakVerdict.PASS
        }
        val verdict = when {
            converged && hourlyVerdict == SoakVerdict.FAIL -> SoakVerdict.WARN
            converged && hourlyVerdict == SoakVerdict.WARN -> SoakVerdict.PASS
            // 总量没到线但尾部还在稳定爬：首跑那种 31MB/h 不能因为「没跑够久」就放过。
            !converged && slope >= 20.0 && hourlyVerdict == SoakVerdict.PASS -> SoakVerdict.WARN
            else -> hourlyVerdict
        }
        return base.copy(
            verdict = verdict,
            hours = hours,
            growthMbPerHour = growthPerHourKb / 1024.0,
            tailSlopeMbPerHour = slope,
            tailConverged = converged,
        )
    }

    /** 最后 1/3 采样点的最小二乘斜率（MB/h），正值为上涨。 */
    private fun tailSlopeMbPerHour(samples: List<MemorySample>): Double {
        if (samples.size < 3) return 0.0
        val tail = samples.subList((samples.size * 2) / 3, samples.size)
        if (tail.size < 3) return 0.0
        var sx = 0.0
        var sy = 0.0
        var sxy = 0.0
        var sxx = 0.0
        for (sample in tail) {
            val x = sample.elapsedSeconds / 3600.0
            val y = sample.pssKb / 1024.0
            sx += x
            sy += y
            sxy += x * y
            sxx += x * x
        }
        val n = tail.size.toDouble()
        val den = n * sxx - sx * sx
        return if (den == 0.0) 0.0 else (n * sxy - sx * sy) / den
    }
}
