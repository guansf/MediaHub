package com.example.mediahub

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import com.example.mediahub.core.player.CodecCandidate
import com.example.mediahub.core.player.CodecPreference

/**
 * 用 Android 框架层 API 精确判定解码器的软/硬属性。
 *
 * Media3 自己的 MediaCodecInfo 只暴露 name / mimeType，没有 isHardwareAccelerated，
 * 所以要回到 android.media.MediaCodecInfo 取权威标志；框架读不到时（罕见 ROM 差异）
 * 用 core 的命名规则兜底，宁可判成软解也不把未知实现误当硬解。
 */
object CodecProbe {

    private val byName: Map<String, CodecCandidate> by lazy {
        val map = mutableMapOf<String, CodecCandidate>()
        try {
            val infos: Array<MediaCodecInfo> = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
            for (info in infos) {
                if (info.isEncoder) continue
                val name = info.name
                val (hardware, software) = probe(info)
                map[name] = CodecCandidate(name, hardwareAccelerated = hardware, softwareOnly = software)
            }
        } catch (t: Throwable) {
            android.util.Log.w(PlayerActivity.TAG, "[CHECK] codec probe failed: ${t.message}")
        }
        map
    }

    /**
     * 返回 (hardware, software)。
     *
     * 注意：isHardwareAccelerated() / isSoftwareOnly() 是 **API 29** 才有的方法，
     * 在 Android 9 及以下直接调用会抛 NoSuchMethodError（真机实测踩过）。
     * 所以这里必须做版本门槛 + 异常兜底，低版本退回命名规则推导：
     * 名字不像软解的一律按硬解处理，宁可把未知实现算作硬解，也不让它同时满足两个条件。
     */
    private fun probe(info: MediaCodecInfo): Pair<Boolean, Boolean> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val softwareOnly = info.isSoftwareOnly
                return (info.isHardwareAccelerated && !softwareOnly) to softwareOnly
            } catch (t: Throwable) {
                // 个别 ROM 声明了 API 却没实现，同样退回命名规则
                android.util.Log.w(PlayerActivity.TAG, "[CHECK] codec api unavailable: ${info.name} ${t.message}")
            }
        }
        val soft = CodecPreference.guessSoftwareOnly(info.name)
        return (!soft) to soft
    }

    fun candidate(name: String): CodecCandidate =
        byName[name] ?: CodecCandidate(
            name = name,
            hardwareAccelerated = false,
            softwareOnly = CodecPreference.guessSoftwareOnly(name),
        )

    /** 供 CHECK 日志输出，便于真机核对实际拿到的解码器清单。 */
    fun describe(): String = byName.values.joinToString(",") {
        "${it.name}[${if (it.hardwareAccelerated) "HW" else if (it.softwareOnly) "SW" else "?"}]"
    }
}
