package com.example.mediahub.core.player

/**
 * 一个可被选择的解码器。平台层用 android.media.MediaCodecInfo 填真实标志，
 * core 只做筛选与排序，保持纯 JVM 可单测。
 */
data class CodecCandidate(
    val name: String,
    val hardwareAccelerated: Boolean,
    val softwareOnly: Boolean,
)

/** 解码器选择结果。selected 的顺序即优先级。 */
data class CodecSelection(
    val selected: List<String>,
    /** 目标模式没有可用解码器、已回退到全部候选。 */
    val fellBack: Boolean,
    /** 人类可读的选择说明，供 CHECK 日志与 UI 提示。 */
    val reason: String,
)

/**
 * 硬解/软解选择的纯策略。
 *
 * 关键取舍：
 * - 不把「未知」codec 误判成硬解，硬解模式只放行明确 hardwareAccelerated 的。
 * - 软解模式把明确 softwareOnly 的排前，非硬解（未知）的排后，避免把厂商
 *   既没标硬件也没标软件的实现当成首选。
 * - 目标模式无候选时回退全部并标记 fellBack，让平台层给出用户可见提示，
 *   而不是直接返回空列表导致播放器无解码器可用。
 */
object CodecPreference {

    /**
     * 系统软件解码器的常见命名。仅在框架信息缺失时兜底（API < 29），不作为权威判定。
     * omx.ittiam.* 是部分设备上的软件实现；soft 前缀覆盖自命名实现。
     */
    private val SOFTWARE_HINTS = listOf(
        "omx.google.", "c2.android.", "c2.google.", "omx.ittiam.", "soft",
    )

    fun guessSoftwareOnly(name: String): Boolean {
        val lower = name.lowercase()
        return SOFTWARE_HINTS.any { lower.startsWith(it) } ||
            lower.contains(".software") ||
            lower.contains("sw.decoder")
    }

    fun select(all: List<CodecCandidate>, mode: DecodeMode): CodecSelection {
        if (all.isEmpty()) {
            return CodecSelection(emptyList(), fellBack = false, reason = "无可用解码器")
        }
        return when (mode) {
            DecodeMode.AUTO -> CodecSelection(
                selected = all.map { it.name },
                fellBack = false,
                reason = "系统默认排序（${all.size} 个）",
            )

            DecodeMode.HARDWARE -> {
                val hardware = all.filter { it.hardwareAccelerated && !it.softwareOnly }
                if (hardware.isEmpty()) {
                    CodecSelection(
                        selected = all.map { it.name },
                        fellBack = true,
                        reason = "无硬件解码器，已回退全部（${all.size} 个）",
                    )
                } else {
                    CodecSelection(
                        selected = hardware.map { it.name },
                        fellBack = false,
                        reason = "硬解 ${hardware.size} 个",
                    )
                }
            }

            DecodeMode.SOFTWARE -> {
                val software = all.filter { it.softwareOnly || !it.hardwareAccelerated }
                if (software.isEmpty()) {
                    CodecSelection(
                        selected = all.map { it.name },
                        fellBack = true,
                        reason = "无软件解码器，已回退全部（${all.size} 个）",
                    )
                } else {
                    // 明确 softwareOnly 的排前；既非硬解也非软解的「未知」排后
                    val ordered = software.sortedByDescending { it.softwareOnly }
                    CodecSelection(
                        selected = ordered.map { it.name },
                        fellBack = false,
                        reason = "软解 ${ordered.size} 个",
                    )
                }
            }
        }
    }
}
