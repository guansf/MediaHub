package com.example.mediahub

import android.util.Log
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import com.example.mediahub.core.player.CodecPreference
import com.example.mediahub.core.player.DecodeMode

/**
 * Media3 解码器选择器：先取系统按 mime 过滤/排序后的候选，再按当前解码模式筛选。
 *
 * 关键：必须在 DEFAULT 的结果上过滤，而不是自己从 MediaCodec.getCodecInfos 造列表 ——
 * 后者没有按 mime / secure / mandatory 做匹配，塞给 renderer 会导致格式不支持。
 */
class DecoderSelector(
    private val modeProvider: () -> DecodeMode,
) : MediaCodecSelector {

    /**
     * 每个 mime 上次打印过的「模式 + 选中结果」签名。
     *
     * Media3 在播放/重建时会反复查询解码器（循环短片 25 秒能查上百次），
     * 每次都打日志会把 logcat buffer 刷满，把播放状态和错误日志挤掉 ——
     * 真机排障时反而看不到关键信息。只在结果变化时打印。
     */
    private val lastLogged = java.util.concurrent.ConcurrentHashMap<String, String>()

    override fun getDecoderInfos(
        mimeType: String,
        mandatory: Boolean,
        prefersSecurePlayback: Boolean,
    ): List<MediaCodecInfo> {
        val all = MediaCodecSelector.DEFAULT.getDecoderInfos(mimeType, mandatory, prefersSecurePlayback)
        if (all.isEmpty()) return all

        val candidates = all.map { info -> CodecProbe.candidate(info.name) }
        val mode = modeProvider()
        val selection = CodecPreference.select(candidates, mode)

        // 按 core 选中的顺序映射回 Media3 的真实对象
        val byName = all.associateBy { it.name }
        val ordered = selection.selected.mapNotNull { byName[it] }

        // 只在「模式 + 选中结果」变化时打印，避免重复查询刷屏
        val signature = "${mode.label}|${ordered.joinToString(",") { it.name }}"
        if (lastLogged.put(mimeType, signature) != signature) {
            Log.i(
                PlayerActivity.TAG,
                "[CHECK] codec select mime=$mimeType mode=${mode.label} " +
                    "picked=${ordered.map { it.name }} fellBack=${selection.fellBack} reason=${selection.reason}",
            )
        }
        return ordered
    }
}
