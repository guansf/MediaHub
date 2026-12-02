package com.example.mediahub.core.live

/**
 * 遥控器数字键跳频道的缓冲区。
 *
 * 电视盒子的习惯是连按数字输入频道号：按「1」「0」「1」跳 101 频道。
 * 这个逻辑与平台无关（不碰 KeyEvent、不碰 UI），放 core 里可完整单测，
 * Activity 只负责把按键数字喂进来，到时间调用 [expire] 清空。
 */
class RemoteChannelInput {

    private val buffer = StringBuilder()
    private var lastInputAt = 0L

    /**
     * 追加一个数字键（0-9）。
     * @param now 当前时间，用于超时判定
     * @param timeoutMs 两次按键间隔超过此值则视为新的一串输入
     * @return 清空后重开的标志（供 UI 判断是否需要重置提示）
     */
    fun appendDigit(digit: Int, now: Long = System.currentTimeMillis(), timeoutMs: Long = DEFAULT_TIMEOUT_MS): Boolean {
        require(digit in 0..9) { "数字键必须是 0-9，实际 $digit" }
        val expired = buffer.isNotEmpty() && now - lastInputAt > timeoutMs
        if (expired) buffer.setLength(0)
        buffer.append(digit)
        lastInputAt = now
        return expired
    }

    /** 当前输入串，未输入时为空。 */
    fun peek(): String = buffer.toString()

    /**
     * 把输入串解析成频道列表下标（0-based）。
     * 频道号按 1 开始计数：输入 1 → 第 1 个频道（下标 0）；输入 101 → 下标 100。
     * 超出 [channelCount] 或输入为空返回 null。
     */
    fun resolveIndex(channelCount: Int): Int? {
        if (buffer.isEmpty() || channelCount <= 0) return null
        val number = buffer.toString().toIntOrNull() ?: return null
        if (number < 1 || number > channelCount) return null
        return number - 1
    }

    fun clear() {
        buffer.setLength(0)
        lastInputAt = 0L
    }

    /** 供 Activity 定时调用：距上次输入超时则清空，避免「1」过很久再按「0」拼成 10。 */
    fun expire(now: Long = System.currentTimeMillis(), timeoutMs: Long = DEFAULT_TIMEOUT_MS) {
        if (buffer.isNotEmpty() && now - lastInputAt > timeoutMs) clear()
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 1_500L
    }
}
