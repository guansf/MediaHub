package com.example.mediahub.core.epg

import com.example.mediahub.core.config.Json
import com.example.mediahub.core.live.ChannelNormalizer
import com.example.mediahub.core.model.Channel
import com.example.mediahub.core.model.Program
import java.io.StringReader
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import javax.xml.parsers.DocumentBuilderFactory
import org.xml.sax.InputSource

/**
 * 节目单仓库：XMLTV 与 JSON 两种源统一解析成 (频道 → 节目列表)。
 *
 * 支持两种输入格式：
 * - XMLTV：`<programme channel start stop><title>`
 * - JSON：`{"CCTV1":[{"start","end","title"}]}` 或
 *   `[{"channel":"CCTV1","programs":[{...}]}]`（TVBox 生态两种都出现过）
 *
 * 多日排期：节目单里同频道会跨多天返回，[programsFor] 的 dayOffset 按自然日切片，
 * 供 UI 做「今天/明天/后天」切换。
 *
 * 生产版应流式解析避免几十 MB 的 XML 撑爆电视盒子，MVP 版先把链路跑通。
 */
class EpgRepository {

    private val cache = mutableMapOf<String, List<Program>>()

    /** 已加载的排期覆盖的自然日（yyyy-MM-dd），升序。 */
    private var loadedDays: List<String> = emptyList()

    private var parsed: Map<String, List<Program>> = emptyMap()

    // ---------- 解析入口 ----------

    /** 自动识别 XMLTV / JSON 并加载。识别失败时保留空排期，不抛异常打断 UI。 */
    fun load(text: String) {
        val trimmed = text.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        val result = when {
            trimmed.startsWith("<") -> parseXmltv(trimmed)
            trimmed.startsWith("{") || trimmed.startsWith("[") -> parseJsonEpg(trimmed)
            else -> emptyMap()
        }
        apply(result)
    }

    fun parseXmltv(xml: String): Map<String, List<Program>> {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = false
        val doc = factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
        val programmes = doc.getElementsByTagName("programme")
        val result = mutableMapOf<String, MutableList<Program>>()

        for (i in 0 until programmes.length) {
            val node = programmes.item(i)
            val attrs = node.attributes ?: continue
            val channel = attr(attrs, "channel") ?: continue
            val start = attr(attrs, "start")?.let(::parseXmltvTime) ?: continue
            val stop = attr(attrs, "stop")?.let(::parseXmltvTime) ?: continue
            val title = node.childNodes.let { children ->
                (0 until children.length).firstNotNullOfOrNull { j ->
                    val child = children.item(j)
                    if (child.nodeName == "title") child.textContent?.trim() else null
                }
            } ?: "未知节目"

            result.getOrPut(ChannelNormalizer.normalize(channel)) { mutableListOf() }
                .add(Program(channel, title, start, stop))
        }
        result.forEach { (_, list) -> list.sortBy { it.start } }
        return result
    }

    /**
     * JSON 节目单。兼容两种 shape：
     * - 对象映射：`{"CCTV1":[{"start":"2026-11-29 20:00","end":"...","title":"新闻联播"}]}`
     * - 数组列表：`[{"channel":"CCTV1","programs":[...]}]` / `[{"name":"CCTV1","list":[...]}]`
     *
     * 时间字段兼容 `yyyy-MM-dd HH:mm[:ss]`、`yyyyMMddHHmmss`、ISO8601、epoch 秒/毫秒。
     */
    fun parseJsonEpg(json: String): Map<String, List<Program>> {
        val root = try {
            Json.parse(json)
        } catch (_: Exception) {
            return emptyMap()
        }
        val result = mutableMapOf<String, MutableList<Program>>()

        fun addChannel(rawName: String, list: List<Any?>) {
            if (rawName.isBlank()) return
            val key = ChannelNormalizer.normalize(rawName)
            val bucket = result.getOrPut(key) { mutableListOf() }
            for (item in list) {
                val obj = Json.asObject(item)
                val title = Json.str(obj["title"]).ifEmpty { Json.str(obj["name"]) }.ifEmpty { "未知节目" }
                val start = parseFlexibleTime(obj["start"] ?: obj["startTime"] ?: obj["begin"]) ?: continue
                val end = parseFlexibleTime(obj["end"] ?: obj["endTime"] ?: obj["stop"])
                    ?: (start + DEFAULT_DURATION_MS)
                bucket.add(Program(rawName, title, start, end))
            }
        }

        when (root) {
            is Map<*, *> -> {
                // 对象映射；跳过 TVBox 里混在根上的元数据键
                for ((k, v) in root) {
                    val name = k as? String ?: continue
                    if (name in META_KEYS) continue
                    val list = when (v) {
                        is List<*> -> v
                        is Map<*, *> -> Json.asArray(Json.asObject(v)["programs"])
                        else -> emptyList()
                    }
                    addChannel(name, list)
                }
            }
            is List<*> -> {
                for (item in root) {
                    val obj = Json.asObject(item)
                    val name = Json.str(obj["channel"])
                        .ifEmpty { Json.str(obj["channel_name"]) }
                        .ifEmpty { Json.str(obj["name"]) }
                    val list = Json.asArray(obj["programs"])
                        .ifEmpty { Json.asArray(obj["list"]) }
                        .ifEmpty { Json.asArray(obj["programme"]) }
                    addChannel(name, list)
                }
            }
            else -> return emptyMap()
        }
        result.forEach { (_, list) -> list.sortBy { it.start } }
        return result.filterValues { it.isNotEmpty() }
    }

    private fun apply(result: Map<String, List<Program>>) {
        parsed = result
        cache.clear()
        loadedDays = result.values.flatten()
            .map { dayKey(it.start) }
            .distinct()
            .sorted()
    }

    // ---------- 查询 ----------

    val hasSchedule: Boolean get() = parsed.isNotEmpty()

    /** 排期覆盖的日期列表（yyyy-MM-dd），供 UI 做日期切换。 */
    fun availableDays(): List<String> = loadedDays

    /** 不指定日期时返回该频道全部节目，保持与旧调用方兼容。 */
    fun programsFor(channel: Channel): List<Program> {
        cache[channel.id]?.let { return it }
        val hit = ChannelNormalizer.candidates(channel.name)
            .firstNotNullOfOrNull { parsed[it] }
            ?: emptyList()
        cache[channel.id] = hit
        return hit
    }

    /**
     * 按自然日切片。dayOffset=0 今天、1 明天、2 后天，负数表示往前。
     * 无数据返回空列表，UI 显示「暂无节目单」。
     */
    fun programsFor(channel: Channel, dayOffset: Int): List<Program> {
        val all = programsFor(channel)
        if (all.isEmpty()) return emptyList()
        val key = dayKey(todayStart() + dayOffset * DAY_MS)
        return all.filter { dayKey(it.start) == key }
    }

    /** 当天正在播出的节目，没有则返回下一个即将开始的。 */
    fun currentOrNext(channel: Channel, now: Long = System.currentTimeMillis()): Program? {
        val list = programsFor(channel)
        return list.firstOrNull { now in it.start until it.end }
            ?: list.firstOrNull { it.start > now }
    }

    fun clearCache() = cache.clear()

    // ---------- 工具 ----------

    private fun attr(attrs: org.w3c.dom.NamedNodeMap, name: String): String? =
        attrs.getNamedItem(name)?.nodeValue

    private fun parseXmltvTime(value: String): Long? = try {
        val format = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)
        format.timeZone = TZ
        format.parse(value)?.time
    } catch (_: Exception) {
        null
    }

    /** JSON 时间字段宽容解析：数字当 epoch（秒或毫秒自动判别），字符串按多种格式尝试。 */
    private fun parseFlexibleTime(value: Any?): Long? = when (value) {
        is Number -> parseEpoch(value.toLong())
        is String -> parseTimeString(value.trim())
        else -> null
    }

    /** epoch 秒/毫秒自动判别。阈值取 1e11（约 1973 年的毫秒值）。 */
    private fun parseEpoch(n: Long): Long = if (n > 100_000_000_000L) n else n * 1000

    /**
     * 字符串时间先按日期格式解析，再回退 epoch。
     * 顺序不能反：14 位紧凑格式 `20261129210000` 也能 toLong 成功，
     * 若先当 epoch 会变成 1970 年附近的时间，整份节目单时序全乱。
     */
    private fun parseTimeString(s: String): Long? {
        if (s.isEmpty()) return null
        for (pattern in TIME_PATTERNS) {
            try {
                val fmt = SimpleDateFormat(pattern, Locale.US)
                fmt.timeZone = TZ
                fmt.isLenient = false
                return fmt.parse(s)?.time
            } catch (_: Exception) {
                // 试下一种
            }
        }
        return s.toLongOrNull()?.let(::parseEpoch)
    }

    private fun todayStart(): Long {
        val cal = Calendar.getInstance(TZ).apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    private fun dayKey(epochMs: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        fmt.timeZone = TZ
        return fmt.format(epochMs)
    }

    companion object {
        private val TZ: TimeZone = TimeZone.getTimeZone("GMT+8")
        private const val DAY_MS = 24L * 60 * 60 * 1000
        private const val DEFAULT_DURATION_MS = 30L * 60 * 1000

        private val TIME_PATTERNS = listOf(
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd HH:mm",
            "yyyy/MM/dd HH:mm:ss",
            "yyyy/MM/dd HH:mm",
            "yyyyMMddHHmmss",
            "yyyyMMddHHmm",
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd'T'HH:mm",
        )

        /** JSON 根对象上不是频道名的元数据键。 */
        private val META_KEYS = setOf("info", "meta", "version", "generator", "date", "source")
    }
}
