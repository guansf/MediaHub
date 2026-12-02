package com.example.mediahub.core.player

import com.example.mediahub.core.parse.ParseMode

/**
 * 一条可播放候选。同一集内容的多条线路解析完就是多个 candidate。
 * 播放器失败时按 [com.example.mediahub.core.player.FailoverPlanner] 的顺序换下一条。
 *
 * 独立于任何播放器实现：安卓端 Media3、桌面端 mpv 都消费同一个结构。
 */
data class PlayCandidate(
    val title: String,
    val url: String,
    val lineFlag: String = "",
    val headers: Map<String, String> = emptyMap(),
    val parseMode: ParseMode = ParseMode.DIRECT,
    val via: String = "",
    val quality: Quality = Quality.UNKNOWN,
) {
    /** 失败去重键。同一 URL 出现在两条线路上仍算两次尝试（UA/Referer 可能不同）。 */
    val key: String get() = "$lineFlag|$url"
}

/** 失败原因归类，用于日志取证与换线策略决策。 */
enum class FailureKind(val label: String) {
    NETWORK("网络不可达"),
    HTTP("HTTP 错误"),
    DECODE("解码失败"),
    TIMEOUT("超时"),
    UNKNOWN("未知"),
    ;

    companion object {
        /**
         * 按异常信息归类。Media3 的 PlaybackException.errorCode 在 core 层不可见，
         * 所以这里只做字符串判断，平台层可传入更精确的 kind。
         */
        fun classify(message: String?): FailureKind {
            val m = message?.lowercase().orEmpty()
            return when {
                m.isEmpty() -> UNKNOWN
                "timeout" in m || "timed out" in m -> TIMEOUT
                "ssl" in m || "connect" in m || "network" in m || "unable to connect" in m -> NETWORK
                "404" in m || "403" in m || "http" in m || "not found" in m -> HTTP
                "decoder" in m || "decode" in m || "codec" in m || "unsupported" in m -> DECODE
                else -> UNKNOWN
            }
        }
    }
}
