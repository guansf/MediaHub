package com.example.mediahub.core

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
}
