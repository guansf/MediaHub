package com.example.mediahub.core.config

import java.security.MessageDigest

/**
 * 配置仓库：对齐 TVBoxOS 的 ApiConfig 多仓机制。
 *
 * 关键判定（与 TVBox 源码一致）：
 *   - JSON 有 urls 且没有 sites → 多仓集合，urls 里每项是一条线路
 *   - 否则 → 单仓配置，解析 sites/spider/parses/flags/lives
 *
 * 切换线路 = 换 API_URL 重新加载配置，缓存按 URL 的 MD5 命名失效。
 *
 * 两级缓存：
 * - 内存（[cache]）：同一次进程内切线路不重复联网；
 * - 落盘（[store]）：进程死了也还在，网络不通时用它兜底，否则「断网重进」等于什么都没配。
 */
class ConfigRepository(
    private val fetcher: (String) -> String,
    private val store: ConfigBlobStore? = null,
) {
    private val cache = LinkedHashMap<String, AppConfig>()

    var state: ConfigState? = null
        private set

    val activeConfig: AppConfig
        get() = state?.config ?: AppConfig(emptyList())

    val activeLine: ConfigLine?
        get() = state?.activeLine

    /** 加载入口。多仓集合会自动选中第一条线路并递归加载成单仓。 */
    fun load(url: String): ConfigState = loadInternal(url, forceRefresh = false)

    /** 强制刷新（跳过缓存）。 */
    fun reload(url: String): ConfigState = loadInternal(url, forceRefresh = true)

    private fun loadInternal(url: String, forceRefresh: Boolean): ConfigState {
        val key = md5(url)
        val fetched = fetchText(url, key)
        val obj = Json.asObject(Json.parse(JsonComments.normalize(fetched.text)))
        val urls = obj["urls"]
        val sites = obj["sites"]

        return if (urls != null && sites == null) {
            // 多仓集合：存线路列表，选第一条递归加载到单仓
            val lines = Json.asArray(urls).mapNotNull { item ->
                val line = Json.asObject(item)
                val name = Json.str(line["name"])
                val lineUrl = Json.str(line["url"])
                if (name.isNotEmpty() && lineUrl.isNotEmpty()) ConfigLine(name, lineUrl) else null
            }
            val first = lines.firstOrNull()
                ?: return ConfigState(
                    ConfigKind.COLLECTION, url, emptyList(), null, AppConfig(emptyList()), fetched.fromCache,
                )
            switchLineInternal(lines, first, forceRefresh, sourceUrl = url, upstreamFromCache = fetched.fromCache)
        } else {
            // 单仓配置
            val config = parseConfig(obj)
            cache[key] = config
            ConfigState(ConfigKind.SINGLE, url, emptyList(), null, config, fetched.fromCache).also { state = it }
        }
    }

    /** 切换到指定线路。返回切换后的状态。 */
    fun switchLine(index: Int): ConfigState {
        val current = state ?: throw IllegalStateException("config not loaded")
        if (index !in current.lines.indices) {
            throw IndexOutOfBoundsException("line index $index out of range (${current.lines.size} lines)")
        }
        return switchLineInternal(current.lines, current.lines[index], forceRefresh = false, sourceUrl = current.sourceUrl)
    }

    fun switchLineByName(name: String): ConfigState {
        val current = state ?: throw IllegalStateException("config not loaded")
        val line = current.lines.firstOrNull { it.name == name }
            ?: throw NoSuchElementException("line not found: $name")
        return switchLineByNameInternal(line)
    }

    private fun switchLineByNameInternal(line: ConfigLine): ConfigState {
        val current = state ?: throw IllegalStateException("config not loaded")
        return switchLineInternal(current.lines, line, forceRefresh = false, sourceUrl = current.sourceUrl)
    }

    private fun switchLineInternal(
        lines: List<ConfigLine>,
        line: ConfigLine,
        forceRefresh: Boolean,
        sourceUrl: String,
        upstreamFromCache: Boolean = false,
    ): ConfigState {
        val key = md5(line.url)
        val inMemory = if (!forceRefresh) cache[key] else null
        val effective: AppConfig
        val fromCache: Boolean
        if (inMemory != null) {
            effective = inMemory
            fromCache = upstreamFromCache
        } else {
            val fetched = fetchText(line.url, key, upstreamFromCache)
            effective = parseConfig(Json.asObject(Json.parse(JsonComments.normalize(fetched.text)))).also { cache[key] = it }
            fromCache = fetched.fromCache || upstreamFromCache
        }
        return ConfigState(
            kind = ConfigKind.COLLECTION,
            sourceUrl = sourceUrl,
            lines = lines,
            activeLine = line,
            config = effective,
            fromCache = fromCache,
        ).also { state = it }
    }

    /** 一次取文本的结果：正文 + 它是不是从落盘缓存里捡回来的。 */
    private class Fetched(val text: String, val fromCache: Boolean)

    /**
     * 取配置原文：先走网络，成功就顺手落盘；网络失败才回头看落盘缓存。
     *
     * [skipNetwork] 为真表示上游已经确定这一趟是离线的（多仓集合本身来自缓存），
     * 直接读缓存，省一次注定超时的等待 —— 弱网下这十几秒用户是实打实在等的。
     */
    private fun fetchText(url: String, key: String, skipNetwork: Boolean = false): Fetched {
        if (!skipNetwork) {
            try {
                val text = fetcher(url)
                // 落盘失败不影响本次加载：缓存是加分项，不是前置条件
                runCatching { store?.write(key, text) }
                return Fetched(text, fromCache = false)
            } catch (e: Exception) {
                val cached = store?.read(key) ?: throw e
                return Fetched(cached, fromCache = true)
            }
        }
        val cached = store?.read(key)
            ?: throw IllegalStateException("离线状态且没有可用缓存：$url")
        return Fetched(cached, fromCache = true)
    }

    private fun parseConfig(obj: Map<String, Any?>): AppConfig {
        val sites = Json.asArray(obj["sites"]).mapNotNull { item ->
            val s = Json.asObject(item)
            val key = Json.str(s["key"])
            val api = Json.str(s["api"])
            if (key.isEmpty() || api.isEmpty()) null else Site(
                key = key,
                name = Json.str(s["name"]).ifEmpty { key },
                type = Json.int(s["type"]),
                api = api,
                ext = Json.str(s["ext"]),
                searchable = Json.bool(s["searchable"]),
                filterable = Json.bool(s["filterable"]),
                playerType = Json.int(s["playerType"]),
                signature = Json.str(s["signature"]),
            )
        }
        return AppConfig(
            sites = sites,
            // 配置自报的名字：写了就用它当「配置源」显示名，没写由调用方按地址推导
            title = Json.str(obj["name"]).ifEmpty { Json.str(obj["title"]) },
            spider = Json.str(obj["spider"]),
            parses = Json.asArray(obj["parses"]).map { Json.str(it) },
            flags = Json.asArray(obj["flags"]).map { Json.str(it) },
            lives = Json.asArray(obj["lives"]).map { Json.str(it) },
            // keySet 既可以是内嵌对象，也可以是字符串形式的 JSON，两种都接
            keySet = obj["keySet"]?.let { if (it is String) Json.parse(it) else it },
        )
    }

    /** 清空缓存。 */
    fun clearCache() = cache.clear()

    val cachedKeys: Set<String> get() = cache.keys.toSet()

    companion object {
        fun md5(input: String): String {
            val bytes = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
            return bytes.joinToString("") { "%02x".format(it) }
        }
    }
}
