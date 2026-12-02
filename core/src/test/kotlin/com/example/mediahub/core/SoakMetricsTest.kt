package com.example.mediahub.core

import com.example.mediahub.core.diagnostics.MemorySample
import com.example.mediahub.core.diagnostics.MemoryTrend
import com.example.mediahub.core.diagnostics.SoakConfig
import com.example.mediahub.core.diagnostics.SoakPlan
import com.example.mediahub.core.diagnostics.SoakVerdict
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SoakMetricsTest {

    private fun sample(seconds: Long, pssMb: Int) =
        MemorySample(elapsedSeconds = seconds, pssKb = pssMb * 1024, javaHeapKb = pssMb * 128)

    @Test
    fun `switch order rotates across channels`() {
        val order = SoakPlan.switchOrder(4, 10)
        assertEquals(listOf(0, 1, 2, 3, 0, 1, 2, 3, 0, 1), order)
    }

    @Test
    fun `switch order degrades on empty input`() {
        assertTrue(SoakPlan.switchOrder(0, 10).isEmpty())
        assertTrue(SoakPlan.switchOrder(4, 0).isEmpty())
        assertTrue(SoakPlan.switchOrder(-1, 5).isEmpty())
    }

    @Test
    fun `single channel repeats`() {
        assertEquals(listOf(0, 0, 0), SoakPlan.switchOrder(1, 3))
    }

    @Test
    fun `flat memory passes`() {
        val report = MemoryTrend.analyze(listOf(sample(0, 120), sample(600, 122), sample(3600, 121)))!!
        assertEquals(SoakVerdict.PASS, report.verdict)
        assertEquals(1, report.growthMb)
        assertEquals(122, report.peakMb)
        assertEquals(3, report.sampleCount)
    }

    @Test
    fun `growth thresholds are inclusive`() {
        val warn = MemoryTrend.analyze(listOf(sample(0, 100), sample(600, 140)))!!
        assertEquals(SoakVerdict.WARN, warn.verdict, "正好 40MB 应判 WARN")

        val fail = MemoryTrend.analyze(listOf(sample(0, 100), sample(600, 180)))!!
        assertEquals(SoakVerdict.FAIL, fail.verdict, "正好 80MB 应判 FAIL")

        val justUnder = MemoryTrend.analyze(listOf(sample(0, 100), sample(600, 139)))!!
        assertEquals(SoakVerdict.PASS, justUnder.verdict)
    }

    @Test
    fun `memory returning to baseline still passes`() {
        val report = MemoryTrend.analyze(listOf(sample(0, 150), sample(1800, 210), sample(3600, 150)))!!
        assertEquals(SoakVerdict.PASS, report.verdict)
        assertEquals(0, report.growthMb)
        assertEquals(210, report.peakMb, "峰值要保留，不能只看首尾")
    }

    @Test
    fun `empty samples have no verdict`() {
        assertNull(MemoryTrend.analyze(emptyList()))
    }

    @Test
    fun `warmup skips cold start samples`() {
        // 冷态 72MB → 起播后 100/103/105：不剔除会把 33MB 固定开销算成泄漏
        val samples = listOf(sample(0, 72), sample(7, 100), sample(14, 103), sample(21, 105))

        val cold = MemoryTrend.analyze(samples)!!
        assertEquals(33, cold.growthMb)
        assertEquals(0, cold.warmupSkipped)

        val warm = MemoryTrend.analyze(samples, warmup = 2)!!
        assertEquals(103, warm.baselineMb)
        assertEquals(2, warm.growthMb)
        assertEquals(2, warm.warmupSkipped)
        assertEquals(SoakVerdict.PASS, warm.verdict)
        assertEquals(4, warm.sampleCount, "剔除只是不算基线，采样总数仍要如实报告")
    }

    @Test
    fun `warmup never skips everything`() {
        val samples = listOf(sample(0, 90), sample(60, 95))
        val report = MemoryTrend.analyze(samples, warmup = 99)!!
        // 至少保留最后一个样本当基线，不能退化成空集
        assertEquals(95, report.baselineMb)
        assertEquals(1, report.warmupSkipped)
    }

    @Test
    fun `config estimates plausible duration`() {
        val config = SoakConfig()
        // 默认：50 * (6000 + 1200) = 6 分钟换台 + 180 分钟长稳
        assertEquals(180, config.holdMinutes)
        assertEquals(6, (config.switchPhaseMillis / 60_000L).toInt())
        assertEquals(186, (config.totalMillis / 60_000L).toInt())
    }

    @Test
    fun `long run late plateau passes even when early cache fill inflates total`() {
        // 前 60 分钟缓存填充 +120MB，之后 2 小时几乎不动：总量 126MB 按小时 42MB，
        // 但尾部斜率约 0，属于缓存到顶而非泄漏。
        val samples = listOf(
            sample(0, 100), sample(1800, 160), sample(3600, 220),
            sample(5400, 223), sample(7200, 225), sample(9000, 225), sample(10800, 226),
        )
        val report = MemoryTrend.analyzeLongRun(samples, warmup = 0)!!
        assertEquals(3.0, report.hours, 0.01)
        assertTrue(report.tailConverged, "尾部应判收敛")
        assertEquals(SoakVerdict.PASS, report.verdict)
        assertEquals(226, report.lastPssKb / 1024)
    }

    @Test
    fun `long run steady linear growth is warned even below absolute threshold`() {
        // 每小时稳定 +30MB，3 小时总增长 90MB：一小时口径会放过，但尾部斜率不收敛。
        val samples = listOf(
            sample(0, 100), sample(1800, 115), sample(3600, 130), sample(5400, 145),
            sample(7200, 160), sample(9000, 175), sample(10800, 190),
        )
        val report = MemoryTrend.analyzeLongRun(samples, warmup = 0)!!
        assertEquals(30.0, report.growthMbPerHour, 1.0)
        assertEquals(30.0, report.tailSlopeMbPerHour, 1.0)
        assertTrue(!report.tailConverged)
        assertEquals(SoakVerdict.WARN, report.verdict)
    }

    @Test
    fun `long run high growth with flat tail degrades one level`() {
        val samples = listOf(
            sample(0, 100), sample(1800, 300), sample(3600, 360),
            sample(5400, 365), sample(7200, 366), sample(9000, 366), sample(10800, 366),
        )
        val report = MemoryTrend.analyzeLongRun(samples, warmup = 0)!!
        assertTrue(report.growthMbPerHour >= 80.0, "归一化后应落到 FAIL 区间")
        assertTrue(report.tailConverged)
        assertEquals(SoakVerdict.WARN, report.verdict, "尾部已平台，FAIL 降一档")
    }

    @Test
    fun `long run keeps original verdict when too short to measure slope`() {
        val report = MemoryTrend.analyzeLongRun(listOf(sample(0, 100), sample(60, 105)))!!
        assertEquals(0.0, report.hours, 0.001, "短样本不进入长跑判定")
        assertEquals(SoakVerdict.PASS, report.verdict)
    }
}
