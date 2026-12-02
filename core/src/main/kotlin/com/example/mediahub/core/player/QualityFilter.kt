package com.example.mediahub.core.player

/**
 * 手动选清晰度的纯筛选逻辑。
 *
 * [FailoverPlanner] 已按清晰度降序排好候选，但那是「自动换线顺序」，用户没有选择权。
 * 这一层补上「我只想看 1080P」的手动筛选：选中某档后，planner 的候选范围收缩到该档，
 * 自动换线也只在这档内进行；该档全挂时可选择回退到全部候选。
 *
 * 设计取舍：
 * - 同档内保持传入顺序（来自 planner.ordered，已按清晰度降序 + 配置顺序稳定排序）；
 * - 筛选结果为空时不返回空列表让玩家卡死，而是回退到全部候选，由 UI 明确提示；
 * - 纯函数，无状态，便于单测覆盖各种边界。
 */
object QualityFilter {

    /** 候选中出现过的清晰度档位，按 rank 降序，供 UI 生成筛选按钮。 */
    @JvmStatic
    fun availableQualities(candidates: List<PlayCandidate>): List<Quality> =
        candidates.map { it.quality }.distinct().sortedByDescending { it.rank }

    /**
     * 按清晰度筛选。
     * @param quality null 表示"全部"，返回原列表
     * @param fallbackWhenEmpty 该档无候选时是否回退到全部。默认 true，避免无线路可播。
     * @return 筛选结果（含是否发生了回退，供 UI 提示）
     */
    @JvmStatic
    @JvmOverloads
    fun filter(
        candidates: List<PlayCandidate>,
        quality: Quality?,
        fallbackWhenEmpty: Boolean = true,
    ): Result {
        if (quality == null) return Result(candidates.toList(), false)
        val matched = candidates.filter { it.quality == quality }
        if (matched.isNotEmpty()) return Result(matched, false)
        return if (fallbackWhenEmpty) Result(candidates.toList(), true)
        else Result(emptyList(), false)
    }

    data class Result(
        val candidates: List<PlayCandidate>,
        /** true 表示请求的清晰度没有线路，已回退到全部候选。 */
        val fellBack: Boolean,
    )
}
