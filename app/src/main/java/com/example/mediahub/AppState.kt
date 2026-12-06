package com.example.mediahub

import android.content.Context
import com.example.mediahub.core.config.ConfigRepository
import com.example.mediahub.core.config.Json
import com.example.mediahub.core.config.MockConfigSource
import com.example.mediahub.core.dynamic.BundleClassConflicts
import com.example.mediahub.core.dynamic.BundleJarClasses
import com.example.mediahub.core.dynamic.CspResolver
import com.example.mediahub.core.dynamic.DynamicSpider
import com.example.mediahub.core.dynamic.DynamicSpiderAbi
import com.example.mediahub.core.dynamic.JarBlob
import com.example.mediahub.core.dynamic.JarCachePolicy
import com.example.mediahub.core.dynamic.JarClassIndex
import com.example.mediahub.core.dynamic.JarDeliveryParser
import com.example.mediahub.core.dynamic.JarIntegrityException
import com.example.mediahub.core.dynamic.JsSpiderHost
import com.example.mediahub.core.dynamic.KeyRing
import com.example.mediahub.core.dynamic.ScriptEntry
import com.example.mediahub.core.dynamic.ScriptIntegrity
import com.example.mediahub.core.dynamic.ScriptKind
import com.example.mediahub.core.dynamic.SigningKeySet
import com.example.mediahub.core.dynamic.SpiderNetBridge
import com.example.mediahub.core.live.TvBoxConfig
import com.example.mediahub.core.model.Vod
import com.example.mediahub.core.net.NetworkException
import com.example.mediahub.core.net.NetworkPolicy
import com.example.mediahub.core.vod.AssembledSource
import com.example.mediahub.core.vod.SearchService
import com.example.mediahub.core.vod.SourceFactory
import com.example.mediahub.core.vod.SourceTitle
import com.example.mediahub.shim.ShimHttpBridge
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 应用级共享状态：配置仓库 + 源装配（爬虫 + 解析调度）。
 *
 * 三种模式：
 * - DEMO：内置 mock 配置 + 离线爬虫，默认启动，保证无网络时可用
 * - REAL：真实配置 URL → 远程 sites → JSON API 爬虫 → 真实解析接口
 * - DYNAMIC：JS / JAR 动态爬虫，运行时加载脚本或 dex
 *
 * 网络加载方法（loadRealSource / loadDynamicSource）是同步阻塞的，调用方必须在 IO 线程执行。
 */
object AppState {

    /**
     * 第三方垫片的网络桥在这里一次性装好。
     *
     * 装到 object 的 init 而不是某个切源方法里：爬虫 jar 可能在任何一次切源时
     * 第一次碰到 okhttp3 / jsoup，那时再来装桥就会变成「偶发 NoClassDefFoundError」，
     * 排查方向全错。
     */
    init {
        ShimHttpBridge.current = object : ShimHttpBridge.Bridge {
            override fun request(
                method: String,
                url: String,
                headers: Map<String, String>,
                body: String,
                contentType: String,
                timeoutMs: Int,
            ): ShimHttpBridge.ShimResult = AndroidHttp.exchange(
                method, url, headers, body.ifBlank { null }, contentType, timeoutMs,
            )
        }
    }

    /**
     * 配置动态爬虫的网络出口策略。默认 OPEN（演练/回环可用），生产环境应显式收紧：
     * 传入允许的域名集合并按需要求 https。切回 DEMO/演练时传 [NetworkPolicy.Config.OPEN]。
     *
     * 放在这里而不是写死在 init：白名单是部署环境的决定，不是代码常量；
     * 错配宁可让调用方自己负责，也不能让演练服务被自己的白名单挡住。
     */
    fun configureNetworkPolicy(config: NetworkPolicy.Config) {
        NetworkPolicy.configure(config)
    }

    enum class SourceMode { DEMO, REAL, DYNAMIC }

    @Volatile
    var mode: SourceMode = SourceMode.DEMO
        private set

    @Volatile
    var source: AssembledSource = buildDemo()
        private set

    @Volatile
    var searchService: SearchService = SearchService(source.spider)
        private set

    var lastSwitchLog: String = ""
        private set

    val isReal: Boolean get() = mode == SourceMode.REAL && SourceFactory.isReal(source)

    /** 当前真实配置地址（UI 显示用）。 */
    var realConfigUrl: String = ""
        private set

    /**
     * 当前配置源的显示名，如「饭太硬」。
     *
     * 存的是**配置源**这一层，不是解析后锁定的站点名：用户填的是哪份配置，
     * 标题就该说哪份配置。站点名（`🌞光影┃不卡`）只留在日志里 ——
     * 它属于内部实现，出现在标题里会让人以为自己填错了地址。
     *
     * 取值优先级见 [com.example.mediahub.core.vod.SourceTitle.resolve]：
     * 用户手写 > 配置自报 > 地址推导。
     */
    @Volatile
    var sourceTitle: String = ""
        private set

    private var mockRepo: ConfigRepository? = null
    private var realRepo: ConfigRepository? = null

    /** 当前生效的动态爬虫（切源时要关掉它的 JS 线程 / 释放 jar 侧资源）。 */
    private var dynamicSpider: DynamicSpider? = null

    /**
     * 最近一次 csp jar 的取用结果（缓存命中 / 走了几次网络 / 是否用过期缓存兜底）。
     *
     * 暴露出来是为了让「离线兜底」这类结论可以被界面直接读到，而不是只能靠翻日志断言 ——
     * 只写进日志的东西，过一轮就没人能复核了。
     */
    @Volatile
    var lastCspFetch: JarFetcher.Outcome? = null
        private set

    /**
     * 装配 csp_ 站点：TVBox 生态里站点只写 `api: "csp_Xxx"`，爬虫代码在配置层
     * `spider` 字段指向的远端 jar / zip 里。
     *
     * 完整链路（每一环都会在日志里留下证据，因为最终失败时用户只看到「片单为空」）：
     * 1. 解析 `spider` 字段 → 下发地址（可能多个，按顺序试）
     * 2. 取字节：本地缓存命中则完全不联网；否则续传 + 重试下载
     * 3. md5 校验（配置给了就必须对得上，宁可失败也不加载被改过的代码）
     * 4. 是 bundle zip 就拆成若干 jar
     * 5. 类名推导：有类名索引走精确/宽松定位，dex jar 走候选试加载
     * 6. 交给统一装配流程，与本地 jar / JS 走同一条路
     *
     * [ttlMs] 为负表示忽略 TTL 强制重验（仍保留过期缓存兜底）。
     *
     * 同步阻塞，必须在 IO 线程调用。
     */
    fun loadCspSource(
        context: android.content.Context,
        api: String,
        spiderField: String,
        ext: String = "",
        ttlMs: Long = JarCachePolicy.DEFAULT_TTL_MS,
    ): AssembledSource {
        closeDynamic()
        ensureLocalProxy(context)
        SpiderNetBridge.installAll(AndroidHttp)
        val log: (String) -> Unit = { msg -> android.util.Log.i("MediaHub", "[CHECK] $msg") }
        val key = CspResolver.keyOf(api)
            ?: throw fallbackToDemo("不是 csp_ 入口：$api", IllegalStateException("not csp api"))
        val loaded = try {
            openCspHost(context, api, spiderField, ttlMs, log)
        } catch (e: Exception) {
            throw fallbackToDemo(e.message ?: "csp_$key 装配失败", e)
        }
        log("csp host ready: ${loaded.className} catVod=${loaded.catVod} candidateIndex=${loaded.candidateIndex}")
        // 源名要能读出「哪条链路 + 哪个站点名」：出问题时先看标题就知道走的是远程 csp 还是本地 jar
        return finishDynamic(loaded, "CSP(catvod) · $key", ext)
    }

    /**
     * 下载 + 试类，只负责拿到一个能用的 jar 爬虫，不改任何全局状态。
     *
     * 两个调用方善后策略不同：验证入口（[loadCspSource]）失败要回退演示源，
     * 真实配置自动装配（[loadRealSource]）失败只需保留 JSON API 兜底，
     * 所以这一环只抛普通异常，由调用方决定怎么收场。
     */
    private fun openCspHost(
        context: android.content.Context,
        api: String,
        spiderField: String,
        ttlMs: Long,
        log: (String) -> Unit,
    ): JarSpiderHost {
        val key = CspResolver.keyOf(api)
            ?: throw IllegalStateException("不是 csp_ 入口：$api")
        val deliveries = JarDeliveryParser.parse(spiderField)
        if (deliveries.isEmpty()) {
            throw IllegalStateException(
                "csp_$key 缺少可用的 jar：配置里的 spider 字段为『${spiderField.take(60)}』，" +
                    "解析不出任何下发地址",
            )
        }
        log("csp start: api=$api key=$key deliveries=${deliveries.size} -> ${deliveries.joinToString { it.fileName }}")
        log(
            "csp ttl: " + if (ttlMs < 0) "忽略 TTL（强制重验）"
            else "${JarCachePolicy.human(0, ttlMs)}（过期后重新下载，仍保留离线兜底）",
        )

        val store = JarCacheStore.forContext(context)
        // 每次切源顺手打扫一次：孤儿半成品的 key 是地址哈希，地址一变就再也认领不到了
        store.prune(System.currentTimeMillis())
        lastCspFetch = null
        val errors = ArrayList<String>()
        var host: JarSpiderHost? = null

        for (delivery in deliveries) {
            val fetched = try {
                JarFetcher.fetch(store, delivery, ttlMs = ttlMs, log = log)
            } catch (e: Exception) {
                errors += "取 jar 失败 ${delivery.fileName}: ${e.message}"
                log("csp fetch failed: ${delivery.fileName} ${e.message}")
                continue
            }
            val raw = fetched.bytes
            // 配置里的 spider 常伪装成 .jpg（饭太硬就是）：md5 校验整包，加载前剥到真实容器起点，
            // 否则 ZipInputStream / DexClassLoader 都不认这个「图片」。
            val bytes = JarClassIndex.unwrap(raw)
            val md5 = fetched.md5
            lastCspFetch = fetched
            log(
                "csp jar ready: ${delivery.fileName} ${raw.size}B->${bytes.size}B md5=$md5 " +
                    "declared=${delivery.md5.ifBlank { "（无）" }} | ${fetched.describe()}",
            )

            val blobs = try {
                JarClassIndex.splitBundle(bytes).ifEmpty { listOf(JarBlob(delivery.fileName, bytes)) }
            } catch (e: JarIntegrityException) {
                errors += "拆包失败 ${delivery.fileName}: ${e.message}"
                continue
            }
            log("csp bundle: ${blobs.size} jar(s) -> ${blobs.joinToString { it.name }}")

            // 多 jar bundle：先枚举每个 jar 的类名做同名冲突检测，再决定加载策略。
            // 这是加载前的一道闸 —— 撞了宿主垫片或入口类重复，越早拒绝越好，
            // 否则表现是「加载成功但爬到别的站点」，比报错难查得多。
            if (blobs.size > 1) {
                val perJar = blobs.map { blob ->
                    val names = JarSpiderHost.classNamesOf(context, blob.bytes, blob.name)
                    log(
                        "bundle index: ${blob.name} classes=${names.size} " +
                            "spider=${JarClassIndex.spiderClasses(names, 4).ifEmpty { "（无）" }}",
                    )
                    BundleJarClasses(blob.name, names)
                }
                val analysis = BundleClassConflicts.analyze(perJar, key)
                if (analysis.hasFatal) {
                    errors += analysis.fatalMessage()
                    log("bundle conflict fatal: ${analysis.fatalMessage().replace("\n", " ")}")
                    continue
                }
                if (analysis.conflicts.isNotEmpty()) {
                    log("bundle shared classes (共享 loader 后先加载的那份胜出): ${analysis.sharedSummary()}")
                }
                // 有共享类就必须整包共用一个 loader，否则兄弟 jar 的基类彼此不可见
                val shared = BundleClassConflicts.needsSharedLoader(analysis)
                if (shared) {
                    host = try {
                        JarSpiderHost.openBundleCandidates(
                            context = context,
                            jars = blobs.map { it.name to it.bytes },
                            candidates = CspResolver.candidates(key),
                            log = log,
                            vipFlags = source.vipFlags,
                        )
                    } catch (e: Exception) {
                        errors += "bundle 共享加载失败: ${e.message}"
                        log("bundle load failed: ${e.message}")
                        null
                    }
                    if (host != null) break
                    continue
                }
            }

            for (blob in blobs) {
                val names = JarSpiderHost.classNamesOf(context, blob.bytes, blob.name)
                log(
                    "csp index: ${blob.name} classes=${names.size} " +
                        "spider=${JarClassIndex.spiderClasses(names, 4).ifEmpty { "（dex jar，无类名索引）" }}",
                )
                val strict = CspResolver.locate(key, names)
                val lenient = if (strict == null) CspResolver.locateLenient(key, names) else null
                log("csp derive: key=$key strict=${strict ?: "未命中"} lenient=${lenient ?: "未命中"}")

                host = try {
                    if (strict != null || lenient != null) {
                        JarSpiderHost.openBytes(
                            context = context,
                            bytes = blob.bytes,
                            jarName = blob.name,
                            className = strict ?: lenient!!,
                            log = log,
                            vipFlags = source.vipFlags,
                        )
                    } else {
                        // dex jar：类名扫不出来，按推导候选逐个试加载
                        JarSpiderHost.openCandidates(
                            context = context,
                            bytes = blob.bytes,
                            jarName = blob.name,
                            candidates = CspResolver.candidates(key),
                            log = log,
                            vipFlags = source.vipFlags,
                        )
                    }
                } catch (e: Exception) {
                    errors += "${blob.name}: ${e.message}"
                    log("csp load failed: ${blob.name} ${e.message}")
                    null
                }
                if (host != null) break
            }
            if (host != null) break
        }

        return host ?: throw IllegalStateException(
            "csp_$key 装配失败，已试 ${deliveries.size} 个下发地址：\n" + errors.joinToString("\n"),
        )
    }

    /** 动态源装配的公共尾段：init → 建 spider → 挂到 source。 */
    private fun finishDynamic(abi: DynamicSpiderAbi, spiderName: String, ext: String): AssembledSource {
        // 站点 ext 由调用方决定（catvod 示例需要多带一个回环 POST 端点做自检）
        val effectiveExt = ext.ifBlank { "api=$DEMO_DYNAMIC_API" }
        try {
            abi.init(effectiveExt)
        } catch (e: Exception) {
            throw fallbackToDemo("init 失败：${e.message}", e)
        }

        val spider = DynamicSpider(abi, spiderName, { msg -> android.util.Log.i("MediaHub", "[CHECK] $msg") })
        // site 置空：动态源没有配置里的站点概念，留着会让日志把旧站点的 api 报出来误导排查
        val assembled = source.copy(spider = spider, site = null)
        source = assembled
        searchService = SearchService(spider)
        dynamicSpider = spider
        mode = SourceMode.DYNAMIC
        lastSwitchLog = "dynamic source ready name=$spiderName ref=${(abi as? JarSpiderHost)?.jarFile?.name ?: "-"} ext=$effectiveExt"
        android.util.Log.i("MediaHub", "[CHECK] $lastSwitchLog")
        return assembled
    }

    /** 动态演示默认打的采集站接口（第九轮已验证真机可达，只读片单不带播放源）。 */
    const val DEMO_DYNAMIC_API = "https://api.ffzyapi.com/api.php/provide/vod/"

    /** jar 缓存概况（UI 与日志用）。 */
    fun jarCacheStats(context: android.content.Context): String =
        JarCacheStore.forContext(context).stats()

    /** 清空 jar 缓存，返回删除的文件数。 */
    fun clearJarCache(context: android.content.Context): Int =
        JarCacheStore.forContext(context).clearAll()

    /** 是否已经走过完整初始化。四个一级页都会进 App，不能每进一次就把真源重置成演示源。 */
    @Volatile
    private var initialized = false

    /**
     * 启动：加载内置演示源（纯本地，无网络）。
     *
     * 默认幂等：首页、直播、点播、设置都可能各自触发一次初始化；真源已经恢复后再
     * `init()` 一次会把 source 打回演示源，表现为「换个 Tab 片单就没了」。
     * 显式 [force] 只给「清除配置源，回到演示源」这种真要重置的入口用。
     */
    fun init(force: Boolean = false) {
        if (initialized && !force) return
        synchronized(this) {
            if (initialized && !force) return
            closeDynamic()
            val repo = ConfigRepository({ url -> MockConfigSource.fetch(url) })
            val state = repo.load(MockConfigSource.ROOT_URL)
            mockRepo = repo
            source = SourceFactory.assemble(state.config, http = null)
            searchService = SearchService(source.spider)
            mode = SourceMode.DEMO
            realConfigUrl = ""
            sourceTitle = ""
            applyKeySet(state.config.keySet)
            initialized = true
            android.util.Log.i(
                "MediaHub",
                "[CHECK] config loaded kind=${state.kind} lines=${state.lineCount} active=${state.activeLine?.name} sites=${state.config.sites.size} mode=DEMO",
            )
        }
    }

    /** 当前配置下发的密钥集合；换配置后密钥环要重建，否则新钥不生效、撤销也不生效。 */
    private var configuredKeySet: Any? = null

    private var keyRing: KeyRing? = null

    private fun applyKeySet(keySet: Any?) {
        configuredKeySet = keySet
        keyRing = null
    }

    /**
     * 密钥环：内置信任根（assets/signing_keys.json）+ 配置下发的数据密钥。
     *
     * 演示模式没有真实配置源，退回 `signing_keys_issued.json` 模拟「配置下发」，
     * 日志里会写明 `source=demo-asset`，免得把演示数据当成真实分发链的证据。
     * 构建失败不抛：拿不到钥时验签必然失败，由调用点按「拒绝执行」处理即可，
     * 不该因为密钥文件缺失就把整个源加载打断。
     */
    fun keyRing(context: android.content.Context): KeyRing {
        keyRing?.let { return it }
        val ring = KeyRing()
        val log: (String) -> Unit = { android.util.Log.i("MediaHub", "[CHECK] $it") }

        val roots = runCatching {
            readAsset(context, "signing_keys.json").let { SigningKeySet.parseRoots(it) }
        }.getOrElse { e ->
            log("signing roots unreadable: ${e.javaClass.simpleName}")
            emptyList()
        }
        ring.addRoots(roots)
        log("signing roots: n=${roots.size} ids=${roots.joinToString(",") { "${it.keyId}@${it.fingerprint()}" }}")

        val issuedValue = configuredKeySet ?: runCatching {
            log("signing keySet source=demo-asset")
            Json.parse(readAsset(context, "signing_keys_issued.json"))
        }.getOrElse { e ->
            log("signing keySet unreadable: ${e.javaClass.simpleName}")
            null
        }

        if (issuedValue != null) {
            val parsed = SigningKeySet.parseKeySet(issuedValue)
            val report = ring.install(parsed.entries)
            log(
                "signing keySet: accepted=${report.accepted} revoked=${report.revoked} " +
                    "rejected=${report.rejected.map { "${it.keyId}(${it.reason})" }} " +
                    "errors=${parsed.errors} ring=${ring.size}",
            )
        }

        keyRing = ring
        return ring
    }

    private fun readAsset(context: android.content.Context, path: String): String =
        context.assets.open(path).use { String(it.readBytes(), Charsets.UTF_8) }

    /**
     * 切换到真实源。同步网络请求，必须在 IO 线程调用。
     * 成功后 spider/dispatcher 整体重建；失败抛异常，调用方决定回退。
     *
     * [context] 给了就把配置原文落盘：网络不通时用上次那份兜底，
     * 否则「杀进程 + 断网重进」会直接掉回演示源。
     */
    fun loadRealSource(url: String, context: android.content.Context? = null): AssembledSource {
        closeDynamic()
        val repo = ConfigRepository({ u -> fetchVodConfigText(u) }, context?.let { AppConfigCache(it) })
        val state = try {
            repo.load(url)
        } catch (e: Exception) {
            throw NetworkException("加载真实配置失败: $url (${e.message})", e)
        }
        lastConfigFromCache = state.fromCache
        val assembled = SourceFactory.assemble(
            state.config,
            http = AndroidHttp,
            log = { android.util.Log.i("MediaHub", "[CHECK] $it") },
        )
        // 没有任何能直连的采集接口时，才轮到 csp：点播能力全在远端 spider jar 里（影视仓就是这套）。
        // 判据用 assembled.site == null 而不是「site 是 csp_」——pickSite 现在只认 http(s) 采集接口，
        // csp_ 永远不会被选成 site，按旧条件写会永远不触发。
        val cspSites = state.config.sites.filter {
            it.api.startsWith(CspResolver.PREFIX, ignoreCase = true)
        }
        val cspPick = if (
            context != null && cspSites.isNotEmpty() && state.config.spider.isNotBlank() &&
            assembled.site == null
        ) {
            autoLoadCsp(context, cspSites, state.config.spider)
        } else null
        val autoSpider = cspPick?.first
        val effective = if (cspPick != null) {
            assembled.copy(spider = cspPick.first, site = cspPick.second)
        } else {
            assembled
        }
        // 到这里还没有 site，说明配置里一个能直连的采集接口都没有（全是 csp_ 脚本爬虫
        // 或 JS 站点），csp 也没装配起来。此时不能把 JsonApiSpider 留下——它会拿
        // `csp_Xxx` 当域名去拼 URL，UI 报 `bad url: csp_Xxx?ac=videolist`，用户根本
        // 看不出是配置不支持。直接抛人话，让点播页红字说清原因并保留原源。
        if (effective.site == null) {
            val why = if (cspSites.isNotEmpty() && state.config.spider.isNotBlank()) {
                "这份配置的 ${cspSites.size} 个爬虫站点都装不起来：jar 能下载但站点没有可播放的实现，" +
                    "或者初始化就失败了。详细原因见日志里的 csp skip / csp auto failed。"
            } else {
                SourceFactory.explainUnsupported(state.config)
            }
            android.util.Log.i("MediaHub", "[CHECK] real source unsupported: $why")
            throw IllegalStateException(why)
        }
        realRepo = repo
        source = effective
        searchService = SearchService(effective.spider)
        mode = SourceMode.REAL
        realConfigUrl = url
        sourceTitle = SourceTitle.resolve(
            url = url,
            override = context?.let { VodSourceStore.get(it).customName() }.orEmpty(),
            configTitle = state.config.title,
        )
        applyKeySet(state.config.keySet)
        if (state.fromCache) {
            android.util.Log.i(
                "MediaHub",
                "[CHECK] config offline fallback: 网络不可用，启用上次落盘的配置缓存 url=$url sites=${state.config.sites.size}",
            )
        }
        val msg = "real source loaded url=$url sites=${state.config.sites.size} " +
            "parses=${state.config.parses.size} flags=${state.config.flags} " +
            "spider=${effective.spider.name} cspAuto=${autoSpider != null} " +
            "resolvers=${effective.dispatcher.resolverNames} fromCache=${state.fromCache}"
        lastSwitchLog = msg
        android.util.Log.i("MediaHub", "[CHECK] $msg")
        return effective
    }

    /**
     * 拉点播配置原文。
     *
     * 和直播源一样，TVBox 订阅常玩两套把戏：只认 `okhttp` 系列 UA，以及把 JSON
     * 伪装成图片下发。所以这里先取字节、再走 [TvBoxConfig.extractJson] 剥图解 base64；
     * 解不出就当普通文本交给下游（纯 JSON 配置也能正常走）。
     *
     * 不能用 [AndroidHttp.get]：它按 charset 把响应读成字符串，图片配置读出来是乱码，
     * JSON 解析必然失败——真机表现就是「配置加载成功但 sites=0」。
     */
    private fun fetchVodConfigText(url: String): String {
        var lastError: Exception? = null
        for (headers in VOD_CONFIG_UA_ATTEMPTS) {
            val ua = headers["User-Agent"] ?: "default"
            try {
                val bytes = AndroidHttp.download(url, headers = headers, timeoutMs = 20_000)
                val text = TvBoxConfig.extractJson(bytes) ?: String(bytes, Charsets.UTF_8)
                // 只有拿到带站点/线路/直播关键字的正文才算成功：
                // UA 不对时服务器可能回 200 + 导航页，那种内容解析下去必然是空配置。
                if (text.contains("\"sites\"") || text.contains("\"urls\"") || text.contains("\"lives\"")) {
                    android.util.Log.i("MediaHub", "[CHECK] config payload ok ua=$ua bytes=${bytes.size} text=${text.length}")
                    return text
                }
                android.util.Log.i("MediaHub", "[CHECK] config payload not recognized ua=$ua bytes=${bytes.size} text=${text.length}")
            } catch (e: Exception) {
                lastError = e
                android.util.Log.i("MediaHub", "[CHECK] config fetch failed ua=$ua err=${e.javaClass.simpleName}: ${e.message}")
            }
        }
        throw lastError ?: IllegalStateException("配置内容里没有 sites/urls/lives：$url")
    }

    /** TVBox 订阅的 UA 尝试链：客户端 UA 优先，浏览器 UA 兜底。 */
    private val VOD_CONFIG_UA_ATTEMPTS: List<Map<String, String>> = listOf(
        mapOf("User-Agent" to "okhttp/3.15.0"),
        emptyMap(),
    )

    /**
     * 真实配置自动装配 csp 爬虫。
     *
     * 不能只取配置里的第一个 csp 站：TVBox 订阅把这些站点按用途混在一起，排在前面的常见
     * 「片单 / 直播 / 音乐」这类**纯列表**站（饭太硬第一个就是 `csp_DouDouGuard 片单`），
     * 它们只实现首页和分类，条目 id 是 `msearch:###名称###海报`，详情和播放得靠搜索去别的站找 ——
     * 挑中它，界面上片单有内容，点进去却永远是空的。
     *
     * 所以这里按「疑似影视站优先」的顺序试几个，用 [DynamicSpiderAbi.supportsVideo] 做结构自检
     * （类上有没有覆写 detailContent / playerContent），第一个通过的才装。上限 [MAX_CSP_PROBE] 个，
     * 避免配置里几十个站全试一遍把首屏拖成几十秒。
     */
    private fun autoLoadCsp(
        context: android.content.Context,
        sites: List<com.example.mediahub.core.config.Site>,
        spiderField: String,
    ): Pair<DynamicSpider, com.example.mediahub.core.config.Site>? {
        val log: (String) -> Unit = { msg -> android.util.Log.i("MediaHub", "[CHECK] $msg") }
        val candidates = cspCandidates(sites)
        if (candidates.isEmpty()) return null
        ensureLocalProxy(context)
        SpiderNetBridge.installAll(AndroidHttp)
        var tried = 0
        for (site in candidates) {
            if (tried >= MAX_CSP_PROBE) {
                log("csp probe stop: 已试 $tried 个站，剩下的留到手动切换")
                break
            }
            tried++
            val host = try {
                openCspHost(context, site.api, spiderField, JarCachePolicy.DEFAULT_TTL_MS, log)
            } catch (e: Exception) {
                // 装配失败不改变当前源：日志里有完整原因，用户可以换个配置再试
                log("csp auto failed: site=${site.name} api=${site.api} err=${e.javaClass.simpleName}: ${e.message}")
                continue
            }
            // 结构自检放在 init 之前：既省掉一次联网初始化，也不会把纯列表站装上去
            if (!host.supportsVideo()) {
                log("csp skip: site=${site.name} class=${host.className} 无详情/播放实现（纯列表站）")
                runCatching { host.close() }
                continue
            }
            try {
                host.init(site.ext)
                val dynamic = DynamicSpider(host, "CSP · ${site.name}", log)
                dynamicSpider = dynamic
                log(
                    "csp auto ready: site=${site.name} api=${site.api} " +
                        "class=${host.className} catVod=${host.catVod} tried=$tried",
                )
                return dynamic to site
            } catch (e: Exception) {
                log("csp init failed: site=${site.name} err=${e.javaClass.simpleName}: ${e.message}")
                runCatching { host.close() }
            }
        }
        SpiderNetBridge.installAll(null)
        log("csp auto failed: ${candidates.size} 个候选站里没有可播放的（已试 $tried 个）")
        return null
    }

    /**
     * csp 站点的尝试顺序。
     *
     * 纯列表站（片单/直播/音乐/短视/看球…）排到最后：它们就算装配成功也点不开内容，
     * 试一次就是白花几百毫秒。名字里带 4K/不卡/多线/秒播 这类字样的往前放，
     * 这是 TVBox 圈里标注「能直连播放」的通用写法。
     */
    private fun cspCandidates(
        sites: List<com.example.mediahub.core.config.Site>,
    ): List<com.example.mediahub.core.config.Site> {
        val skipHints = listOf(
            "片单", "直播", "看球", "回放", "音乐", "短视", "小说", "教学",
            "磁力", "推送", "MV", "演唱会", "课堂", "教育", "急救", "预告片", "盘搜", "搜搜", "云盘",
        )
        val likeHints = listOf("4K", "不卡", "多线", "秒播", "港剧", "外剧", "动漫", "热播", "荐片", "影")
        return sites
            .filter { it.api.startsWith(CspResolver.PREFIX, ignoreCase = true) }
            .map { site ->
                val name = site.name
                val bad = skipHints.any { name.contains(it, ignoreCase = true) }
                val score = if (bad) -100 else likeHints.count { name.contains(it, ignoreCase = true) }
                site to score
            }
            // sortedByDescending 是稳定排序：同分的保持配置原顺序
            .sortedByDescending { it.second }
            .map { it.first }
    }

    /** 自动装配最多试几个 csp 站。 */
    private const val MAX_CSP_PROBE = 8

    /**
     * 进程内唯一的本地反代服务。
     *
     * 为什么必须在 App 起来时就跑：spider jar 的 `playerContent` 会把播放地址改写成
     * `http://127.0.0.1:<port>/proxy?do=m3u8&url=...`，端口取自宿主。宿主没起服务，
     * jar 拿到的就是无效端口（实测 127.0.0.1:-1），播放器必然报错；
     * 而且它还会自己往 9978 探一次，探不到就退回直链或干脆失败。
     */
    private var localProxy: LoopbackProbeServer? = null

    /** 起本地反代（幂等）。App 启动和每次装配 csp 前都调一次，保证端口已注册。 */
    fun ensureLocalProxy(context: android.content.Context) {
        val server = localProxy ?: LoopbackProbeServer(context.applicationContext).also {
            localProxy = it
        }
        server.start()
    }

    /** 最近一次真实源加载是否靠落盘缓存兜底（界面据此提示「离线」）。 */
    @Volatile
    var lastConfigFromCache: Boolean = false
        private set

    // ── 启动自动恢复 ──
    // 直播源在 MainActivity 同步解析 raw 还原；点播源的原文缓存在 AppConfigCache，
    // loadRealSource 本身就会"网络优先、失败读缓存"，所以只要启动时调一次即可。
    // 用 CompletableDeferred 去重：MainActivity 发起，点播页/线路页等待，避免重复联网。
    private val restoreLock = Any()
    private var restoreDeferred: CompletableDeferred<Unit>? = null

    /**
     * 进程启动后触发一次点播真实源恢复。地址来自 [VodSourceStore]，未配置则什么都不做。
     * 幂等：多次调用只有第一次真正发起；失败也在 finally 里 complete，不让等待方卡死。
     */
    fun startRestore(context: Context) {
        val url = VodSourceStore.get(context).url()
        if (url.isBlank()) return
        synchronized(restoreLock) {
            if (restoreDeferred != null) return
            val signal = CompletableDeferred<Unit>()
            restoreDeferred = signal
            CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
                try {
                    loadRealSource(url, context.applicationContext)
                    android.util.Log.i(
                        "MediaHub",
                        "[CHECK] vod source auto restored url=$url mode=$mode",
                    )
                } catch (e: Exception) {
                    // 失败保持演示源，绝不因为一次坏恢复把首页/点播页搞崩
                    android.util.Log.e(
                        "MediaHub",
                        "[CHECK] vod source auto restore failed url=$url err=${e.message}",
                    )
                    // 网络问题留着地址（下次联网还能恢复）；配置本身不支持就清掉：
                    // 留着它每次启动都失败，地址栏还写着这份配置，看着像「配了但没生效」。
                    if (e !is NetworkException) {
                        VodSourceStore.get(context).clear()
                        android.util.Log.i(
                            "MediaHub",
                            "[CHECK] vod source address cleared: 配置不受支持，避免下次启动重复失败",
                        )
                    }
                } finally {
                    signal.complete(Unit)
                }
            }
        }
    }

    /**
     * 等待启动恢复完成，超时返回 false。点播页进第一屏片单前调用，
     * 避免"恢复还没好就按演示源拉了一遍片单"。
     */
    suspend fun awaitRestore(timeoutMs: Long = 8000): Boolean {
        val signal = synchronized(restoreLock) { restoreDeferred } ?: return false
        if (!signal.isCompleted && withTimeoutOrNull(timeoutMs) { signal.await() } == null) return false
        return isReal
    }

    /** 切回演示源。 */
    fun switchToDemo() {
        init(force = true)
        android.util.Log.i("MediaHub", "[CHECK] source switched back to DEMO")
    }

    /**
     * 装配动态源：JS 脚本或 JAR 的 dex，运行时加载后接入同一套 Spider 接口。
     * 同步阻塞，必须在 IO 线程调用。
     *
     * 加载失败会抛异常让 UI 显示原因，并且**回退到演示源**：
     * 否则 source 还指着刚被 close 掉的脚本，用户点刷新永远是空片单，比报错更难排查。
     */
    fun loadDynamicSource(context: android.content.Context, entry: ScriptEntry): AssembledSource {
        closeDynamic()
        // 脚本的网络出口：GET 与 POST 都要挂上，catvod 采集站的搜索大量走表单 POST
        SpiderNetBridge.installAll(AndroidHttp)

        val log: (String) -> Unit = { msg -> android.util.Log.i("MediaHub", "[CHECK] $msg") }
        val abi: DynamicSpiderAbi = try {
            when (entry.kind) {
                ScriptKind.JS -> {
                    val assetPath = entry.ref.removePrefix("assets://").trimStart('/')
                    val script = context.assets.open(assetPath).use { input ->
                        String(input.readBytes(), Charsets.UTF_8)
                    }
                    // 站点配置了 sha256 就先验摘要再执行：assets 内置脚本通常不声明，
                    // 远程下发的脚本必须声明，否则中间人替换后仍能回宿主发请求。
                    val digest = ScriptIntegrity.verify(script, entry.sha256)
                    log("js script loaded: $assetPath ${script.length} chars sha256=${digest.take(12)} declared=${entry.sha256.ifBlank { "none" }}")
                    // 声明了签名就必须验过才执行。与 sha256 的分工：摘要在同一份配置里，
                    // 配置源被拿下就能连摘要一起换；签名只能由持私钥的签发方产生。
                    if (entry.signature.isNotBlank()) {
                        val ring = keyRing(context)
                        val check = ring.verify(script, entry.signature)
                        log(
                            "js signature: ${check.describe()} " +
                                "keyId=${(check as? com.example.mediahub.core.dynamic.SignatureCheck.Ok)?.keyId ?: "-"} ring=${ring.size}",
                        )
                        check.throwIfFailed()
                    }
                    JsSpiderHost(script = script, scriptName = assetPath, log = log, limits = entry.limits)
                }
                ScriptKind.JAR -> JarSpiderHost.open(
                    context = context,
                    jarRef = entry.ref,
                    className = entry.className,
                    log = log,
                    // catvod 的 playerContent 要这份名单判断「要不要走解析」
                    vipFlags = source.vipFlags,
                )
                // Python 走 Chaquopy 模块导入：内置脚本在 src/main/python 里直接 getModule，
                // 配置指向 assets 的才解压到 filesDir 再 import。
                ScriptKind.PY -> PythonSpiderHost.open(
                    context = context,
                    scriptRef = entry.ref,
                    ext = entry.ext,
                    log = log,
                    limits = entry.limits,
                    fromAssets = entry.origin.startsWith("assets://"),
                )
            }
        } catch (e: Exception) {
            throw fallbackToDemo("加载失败：${e.message}", e)
        }

        // 站点 ext 由调用方决定（catvod 示例需要多带一个回环 POST 端点做自检）
        // 源名要能看出走的是哪套契约：原生 ABI 与 catvod 垫片在界面上必须是两个名字，
        // 否则出问题时连「这到底是哪条链路」都判断不了
        val spiderName = when {
            entry.kind == ScriptKind.JS -> "JS 动态源"
            entry.kind == ScriptKind.PY -> "PY 动态源"
            (abi as? JarSpiderHost)?.catVod == true -> "JAR(catvod) 动态源"
            else -> "JAR 动态源"
        }
        return finishDynamic(abi, spiderName, entry.ext)
    }

    /** 关闭动态爬虫并撤掉脚本网络出口。切任何源都要先调，避免旧脚本继续跑。 */
    private fun closeDynamic() {
        dynamicSpider?.close()
        dynamicSpider = null
        SpiderNetBridge.installAll(null)
    }

    /**
     * 动态源装配失败的统一善后：撤掉网络出口、重建演示源，再抛给 UI 显示。
     * 重建是必须的——此时当前源的 spider 已被 close，不清掉会让后续所有请求静默失败。
     */
    private fun fallbackToDemo(reason: String, cause: Throwable): IllegalStateException {
        SpiderNetBridge.installAll(null)
        runCatching { init(force = true) }
        android.util.Log.e("MediaHub", "[CHECK] dynamic source failed: $reason，已回退演示源")
        return IllegalStateException(reason, cause)
    }

    fun dynamicLabel(): String = when (mode) {
        SourceMode.DYNAMIC -> source.spider.name
        else -> ""
    }

    fun lines(): List<Pair<String, String>> {
        val repo = if (mode == SourceMode.REAL) realRepo else mockRepo
        return repo?.state?.lines?.map { it.name to it.url } ?: emptyList()
    }

    fun activeLineName(): String {
        val repo = if (mode == SourceMode.REAL) realRepo else mockRepo
        return repo?.state?.activeLine?.name ?: "(未加载)"
    }

    fun sites(): List<String> = when (mode) {
        SourceMode.REAL -> source.site?.let { listOf(it.name) } ?: emptyList()
        SourceMode.DEMO -> mockRepo?.activeConfig?.sites?.map { it.name } ?: emptyList()
        // 动态源没有配置里的 site 概念，名字取自脚本 spider 自身
        SourceMode.DYNAMIC -> listOf(source.spider.name)
    }

    /**
     * 收藏/追剧的站点标识。
     *
     * 必须区分站点：采集站的 `vod_id` 都是小整数，不同站的 `id=1` 是两部不同的片。
     * 只用 vodId 做键的话，换源之后点开收藏会播到另一部剧，而且不报错。
     *
     * 用配置里的 `Site.key` 而不是名字：名字会改（「主站」→「主站(新)」），改了就等于丢收藏。
     * 演示源与动态源没有配置站点，分别用固定串和脚本名。
     */
    fun siteKey(): String = when (mode) {
        SourceMode.REAL -> source.site?.let { it.key.ifBlank { it.name } }?.takeIf { it.isNotBlank() } ?: "real"
        SourceMode.DEMO -> "demo"
        SourceMode.DYNAMIC -> source.spider.name.ifBlank { "dynamic" }
    }

    fun flags(): List<String> = source.vipFlags

    fun lineCount(): Int {
        val repo = if (mode == SourceMode.REAL) realRepo else mockRepo
        return repo?.state?.lineCount ?: 0
    }

    /**
     * 切换线路。演示源走 mockRepo，真实源走 realRepo（影视仓配置里的 urls[] 多仓集合）。
     *
     * 同步阻塞：真实源的线路指向另一份远程配置，走的是 [AndroidHttp]，可能联网。
     * 调用方必须在 IO 线程；失败直接抛异常，此时 source/searchService 仍是切换前的，
     * 不会把 App 留在一个「界面说切了、实际没切」的中间态。
     */
    fun switchLine(index: Int): String {
        val repo = when (mode) {
            SourceMode.REAL -> realRepo
            SourceMode.DEMO -> mockRepo
            SourceMode.DYNAMIC -> throw IllegalStateException("动态源没有线路列表，无法切换")
        } ?: throw IllegalStateException("config not loaded (mode=$mode)")
        val before = activeLineName()
        val state = repo.switchLine(index)
        // 真实配置要带真网络重建 spider，否则线路切了还是拿不到片单。
        val assembled = SourceFactory.assemble(
            state.config,
            http = if (mode == SourceMode.REAL) AndroidHttp else null,
        )
        source = assembled
        searchService = SearchService(assembled.spider)
        applyKeySet(state.config.keySet)
        val msg = "line switch: $before -> ${state.activeLine?.name} mode=$mode " +
            "sites=${state.config.sites.size} flags=${state.config.flags}"
        lastSwitchLog = msg
        android.util.Log.i("MediaHub", "[CHECK] $msg")
        return msg
    }

    fun catalog(): List<Vod> = source.spider.homeContent()

    private fun buildDemo(): AssembledSource {
        val repo = ConfigRepository({ url -> MockConfigSource.fetch(url) })
        val state = repo.load(MockConfigSource.ROOT_URL)
        return SourceFactory.assemble(state.config, http = null)
    }
}
