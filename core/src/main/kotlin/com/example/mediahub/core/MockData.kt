package com.example.mediahub.core

import com.example.mediahub.core.player.CandidateCodec
import com.example.mediahub.core.player.PlayCandidate
import com.example.mediahub.core.player.Quality
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** 内置 mock 数据，让"列频道 → 显示节目单 → 播放"完全离线可验证。 */
object MockData {

    private const val PACKAGE = "com.example.mediahub"
    private const val LOCAL_VIDEO = "android.resource://$PACKAGE/raw/testclip"

    fun mockPlaylist(): String = """
        #EXTM3U
        #EXTINF:-1 tvg-id="CCTV1" tvg-name="CCTV1综合" group-title="央视频道" catchup="default" catchup-source="$LOCAL_VIDEO?playseek={(b)yyyyMMddHHmmss}-{(e)yyyyMMddHHmmss}",CCTV-1 综合
        $LOCAL_VIDEO
        #EXTINF:-1 tvg-id="CCTV5" tvg-name="CCTV5体育" group-title="央视频道",CCTV-5 体育
        $LOCAL_VIDEO
        #EXTINF:-1 tvg-id="HUNAN" tvg-name="湖南卫视" group-title="卫视频道",湖南卫视
        $LOCAL_VIDEO
        #EXTINF:-1 tvg-id="TEST" tvg-name="测试频道" group-title="测试",本地测试源
        $LOCAL_VIDEO
    """.trimIndent()

    /** TXT 订阅源：分组行 + `频道名,地址1#地址2` 多线路。 */
    fun mockPlaylistTxt(): String = """
        央视频道,#genre#
        CCTV1综合,$LOCAL_VIDEO#http://lines.example.com/cctv1.m3u8
        CCTV5体育,$LOCAL_VIDEO
        卫视频道,#genre#
        湖南卫视,$LOCAL_VIDEO
        测试,#genre#
        测试频道,$LOCAL_VIDEO
    """.trimIndent()

    /** JSON 订阅源：对齐 TVBoxOS 归一化后的分组结构。 */
    fun mockPlaylistJson(): String = """
        [
          {"group":"央视频道","channels":[
            {"name":"CCTV1综合","urls":["$LOCAL_VIDEO","http://lines.example.com/cctv1.m3u8"],"logo":""},
            {"name":"CCTV5体育","urls":["$LOCAL_VIDEO"]}
          ]},
          {"group":"卫视频道","channels":[
            {"name":"湖南卫视","urls":["$LOCAL_VIDEO"]}
          ]},
          {"group":"测试","channels":[
            {"name":"测试频道","urls":["$LOCAL_VIDEO"]}
          ]}
        ]
    """.trimIndent()

    /**
     * HLS 真流订阅源：Apple 官方公开测试流（master.m3u8，多码率），用于真机验证
     * HlsMediaSource 解封装链路。保留一个本地频道作对照，证明同一界面可混播。
     */
    fun mockPlaylistHls(): String = """
        #EXTM3U
        #EXTINF:-1 tvg-id="HLSDEMO" tvg-name="HLS测试流" group-title="真流测试",HLS测试流(Apple)
        https://devstreaming-cdn.apple.com/videos/streaming/examples/img_bipbop_adv_example_fmp4/master.m3u8
        #EXTINF:-1 tvg-id="TEST" tvg-name="本地对照" group-title="真流测试",本地对照
        $LOCAL_VIDEO
    """.trimIndent()

    /** 生成当天的 XMLTV，节目从 08:00 起每 4 小时一档，任何时候打开都有节目单。 */
    fun mockEpgXml(): String {
        val base = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())

        val starts = listOf("080000", "120000", "160000", "200000", "210000")
        val stops = listOf("120000", "160000", "200000", "210000", "235959")
        fun channel(id: String, display: String, titles: List<String>): String = buildString {
            append("<channel id=\"$id\"><display-name lang=\"zh\">$display</display-name></channel>")
            titles.take(5).forEachIndexed { i, title ->
                append("<programme start=\"${base}${starts[i]} +0800\" stop=\"${base}${stops[i]} +0800\" channel=\"$id\">")
                append("<title lang=\"zh\">$title</title>")
                append("</programme>")
            }
        }

        return buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
            append("<tv generator=\"MediaHub-Mock\">")
            append(channel("CCTV1", "CCTV-1 综合", listOf("早间新闻", "午间新闻", "下午剧场", "新闻联播", "晚间剧场")))
            append(channel("CCTV5", "CCTV-5 体育", listOf("体育晨报", "赛事直播", "体坛快讯", "晚间赛事", "体育之夜")))
            append(channel("HUNANTV", "湖南卫视", listOf("晨间剧场", "午间资讯", "电视剧场", "黄金档", "深夜剧场")))
            append("</tv>")
        }
    }

    /**
     * JSON 格式 EPG（对象映射 shape），覆盖今天/明天/后天三天，用于验证日期切换。
     * 每个频道每天 5 档节目，从 08:00 起每 3 小时一档。
     */
    fun mockEpgJson(): String {
        val tz = TimeZone.getTimeZone("GMT+8")
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply { timeZone = tz }
        val dayStart = Calendar.getInstance(tz).apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val schedule = mapOf(
            "CCTV1" to listOf("早间新闻", "午间新闻", "下午剧场", "新闻联播", "晚间剧场"),
            "CCTV5" to listOf("体育晨报", "赛事直播", "体坛快讯", "晚间赛事", "体育之夜"),
            "HUNANTV" to listOf("晨间剧场", "午间资讯", "电视剧场", "黄金档", "深夜剧场"),
        )
        val dayLabels = listOf("", "·次日", "·第三日")

        val body = schedule.entries.joinToString(",") { (channelId, titles) ->
            val items = buildList {
                for (day in 0..2) {
                    titles.forEachIndexed { i, title ->
                        val start = dayStart + day * 86_400_000L + 8 * 3_600_000L + i * 3 * 3_600_000L
                        add(
                            """{"start":"${fmt.format(Date(start))}",""" +
                                """"end":"${fmt.format(Date(start + 3 * 3_600_000L))}",""" +
                                """"title":"$title${dayLabels[day]}"}"""
                        )
                    }
                }
            }
            "\"$channelId\":[${items.joinToString(",")}]"
        }
        return "{$body}"
    }

    /**
     * 换线容错演练用的候选列表（已编码，供 Intent 传参）。
     *
     * 三条线路按清晰度倒序，正好构成一条完整故障链：
     * 1. 坏链（本机 1 号端口无人监听）→ 必然连接失败，触发自动换线
     * 2. 防盗链端点（校验 Referer）→ 请求头生效才能拿到内容，同时验证 headers 贯通
     * 3. 内置 raw 视频 → 兜底，保证演练最终能播
     *
     * [guardedUrl] 由 App 内的回环探针提供（每次端口不同），
     * 这样校验端和播放器在同一台设备上，不受电脑防火墙与 adb 端口映射稳定性影响。
     */
    fun mockFailoverCandidates(guardedUrl: String): String = CandidateCodec.encode(
        listOf(
            PlayCandidate(
                title = "换线演练",
                url = "http://127.0.0.1:1/dead.m3u8",
                lineFlag = "线路1(坏链)",
                quality = Quality.UHD4K,
            ),
            PlayCandidate(
                title = "换线演练",
                url = guardedUrl,
                lineFlag = "线路2(防盗链)",
                headers = mapOf(
                    "Referer" to "https://mediahub.local/",
                    "User-Agent" to "MediaHub-Drill/1.0",
                ),
                quality = Quality.FHD,
            ),
            PlayCandidate(
                title = "换线演练",
                url = LOCAL_VIDEO,
                lineFlag = "线路3(本地)",
                quality = Quality.HD,
            ),
        )
    )
}
