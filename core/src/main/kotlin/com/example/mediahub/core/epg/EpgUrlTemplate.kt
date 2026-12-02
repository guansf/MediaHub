package com.example.mediahub.core.epg

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * EPG 订阅地址的占位符展开。
 *
 * TVBox 生态的 EPG 源通常写成 `http://epg.com/{name}.xml?date={date}`，
 * 宿主需在请求前把频道名、日期展开成实际 URL。此前本项目只做响应体解析，
 * URL 模板层缺失，导致真实 EPG 源接不进来。
 *
 * 支持的占位符（大小写敏感，与 TVBox 约定一致）：
 * - `{name}` / `{channel}` —— 频道名，做 URL 编码
 * - `{date}`               —— yyyy-MM-dd
 * - `{yyyy}` `{MM}` `{dd}` —— 日期各部分
 * - `{time}`               —— yyyyMMddHHmmss 紧凑格式
 *
 * 纯字符串处理，不碰网络，可在 JVM 单测完整覆盖。
 */
object EpgUrlTemplate {

    private val TZ: TimeZone = TimeZone.getTimeZone("GMT+8")

    /**
     * @param template 含占位符的 URL 模板
     * @param channelName 频道名（原始名，展开时做 URL 编码）
     * @param dateMillis 日期时间戳，默认当前时间
     * @return 展开后的 URL；未知占位符原样保留，便于排查配置错误
     */
    @JvmStatic
    @JvmOverloads
    fun expand(
        template: String,
        channelName: String,
        dateMillis: Long = System.currentTimeMillis(),
    ): String {
        val date = Date(dateMillis)
        return template
            .replace("{name}", urlEncode(channelName))
            .replace("{channel}", urlEncode(channelName))
            .replace("{date}", format(date, "yyyy-MM-dd"))
            .replace("{yyyy}", format(date, "yyyy"))
            .replace("{MM}", format(date, "MM"))
            .replace("{dd}", format(date, "dd"))
            .replace("{time}", format(date, "yyyyMMddHHmmss"))
    }

    /** 模板里是否含占位符，供 UI 决定走模板层还是直连。 */
    @JvmStatic
    fun hasPlaceholder(template: String): Boolean =
        PLACEHOLDERS.any { it in template }

    /** URL 编码：保留未保留字符，其余按 UTF-8 百分号编码。 */
    private fun urlEncode(value: String): String = buildString {
        val bytes = value.toByteArray(Charsets.UTF_8)
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            if (c in 'A'.code..'Z'.code || c in 'a'.code..'z'.code ||
                c in '0'.code..'9'.code || c in "-_.~".map { it.code }
            ) {
                append(c.toChar())
            } else {
                append('%').append("%02X".format(c))
            }
        }
    }

    private fun format(date: Date, pattern: String): String {
        val fmt = SimpleDateFormat(pattern, Locale.US)
        fmt.timeZone = TZ
        return fmt.format(date)
    }

    private val PLACEHOLDERS = listOf(
        "{name}", "{channel}", "{date}", "{yyyy}", "{MM}", "{dd}", "{time}",
    )
}
