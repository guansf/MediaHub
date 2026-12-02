package com.example.mediahub.core.player

/**
 * 线路清晰度。真实配置里线路名五花八门（「线路1」「蓝光」「4K高清」「超清VIP」），
 * 统一识别成一档，才能在换线路时按清晰度优先而不是按配置顺序。
 *
 * rank 越大越清晰。UNKNOWN 排最后，作为「无信息」处理：
 * 不做降级推断，避免把不知名线路误判成低清。
 */
enum class Quality(val rank: Int, val label: String) {
    UHD4K(5, "4K"),
    BLURAY(4, "蓝光"),
    FHD(3, "1080P"),
    HD(2, "720P"),
    SD(1, "标清"),
    UNKNOWN(0, "未知"),
    ;

    companion object {
        /**
         * 从线路名/fLag 里识别清晰度。
         * 判定顺序从高到低遍历，避免「超高清」被「高清」先命中。
         */
        fun detect(text: String): Quality {
            if (text.isBlank()) return UNKNOWN
            val s = text.lowercase()
            return when {
                s.contains("4k") || s.contains("2160") || s.contains("uhd") -> UHD4K
                s.contains("蓝光") || s.contains("bluray") || s.contains("bl-ray") ||
                    s.contains("remux") -> BLURAY
                s.contains("1080") || s.contains("fhd") || s.contains("超高清") ||
                    s.contains("超清") -> FHD
                s.contains("720") || s.contains("高清") || s.contains("hd") -> HD
                s.contains("标清") || s.contains("sd") || s.contains("480") ||
                    s.contains("360") || s.contains("流畅") -> SD
                else -> UNKNOWN
            }
        }
    }
}
