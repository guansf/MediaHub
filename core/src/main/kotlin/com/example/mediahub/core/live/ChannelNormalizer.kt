package com.example.mediahub.core.live

/**
 * 频道名归一化：订阅源里的名字和 EPG 里的名字往往对不上，
 * 这里是两者之间那道"缝"，TVBox 原生的模糊匹配就是干这件事。
 */
object ChannelNormalizer {

    private val aliases = mapOf(
        "CCTV1综合" to "CCTV1",
        "CCTV-1综合" to "CCTV1",
        "中央1台" to "CCTV1",
        "CCTV2财经" to "CCTV2",
        "CCTV5体育" to "CCTV5",
        "CCTV5+体育赛事" to "CCTV5+",
        "湖南卫视" to "HUNANTV",
        "浙江卫视" to "ZJTV",
    )

    private val suffixWords = listOf("高清", "超清", "标清", "HD", "FHD", "频道", "直播")

    fun normalize(raw: String): String {
        var s = raw.trim().uppercase()
        for (w in suffixWords) s = s.replace(w, "", ignoreCase = true)
        s = s.replace(Regex("[\\s\\-—_·（）()【】\\[\\]]"), "")
        return aliases[s] ?: s
    }

    /** 依次尝试多个候选名，命中即返回对应的 EPG 数据。 */
    fun candidates(raw: String): List<String> = listOf(raw.trim(), normalize(raw)).distinct()
}
