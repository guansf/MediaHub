package com.example.mediahub.core.live

import com.example.mediahub.core.model.CatchupRule
import com.example.mediahub.core.model.Program
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 回看/时移 URL 拼接。对齐 TVBoxOS LivePlayActivity.buildCatchupUrl：
 *  - 无 source 且 URL 含 /PLTV/：走默认 `?playseek=start-end`
 *  - 有 source：展开 {utc}/{utcend}/{(b)fmt}/{(e)fmt} 占位符
 *    - type=default：source 展开后直接作为完整地址
 *    - 否则：先按 replace 正则改写 URL，再拼接 source（已有 query 用 &）
 */
object CatchupResolver {

    private const val DEFAULT_REPLACE = "/PLTV/,/TVOD/"
    private val gmt8 = TimeZone.getTimeZone("GMT+8")
    // 形如 {utc} {utcend} {(b)yyyyMMddHHmmss} {(e)HHmmss}
    private val tokenPattern = Regex("\\{[^}]*\\}")

    /** 判断一个节目是否可回看：结束时间已过，且频道具备回看能力。 */
    fun canCatchup(channelUrl: String, rule: CatchupRule?, programEnd: Long, now: Long = System.currentTimeMillis()): Boolean {
        if (programEnd > now) return false
        if (rule == null) return channelUrl.contains("/PLTV/")
        if (rule.source.isEmpty()) return channelUrl.contains("/PLTV/")
        if (rule.regex.isEmpty()) return true
        return try {
            channelUrl.contains(rule.regex) || Regex(rule.regex).containsMatchIn(channelUrl)
        } catch (_: Exception) {
            false
        }
    }

    /** 拼出回看地址；无法回看时返回 null。 */
    fun buildUrl(playUrl: String, program: Program, rule: CatchupRule?): String? {
        if (playUrl.isEmpty()) return null

        if (rule == null || rule.source.isEmpty()) {
            if (!playUrl.contains("/PLTV/")) return null
            val source = "?playseek=" + fmt(program.start, "yyyyMMddHHmmss") +
                "-" + fmt(program.end, "yyyyMMddHHmmss")
            return append(playUrl, DEFAULT_REPLACE, source)
        }

        val source = expandTokens(rule.source, program)
        // type=default 或 source 本身是完整地址（含协议）时，直接作为回看地址返回
        if (rule.type.equals("default", ignoreCase = true) || isAbsolute(source)) return source
        return append(playUrl, rule.replace, source)
    }

    private fun append(url: String, replace: String, source: String): String {
        var replay = url
        val parts = replace.split(",", limit = 2)
        if (parts.size == 2 && parts[0].isNotEmpty()) {
            replay = try {
                replay.replace(Regex(parts[0]), parts[1])
            } catch (_: Exception) {
                replay
            }
        }
        var tail = source
        val queryIndex = replay.indexOf('?')
        if (queryIndex >= 0 && queryIndex < replay.length - 1) tail = tail.replace("?", "&")
        return replay + tail
    }

    private fun isAbsolute(url: String): Boolean =
        listOf("http://", "https://", "rtmp://", "rtsp://").any { url.startsWith(it, ignoreCase = true) }

    private fun expandTokens(source: String, program: Program): String =
        tokenPattern.replace(source) { match -> formatTag(match.value.removePrefix("{").removeSuffix("}"), program) }

    private fun formatTag(tag: String, program: Program): String {
        if (tag.startsWith("utcend")) return (program.end / 1000).toString()
        if (tag.startsWith("utc")) return (program.start / 1000).toString()
        val bracket = tag.indexOf(')')
        if (tag.startsWith("(b") && bracket >= 0) return fmt(program.start, tag.substring(bracket + 1))
        if (tag.startsWith("(e") && bracket >= 0) return fmt(program.end, tag.substring(bracket + 1))
        return ""
    }

    private fun fmt(time: Long, pattern: String): String {
        if (pattern == "timestamp") return (time / 1000).toString()
        return try {
            SimpleDateFormat(pattern, Locale.US).apply { timeZone = gmt8 }.format(Date(time))
        } catch (_: Exception) {
            ""
        }
    }
}
