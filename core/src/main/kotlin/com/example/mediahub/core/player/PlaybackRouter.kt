package com.example.mediahub.core.player

import com.example.mediahub.core.parse.ProxyLocal

/**
 * 播放源类型识别。core 只判定"该用什么容器解封装"，平台层据此选 Media3 的
 * HlsMediaSource / ProgressiveMediaSource 或桌面的 mpv 参数。
 */
enum class SourceType {
    HLS,        // m3u8，需要 HLS 解封装
    PROGRESSIVE,// 普通 mp4/mp3 等，走默认 MediaSource
    UNKNOWN,    // rtmp/rtsp 等，交给外部播放器
}

object PlaybackRouter {

    fun detect(url: String): SourceType {
        // proxyLocal 地址的真实类型藏在 query 的 type 参数里，path 恒为 /proxy。
        // 不先解一层的话，m3u8 会被当成 progressive，播放器拿 HLS 文本当视频流，
        // 表现为「反代通了但播不出来」，极难定位。
        val proxyReq = ProxyLocal.parseQuery(url.substringAfter('?', ""))
        if (proxyReq != null) {
            return when (proxyReq.type) {
                "m3u8" -> SourceType.HLS
                "key", "media", "ts" -> SourceType.PROGRESSIVE
                else -> detectDirect(proxyReq.url)
            }
        }
        return detectDirect(url)
    }

    private fun detectDirect(url: String): SourceType {
        val path = url.substringBefore("?").substringBefore("#")
        return when {
            path.contains(".m3u8", ignoreCase = true) -> SourceType.HLS
            path.startsWith("rtmp", ignoreCase = true) || path.startsWith("rtsp", ignoreCase = true) -> SourceType.UNKNOWN
            path.startsWith("android.resource") ||
                path.contains(".mp4", ignoreCase = true) ||
                path.contains(".mkv", ignoreCase = true) ||
                path.contains(".mp3", ignoreCase = true) -> SourceType.PROGRESSIVE
            else -> SourceType.PROGRESSIVE
        }
    }

    /** 断点续播的进度键：同一个 URL 复用同一份进度。 */
    fun progressKey(url: String): String = "mediahub.progress." + url.hashCode().toString()
}
