package com.example.mediahub

import android.content.Context
import android.content.Intent
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.mediahub.core.diagnostics.MemorySample
import com.example.mediahub.core.diagnostics.MemoryTrend
import com.example.mediahub.core.diagnostics.SoakConfig
import com.example.mediahub.core.diagnostics.SoakPlan
import com.example.mediahub.core.diagnostics.SoakVerdict
import com.example.mediahub.core.model.Channel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 压测驱动。刻意做成进程级单例，而不是挂在 Activity 的 lifecycleScope 上。
 *
 * 教训（2026-12-01 真机）：压测页在播放页压到前台时被系统销毁重建，
 * lifecycleScope 随 Activity 一起被取消，循环静默死掉且不留任何日志。
 * 长跑任务一旦托管给 Activity 生命周期，就注定会被系统杀掉。
 *
 * 状态用 Compose 的 mutableStateOf 暴露，Activity 销毁重建后重新绑定即可看到进度。
 */
object SoakRunner {

    private const val TAG = SoakActivity.TAG

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private val samples = mutableListOf<MemorySample>()
    private var startedAt = 0L

    var config by mutableStateOf(SoakConfig())
        private set

    var running by mutableStateOf(false)
        private set
    var phase by mutableStateOf("待启动")
        private set
    var progress by mutableStateOf("")
        private set
    var pssText by mutableStateOf("")
        private set
    var resultText by mutableStateOf("")
        private set

    val currentConfig: SoakConfig get() = config
    fun start(context: Context, channels: List<Channel>, cfg: SoakConfig = SoakConfig()) {
        if (running) {
            Log.i(TAG, "[SOAK] already running, ignore start")
            return
        }
        if (channels.isEmpty()) {
            resultText = "没有可用频道，压测无法开始"
            return
        }
        val app = context.applicationContext
        config = cfg
        samples.clear()
        resultText = ""
        progress = ""
        pssText = ""
        startedAt = SystemClock.elapsedRealtime()
        running = true
        Log.i(
            TAG,
            "[SOAK] start rounds=${cfg.switchRounds} dwell=${cfg.dwellMillis}ms " +
                "hold=${cfg.holdMinutes}min channels=${channels.map { it.name }}",
        )

        job = scope.launch {
            try {
                samples += sampleNow(0)
                pssText = "${samples.first().pssKb / 1024}MB"

                phase = "换台压测"
                // 每轮都重新采样：summary 是进程级环形，整轮压测的分布才是我们要的结论
                SwitchStats.reset()
                val order = SoakPlan.switchOrder(channels.size, cfg.switchRounds)
                order.forEachIndexed { i, index ->
                    val channel = channels[index]
                    progress = "${i + 1}/${cfg.switchRounds} · ${channel.name}"
                    Log.i(TAG, "[SOAK] switch ${i + 1}/${cfg.switchRounds} channel=${channel.name}")
                    launchPlayer(app, channel, cfg.dwellMillis, suffix = "")
                    delay(cfg.dwellMillis + cfg.gapMillis)
                    recordSample("switch ${i + 1}")
                }

                // 换台阶段单独看一眼平台期：2~4 轮基本持平就说明每轮的解码器/播放器都释放干净了
                Log.i(TAG, "[SOAK] ${SwitchStats.summary()}")
                if (samples.size > 2) {
                    val firstWarm = samples[1].pssKb
                    val lastSwitch = samples.last().pssKb
                    Log.i(
                        TAG,
                        "[SOAK] switch phase complete pss firstWarm=${firstWarm / 1024}MB " +
                            "last=${lastSwitch / 1024}MB delta=${(lastSwitch - firstWarm) / 1024}MB",
                    )
                }

                phase = "长稳播放"
                val holdChannel = channels.first()
                val holdMillis = cfg.holdMinutes * 60_000L
                Log.i(TAG, "[SOAK] hold begin channel=${holdChannel.name} minutes=${cfg.holdMinutes}")
                launchPlayer(app, holdChannel, holdMillis + 5_000L, suffix = " · 长稳")
                val holdEnd = startedAt + cfg.switchPhaseMillis + holdMillis
                var minute = 0
                while (SystemClock.elapsedRealtime() < holdEnd) {
                    delay(60_000)
                    minute++
                    progress = "长稳 $minute/${cfg.holdMinutes} 分钟"
                    recordSample("hold ${minute}min")
                }
                finish(aborted = false)
            } catch (t: Throwable) {
                Log.e(TAG, "[SOAK] loop failed: ${t.javaClass.simpleName} ${t.message}", t)
                finish(aborted = true, note = "异常中止：${t.javaClass.simpleName}")
            }
        }
        job?.invokeOnCompletion { cause ->
            Log.i(TAG, "[SOAK] job end cause=${cause?.javaClass?.simpleName ?: "normal"} running=$running")
        }
    }

    fun stop(reason: String) {
        if (!running) return
        Log.i(TAG, "[SOAK] stop requested reason=$reason")
        job?.cancel()
        job = null
        finish(aborted = true, note = "手动中止")
    }

    private fun launchPlayer(context: Context, channel: Channel, dwellMillis: Long, suffix: String) {
        context.startActivity(
            Intent(context, PlayerActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra("name", channel.name + suffix)
                putExtra("url", channel.primaryUrl)
                putExtra("autoFinishMs", dwellMillis)
                putExtra("switchAt", SystemClock.elapsedRealtime())
            },
        )
    }

    private fun finish(aborted: Boolean, note: String = "") {
        running = false
        val elapsed = (SystemClock.elapsedRealtime() - startedAt) / 1000L
        val report = MemoryTrend.analyzeLongRun(samples, config.warmupSamples)
        if (report == null) {
            resultText = "无采样数据"
            phase = "已中止"
            Log.i(TAG, "[SOAK] done no samples")
            return
        }
        val verdict = if (aborted) "ABORTED/${report.verdict}" else report.verdict.name
        val trendNote = if (report.hours > 0.0) {
            "每小时 ${report.growthMbPerHour.toInt()}MB · 尾部斜率 ${report.tailSlopeMbPerHour.toInt()}MB/h" +
                "（收敛=${report.tailConverged}）"
        } else {
            ""
        }
        resultText = buildString {
            if (note.isNotEmpty()) append("$note\n")
            append("耗时 ${elapsed / 60} 分 ${elapsed % 60} 秒\n")
            append("PSS：起始 ${report.baselineMb}MB / 峰值 ${report.peakMb}MB / 结束 ${report.lastPssKb / 1024}MB\n")
            append("增长 ${if (report.growthKb >= 0) "+" else ""}${report.growthMb}MB（${report.sampleCount} 次采样）\n")
            if (trendNote.isNotEmpty()) append("$trendNote\n")
            append(SwitchStats.summary() + "\n")
            append("判定：$verdict")
        }
        phase = if (aborted) "已中止" else "已完成"
        progress = ""
        Log.i(TAG, "[SOAK] done elapsed=${elapsed}s ${report.summary()} aborted=$aborted")
        logCurve()
        if (report.hours > 0.0) {
            val line = "[SOAK] verdict=${report.verdict} growth/h=${report.growthMbPerHour.toInt()}MB " +
                "tailSlope=${report.tailSlopeMbPerHour.toInt()}MB/h converged=${report.tailConverged}"
            if (report.verdict == SoakVerdict.PASS) Log.i(TAG, line) else Log.w(TAG, line)
        } else if (report.verdict == SoakVerdict.PASS) {
            Log.i(TAG, "[SOAK] verdict=PASS 一小时增长低于 40MB，未发现泄漏迹象")
        } else {
            Log.w(TAG, "[SOAK] verdict=${report.verdict} 增长超过阈值，需查解码器/播放器释放路径")
        }
    }

    /** 每 15/30 分钟打一个曲线锚点，长跑结束时能直接看出收敛还是继续线性。 */
    private fun logCurve() {
        for (minute in intArrayOf(15, 30, 60, 90, 120, 150, 180)) {
            val target = minute * 60L
            val sample = samples.minByOrNull { kotlin.math.abs(it.elapsedSeconds - target) } ?: continue
            if (kotlin.math.abs(sample.elapsedSeconds - target) > 90L) continue
            Log.i(
                TAG,
                "[SOAK] curve ${minute}min t=${sample.elapsedSeconds}s " +
                    "pss=${sample.pssKb / 1024}MB java=${sample.javaHeapKb / 1024}MB",
            )
        }
    }

    private fun recordSample(label: String) {
        val sample = sampleNow((SystemClock.elapsedRealtime() - startedAt) / 1000L)
        samples += sample
        pssText = "${sample.pssKb / 1024}MB"
        Log.i(
            TAG,
            "[SOAK] sample $label t=${sample.elapsedSeconds}s pss=${sample.pssKb / 1024}MB " +
                "java=${sample.javaHeapKb / 1024}MB",
        )
    }

    private fun sampleNow(elapsedSeconds: Long): MemorySample {
        val info = Debug.MemoryInfo()
        Debug.getMemoryInfo(info)
        val rt = Runtime.getRuntime()
        val javaHeapKb = ((rt.totalMemory() - rt.freeMemory()) / 1024L).toInt()
        return MemorySample(
            elapsedSeconds = elapsedSeconds,
            pssKb = info.totalPss,
            javaHeapKb = javaHeapKb,
        )
    }
}
