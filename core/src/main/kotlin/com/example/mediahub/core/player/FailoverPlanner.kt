package com.example.mediahub.core.player

/**
 * 播放失败自动换线路。
 *
 * 策略（真实电视盒子的通用做法）：
 * 1. 进入时按 [Quality.rank] 降序稳定排序，配置里靠前的线路在同清晰度下保持原顺序。
 * 2. 失败一次记一次，换到下一条**未失败**的候选，不重试同一条。
 * 3. 最多尝试 [maxAttempts] 次，防死循环（真站常出现多条线路全挂）。
 * 4. 全部候选失败或超出次数上限即 [exhausted]，交给 UI 提示用户手动重试或退出。
 *
 * 纯逻辑，无平台依赖，可直接单测。
 */
class FailoverPlanner(
    candidates: List<PlayCandidate>,
    private val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
) {

    /** 排好序的候选，索引 0 为默认首选。 */
    var ordered: List<PlayCandidate> = candidates.sortedByDescending { it.quality.rank }
        private set

    private val failed = mutableSetOf<String>()

    /** 当前播放位置在 [ordered] 中的下标。 */
    var index: Int = 0
        private set

    /** 已发生的失败次数（不含成功）。 */
    var attempts: Int = 0
        private set

    /** 最近一次失败原因，供 UI 展示「线路X 失败：网络不可达」。 */
    var lastFailure: Pair<PlayCandidate, FailureKind>? = null
        private set

    val isEmpty: Boolean get() = ordered.isEmpty()

    /**
     * 是否已无法继续播放：
     * - 没有任何候选
     * - 失败次数达到上限（即使还有未试线路也不再切换，防长时间卡在换线循环）
     * - 已经失败过且再无可用候选
     */
    val exhausted: Boolean
        get() = ordered.isEmpty() ||
            attempts >= maxAttempts ||
            (attempts > 0 && !hasNext())

    fun current(): PlayCandidate? = ordered.getOrNull(index)

    fun hasNext(): Boolean = ordered.withIndex().any { (i, c) -> i != index && c.key !in failed }

    /**
     * 标记当前候选失败并推进到下一个可用候选。
     * 返回下一条候选；若已无可用或超过尝试上限则返回 null。
     *
     * 注意：先记失败再判定上限，保证「第 maxAttempts 次失败」不会再多切一次。
     */
    fun markFailed(candidate: PlayCandidate, kind: FailureKind = FailureKind.UNKNOWN): PlayCandidate? {
        failed += candidate.key
        attempts += 1
        lastFailure = candidate to kind
        if (attempts >= maxAttempts) return null
        val next = ordered.withIndex().firstOrNull { (i, c) -> i != index && c.key !in failed } ?: return null
        index = next.index
        return next.value
    }

    /** 用户手动切到指定线路（不记失败，也不算尝试次数）。 */
    fun select(target: PlayCandidate): Boolean {
        val i = ordered.indexOfFirst { it.key == target.key }
        if (i < 0) return false
        index = i
        return true
    }

    /**
     * 起播后补线路：把异步解析出来的同集其它线路并进当前列表，返回实际新增条数。
     *
     * 保持当前在播候选的 [index]、失败记录与尝试次数不变，避免补线路把正在播的
     * 线路顶掉，或让自动换线计数归零。按 [PlayCandidate.key] 去重，重复调用安全。
     */
    fun merge(extra: List<PlayCandidate>): Int {
        val known = ordered.map { it.key }.toSet()
        val additions = extra.filter { it.key !in known }
        if (additions.isEmpty()) return 0
        val currentKey = current()?.key
        val merged = (ordered + additions).sortedByDescending { it.quality.rank }
        ordered = merged
        if (currentKey != null) {
            index = merged.indexOfFirst { it.key == currentKey }.coerceAtLeast(0)
        }
        return additions.size
    }

    /** 用户手动点「重试」：清空失败记录与计数，回到首选线路。 */
    fun reset() {
        failed.clear()
        attempts = 0
        index = 0
        lastFailure = null
    }

    /** 已失败的线路名，便于日志与 UI 标灰。 */
    fun failedFlags(): List<String> = ordered.filter { it.key in failed }.map { it.lineFlag }

    companion object {
        const val DEFAULT_MAX_ATTEMPTS = 4
    }
}
