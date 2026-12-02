package com.example.mediahub.core.player

/**
 * 视频解码方式。
 *
 * - AUTO：跟随系统默认（Media3 通常会硬解优先，解码失败再回退软解）
 * - HARDWARE：只用硬件解码器；无硬解时不回退，交给换线/重试机制处理
 * - SOFTWARE：优先系统软件解码器；无软解时回退到任意可用解码器并提示
 *
 * 说明：这里不引入 ffmpeg 等第三方软解库 —— 公共 Maven 没有对应 artifact，
 * 官方 release 也没有预编译 native 库可下载。软解用的是 Android 系统内置的
 * 软件 codec（如 OMX.google.* / c2.android.*），minSdk 26 即可通过
 * android.media.MediaCodecInfo.isSoftwareOnly() 精确判定。
 */
enum class DecodeMode(val label: String) {
    AUTO("自动"),
    HARDWARE("硬解"),
    SOFTWARE("软解"),
    ;

    companion object {
        fun fromLabel(label: String): DecodeMode =
            entries.firstOrNull { it.label == label } ?: AUTO
    }
}
