package com.example.mediahub

import java.util.concurrent.CopyOnWriteArrayList

/**
 * 换台耗时采样（进程级）。
 *
 * 清单里「换台响应是否流畅」一直只有主观描述，没有量化数据。采样口径定为
 * **用户点频道那一刻 → 播放器首次 READY**：这是用户真正感知的等待，
 * 比「Activity 启动耗时」或「prepare 调用耗时」都更接近体感。
 *
 * 进程级单例而非随 Activity 走：压测会连续拉起几十个播放页实例，
 * 数据必须跨 Activity 存活，否则每次都是单样本。
 */
object SwitchStats {

    /** 环形上限：只保留最近 200 次，长跑时不会无限涨。 */
    private const val MAX_SAMPLES = 200

    private val samples = CopyOnWriteArrayList<Long>()

    fun record(ms: Long) {
        if (ms < 0) return
        samples += ms
        while (samples.size > MAX_SAMPLES) samples.removeAt(0)
    }

    fun reset() = samples.clear()

    fun count(): Int = samples.size

    /** 用于界面/日志的一行摘要；无样本时明确说「没有样本」而不是给 0。 */
    fun summary(): String {
        val list = samples.toList()
        if (list.isEmpty()) return "换台耗时：无样本"
        val sorted = list.sorted()
        val over1s = sorted.count { it > 1000 }
        return "换台耗时：n=${sorted.size} min=${sorted.first()}ms " +
            "p50=${percentile(sorted, 50)}ms p95=${percentile(sorted, 95)}ms " +
            "max=${sorted.last()}ms 超1s=${over1s}次"
    }

    /**
     * 最近秩法取百分位：n=1 时 p50 与 p95 都返回唯一样本。
     * 样本很少时（压测刚起步）用插值会给出根本没发生过的数，宁可保守取实际样本值。
     */
    private fun percentile(sorted: List<Long>, p: Int): Long {
        val idx = ((sorted.size - 1) * p + 99) / 100
        return sorted[idx.coerceIn(0, sorted.lastIndex)]
    }
}
