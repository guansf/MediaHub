package com.example.mediahub

import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope

import com.example.mediahub.core.dynamic.JarCachePolicy
import com.example.mediahub.core.dynamic.JarDelivery
import com.example.mediahub.core.dynamic.JarIntegrity
import com.example.mediahub.core.dynamic.RetryPolicy
import com.example.mediahub.core.dynamic.ScriptEntry
import com.example.mediahub.core.dynamic.ScriptKind
import com.example.mediahub.core.favorite.Favorite
import com.example.mediahub.core.history.WatchRecord
import com.example.mediahub.core.model.Vod

import com.example.mediahub.core.player.CandidateCodec
import com.example.mediahub.core.player.PlayCandidate
import com.example.mediahub.core.player.Quality
import com.example.mediahub.core.vod.CatalogCache
import com.example.mediahub.core.vod.CatalogLoad
import com.example.mediahub.core.vod.CatalogOrigin
import com.example.mediahub.core.vod.SearchOutcome
import com.example.mediahub.core.vod.VodCategory
import com.example.mediahub.core.vod.VodDetail
import com.example.mediahub.core.vod.VodPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 「加载真实源」地址的持久化键：记住上次用的地址，换机器不用重新敲。 */
private const val KEY_REAL_URL = "real_url"

class VodActivity : ComponentActivity() {

    private val spider get() = AppState.source.spider
    private val dispatcher get() = AppState.source.dispatcher
    private val searchService get() = AppState.searchService

    /**
     * 片单快照缓存。断网时能退回上一份列表，但界面会标明"几小时前"，
     * 不把旧列表伪装成刚拉的 —— 片单会随时间变旧，静默顶替比空列表更坑。
     */
    private val catalogCache by lazy { CatalogCache(VodCatalogCache(this)) }

    private var labelState by mutableStateOf("")

    /**
     * 分类表。必须放在 Activity 而不是 Composable 里：它由片单加载顺手刷新，
     * 而片单加载在十几个入口（切源、刷新、演练）都会触发，放 Composable 里会漏刷新。
     */
    private var categoriesState by mutableStateOf<List<VodCategory>>(emptyList())

    private val favStore by lazy { FavoriteStore.get(this) }

    /** 当前站点的收藏。Compose 侧靠这几个 state 重组，不直接读 store。 */
    private var favoritesState by mutableStateOf<List<Favorite>>(emptyList())
    private var favoriteIdsState by mutableStateOf<Set<String>>(emptySet())
    /** 每条收藏的「上次看到哪一集 + 进度」文案，键是 Favorite.key。 */
    private var favoriteNotesState by mutableStateOf<Map<String, String>>(emptyMap())
    /**
     * 真的能续看的收藏（key 集合）。
     *
     * 不能用「有 lastUrl」来判断：「看过」和「还能接着看」是两件事 —— 播完的片
     * 再点「续看」是从头播，用户会以为断点续播坏了。这里以观看记录的 `resumable()` 为准。
     */
    private var resumableFavorites by mutableStateOf<Set<String>>(emptySet())
    /** 其它站点的收藏条数：换源后要解释「收藏怎么少了」，不能让它凭空消失。 */
    private var otherSiteFavorites by mutableStateOf(0)

    /** catvod 演示源用它验证表单 POST（采集站搜索的真实打法），随 Activity 启停。 */
    private val probe by lazy { LoopbackProbeServer(this) }

    override fun onDestroy() {
        probe.stop()
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        labelState = sourceLabel()
        Log.i(TAG, "[CHECK] vod catalog line=${AppState.activeLineName()} mode=${AppState.mode} real=${AppState.isReal}")
        Log.i(TAG, "[CHECK] parsers registered: ${dispatcher.resolverNames}")
        refreshFavorites()

        // 真机端到端验证入口：adb 启动时带 verifyConfigUrl + verifyVodId，
        // 自动加载真实源、取详情、把每条线路第一集过一遍 ParseDispatcher，
        // 全程日志用 [VERIFY] 前缀。不依赖屏幕点击（MIUI 的 input 注入时好时坏）。
        val verifyUrl = intent.getStringExtra("verifyConfigUrl")
        if (!verifyUrl.isNullOrBlank() && savedInstanceState == null) {
            Log.i(TAG, "[VERIFY] auto verify begin config=$verifyUrl")
            lifecycleScope.launch {
                runParseVerification(verifyUrl, intent.getStringExtra("verifyVodId").orEmpty())
            }
        }

        setContent {
            MaterialTheme {
                VodScreen(
                    sourceLabel = labelState,
                    searchHistory = searchService.history,
                    categories = categoriesState,
                    favorites = favoritesState,
                    favoriteIds = favoriteIdsState,
                    favoriteNotes = favoriteNotesState,
                    resumableFavorites = resumableFavorites,
                    otherSiteFavorites = otherSiteFavorites,
                    catalogLoader = { loadCatalog() },
                    onSearch = { keyword -> search(keyword) },
                    onCategoryPage = { category, page -> loadCategoryPage(category, page) },
                    onOpen = { vod -> openDetail(vod) },
                    onToggleFavorite = { vod -> toggleFavorite(vod) },
                    onOpenFavorite = { favorite -> openDetail(favorite.toVod()) },
                    onResumeFavorite = { favorite -> resumeFavorite(favorite) },
                    onRemoveFavorite = { favorite -> removeFavorite(favorite) },
                    onLoadReal = { url -> loadReal(url) },
                    onLoadDynamic = { kind -> loadDynamic(kind) },
                )
            }
        }
    }

    /** 从播放页回来时进度变了，收藏列表里的「看到哪儿」得跟着更新。 */
    override fun onResume() {
        super.onResume()
        refreshFavorites()
    }

    /**
     * 重建收藏相关的三个 state。
     *
     * 只取当前站点的条目：采集站的 vod_id 是各站独立的，别的站的 `id=1` 在这边是另一部片，
     * 混在一起会出现「点开收藏播到别的剧」。被过滤掉的条数单独记下来，界面要给一句说明。
     */
    private fun refreshFavorites() {
        val site = AppState.siteKey()
        val mine = favStore.onSite(site)
        val history = WatchHistoryStore.get(this).all()
        favoritesState = mine
        favoriteIdsState = mine.map { it.vodId }.toSet()
        favoriteNotesState = mine.associate { it.key to favoriteNote(it, history) }
        resumableFavorites = mine.filter { favorite ->
            history.firstOrNull { it.url == favorite.lastUrl }?.resumable() == true
        }.map { it.key }.toSet()
        otherSiteFavorites = favStore.size() - mine.size
        Log.i(
            TAG,
            "[CHECK] favorites site=$site mine=${mine.size} resumable=${resumableFavorites.size} " +
                "other=$otherSiteFavorites total=${favStore.size()}",
        )
    }

    /**
     * 一条收藏的追剧进度文案。
     *
     * 进度本身不存进收藏（两处各存一份必然不一致），而是拿收藏记下的续看地址
     * 去观看记录里精确匹配 —— 观看记录的 key 就是 `progressKey(url)`，同一个 url 必然对得上。
     */
    private fun favoriteNote(favorite: Favorite, history: List<WatchRecord>): String {
        if (!favorite.hasProgress) return "还没看过"
        val record = history.firstOrNull { it.url == favorite.lastUrl }
        val episode = favorite.lastEpisode.ifBlank { "上次那集" }
        val progress = record?.progressLabel() ?: return episode
        // 播完的不要显示「0:00 / 0:05」——那看起来像进度丢了。直接说播完了
        return if ((record.percent() ?: 0) >= 97) "$episode · 已播完" else "$episode · $progress"
    }

    private fun toggleFavorite(vod: Vod): Boolean {
        val site = AppState.siteKey()
        val added = favStore.toggle(vod, site)
        Log.i(
            TAG,
            "[CHECK] favorite ${if (added) "add" else "remove"} site=$site vod=${vod.id} " +
                "name=${vod.name} total=${favStore.size()}",
        )
        refreshFavorites()
        return added
    }

    private fun removeFavorite(favorite: Favorite) {
        favStore.remove(favorite.siteId, favorite.vodId)
        Log.i(
            TAG,
            "[CHECK] favorite remove site=${favorite.siteId} vod=${favorite.vodId} " +
                "name=${favorite.title} total=${favStore.size()}",
        )
        refreshFavorites()
    }

    /**
     * 收藏夹里的「续看」：直接用上次那条可播地址起播。
     *
     * 不再走一遍「拉详情 → 解析线路」——那两个步骤加起来要几秒，而用户点续看就是想接着看。
     * 进度由引擎按 `progressKey(url)` 自动恢复，与从详情页点同一集完全同一条路径。
     */
    private fun resumeFavorite(favorite: Favorite) {
        if (!favorite.hasProgress) return
        Log.i(
            TAG,
            "[CHECK] favorite resume site=${favorite.siteId} vod=${favorite.vodId} " +
                "ep=${favorite.lastEpisode} url=${favorite.lastUrl}",
        )
        startActivity(Intent(this, PlayerActivity::class.java).apply {
            putExtra("name", "${favorite.title} · ${favorite.lastEpisode}")
            putExtra("url", favorite.lastUrl)
            putExtra("kind", "VOD")
        })
    }

    /** 读 assets 里的文本（签名文件等），读不到返回空串由调用方按「未声明签名」处理。 */
    private fun readAssetText(path: String): String = try {
        assets.open(path).use { String(it.readBytes(), Charsets.UTF_8) }.trim()
    } catch (_: Exception) {
        ""
    }

    private fun sourceLabel(): String = when {
        // 源名自身已经带「动态源」语义（JS / JAR / CSP），标题里再拼一次会变成
        // 「动态源 · JAR(catvod) 动态源」，看着像两个源
        // 动态源的名字本身已带来源类型（JS / JAR / CSP），再拼「动态源 ·」会把
        // TopAppBar 撑成两行，把下方列表又挤掉一截
        AppState.mode == AppState.SourceMode.DYNAMIC -> AppState.source.spider.name.removeSuffix(" 动态源")
        AppState.isReal -> "真实源 · ${AppState.source.site?.name ?: "?"}"
        else -> "演示源 · ${AppState.activeLineName()}"
    }

    /**
     * 切到动态爬虫。JS 走 Rhino 执行脚本，JAR 走 DexClassLoader 加载 assets 里的 dex。
     * 三者最终都实现同一个 DynamicSpiderAbi，上层无需区分：
     * - JS / JAR：本工程原生契约
     * - CATVOD：TVBox 生态契约，由宿主垫片 + 适配器接进同一条链路
     */
    private suspend fun loadDynamic(kind: String): String = withContext(Dispatchers.IO) {
        // proxyLocal 演练：把带防盗链的 m3u8 源站包一层反代地址交给播放器。
        // 直连会 403；走反代时由反代带上 Referer 取源站、再改写每行分片 URI，播放器才能播。
        if (kind == "PROXY") return@withContext drillProxy()

        // WebView 嗅探演练：parse 返回的是网页，用真 WebView 加载并嗅探其中的视频请求。
        if (kind == "SNIFF") return@withContext drillSniff()

        // csp 走的不是 ScriptEntry 这条路：它的入口类名要先拿到 jar 才能推出来。
        // 几个 csp* 变体分别验证下发链路的四件能力（缓存命中 / 强制重验 / 断点续传 / 清缓存）。
        // BUNDLE_* 也是 csp 下发链路（只是下发的 zip 里含多个 jar），走同一条 loadCsp。
        if (kind.startsWith("CSP") || kind == "CACHE_CLEAR" || kind.startsWith("BUNDLE_")) {
            return@withContext loadCsp(kind)
        }
        try {
            val entry = when (kind) {
                "JS" -> ScriptEntry(
                    kind = ScriptKind.JS,
                    ref = "assets://spiders/demo_spider.js",
                    origin = "js_demo_spider.js",
                    // 演示签名与脚本一起随包分发（`<脚本>.sig`）。真实部署里这个值来自
                    // 站点配置的 signature 字段，由签发方对脚本正文签出后写进配置。
                    signature = readAssetText("spiders/demo_spider.js.sig"),
                )
                "JAR" -> ScriptEntry(
                    kind = ScriptKind.JAR,
                    ref = "assets://spiders/demo_spider.jar",
                    className = "com.example.mediahub.spider.DemoJarSpider",
                    origin = "jar://demo_spider.jar",
                )
                // TVBox 生态写法：jar 只继承 catvod 的 Spider，不实现任何本工程接口
                "CATVOD" -> {
                    probe.start()
                    ScriptEntry(
                        kind = ScriptKind.JAR,
                        ref = "assets://spiders/catvod_spider.jar",
                        className = "com.example.mediahub.spider.CatVodDemoSpider",
                        // post= 是回环端点：用来证明垫片的表单 POST 真的发出去了
                        ext = "api=${AppState.DEMO_DYNAMIC_API}&post=${probe.postEchoUrl}",
                        origin = "jar://catvod_spider.jar",
                    )
                }
                // Python 爬虫：模块由 Chaquopy 打进 APK（src/main/python），
                // 配置层写的 `py_demo_py_spider` 对应模块 demo_py_spider。
                // api 指向 App 内回环端点，离线可复现；ext 由脚本的 init 解析。
                "PY" -> {
                    probe.start()
                    ScriptEntry(
                        kind = ScriptKind.PY,
                        ref = "demo_py_spider.py",
                        ext = "api=${probe.pyApiUrl}",
                        origin = "py_demo_py_spider",
                    )
                }
                // 自检：两个契约都不实现，应当被点名拒绝
                else -> ScriptEntry(
                    kind = ScriptKind.JAR,
                    ref = "assets://spiders/alien_spider.jar",
                    className = "com.example.mediahub.spider.AlienSpider",
                    origin = "jar://alien_spider.jar",
                )
            }
            Log.i(TAG, "[CHECK] dynamic switch begin kind=${entry.kind} ref=${entry.ref} class=${entry.className}")
            AppState.loadDynamicSource(this@VodActivity, entry)
            labelState = sourceLabel()
            Log.i(TAG, "[CHECK] dynamic source ready label=$labelState")
            "$kind 动态源已加载"
        } catch (e: Exception) {
            Log.e(TAG, "[CHECK] dynamic source failed kind=$kind err=${e.javaClass.simpleName}: ${e.message}")
            labelState = sourceLabel()
            e.message ?: "加载失败"
        }
    }

    /**
     * proxyLocal 本地反代演练。
     *
     * 验证三件事，缺一不可：
     * 1. 直接请求带防盗链的源站会因无 Referer 返回 403（对照组）；
     * 2. 走反代地址后返回 200，证明请求头真的从 query 透传到了源站；
     * 3. 播放器拿到的是 mp4 字节，能真正播出画面（反代没有损坏二进制）。
     *
     * 用 progressive mp4 而不是 m3u8 作演练播放源：m3u8 的 URI 改写由单测
     * （ProxyLocalTest）覆盖，之前一轮也在真机验证过 key/分片走 type=key/media 反代；
     * 这里让「反代通道 + 防盗链」成为一个用户看得见画面、无歧义的成功闭环。
     * 源站与反代都在 App 自己的回环服务里，离线可复现，不受防火墙与 adb reverse 影响。
     */
    private fun drillProxy(): String {
        probe.start()
        val source = probe.guardedUrl // 无 Referer 返回 403 的防盗链源
        val headers = mapOf("Referer" to "https://mediahub.local/", "User-Agent" to "MediaHub-Proxy-Drill/1.0")
        val wrapped = probe.proxyUrl("media", source, headers)
        Log.i(TAG, "[CHECK] proxy drill direct(no headers) url=$source -> expect 403")
        Log.i(TAG, "[CHECK] proxy drill wrapped url=$wrapped")
        // 顺带做一次 m3u8 改写的纯逻辑自检（不参与播放），把改写成什么打到日志里
        val m3u8Sample = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k.bin\"\nseg/0.ts\n"
        Log.i(TAG, "[CHECK] proxy m3u8 rewrite selfcheck: ${com.example.mediahub.core.parse.ProxyLocal.rewriteM3u8(m3u8Sample, probe.proxySourceUrl, probe.proxyBaseUrl, headers).replace("\n", " | ")}")

        val candidate = PlayCandidate(
            title = "proxyLocal 反代演练",
            url = wrapped,
            lineFlag = "本地反代",
            headers = headers,
            quality = Quality.HD,
        )
        startActivity(Intent(this@VodActivity, PlayerActivity::class.java).apply {
            putExtra("name", candidate.title)
            putExtra("candidates", CandidateCodec.encode(listOf(candidate)))
            putExtra("url", candidate.url)
                putExtra("kind", "VOD")
            putExtra("proxyDrill", true)
        })
        return "反代演练已启动：直连 403 → 走反代 200 → mp4 直出画面"
    }

    /**
     * WebView 嗅探演练：走完整的 ParseDispatcher → WebViewSniffResolver 链路。
     *
     * 验证四件事，缺一不可：
     * 1. parse=1 的内容不会被 DIRECT 放过，而是命中 WEBVIEW_SNIFF 解析器；
     * 2. 真 WebView 加载网页后，shouldInterceptRequest 拦到 .mp4 候选（真机日志有据）；
     * 3. onPageFinished 注入的 JS 也回传了 DOM 里的 video/src（双通道）；
     * 4. 选出的直链带 Referer/Cookie 交给播放器，能真正播出画面。
     *
     * 源站是回环服务，网页与 mp4 都在 App 自己进程里，离线可复现。
     */
    private suspend fun drillSniff(): String = withContext(Dispatchers.IO) {
        probe.start()
        val bridge = AndroidSniffBridge(this@VodActivity)
        val dispatcher = com.example.mediahub.core.parse.ParseDispatcher(
            resolvers = listOf(com.example.mediahub.core.parse.WebViewSniffResolver(bridge)),
            vipFlags = setOf("VIP"),
        )
        // parse=1 + 网页地址：真实站点里这是「解析接口返回需要二次嗅探」的形态
        val pending = com.example.mediahub.core.model.PlayerContent(
            url = probe.sniffPageUrl,
            parse = 1,
            title = "WebView 嗅探演练",
        )
        Log.i(TAG, "[CHECK] sniff drill begin page=${pending.url} needParse=${pending.needParse}")
        val result = try {
            val r = dispatcher.dispatch(pending, "VIP线路")
            Log.i(
                TAG,
                "[CHECK] sniff drill resolved url=${r.url} mode=${r.mode} via=${r.via} headers=${r.headers.keys}",
            )
            r
        } catch (e: Exception) {
            Log.e(TAG, "[CHECK] sniff drill failed: ${e.javaClass.simpleName}: ${e.message}")
            return@withContext "嗅探失败：${e.message}"
        }
        val candidate = PlayCandidate(
            title = "WebView 嗅探演练",
            url = result.url,
            lineFlag = "嗅探直链",
            headers = result.headers,
            quality = Quality.HD,
        )
        withContext(Dispatchers.Main) {
            startActivity(Intent(this@VodActivity, PlayerActivity::class.java).apply {
                putExtra("name", candidate.title)
                putExtra("candidates", CandidateCodec.encode(listOf(candidate)))
                putExtra("url", candidate.url)
                putExtra("kind", "VOD")
            })
        }
        "嗅探成功：网页 → ${result.url.substringAfterLast('/')} → 播放"
    }

    /**
     * csp 链路：配置里只写站点名 `csp_Demo`，jar 由配置层 `spider` 字段下发。
     *
     * 这里刻意不读 assets 直连 jar，而是让回环服务把它当成远程地址发一遍：
     * 这样「解析 spider 字段 → 取字节（缓存/续传/重试）→ md5 校验 → 拆包 → 类名推导 → 加载」
     * 整条链路与真实配置完全一致，唯一的区别是地址在 127.0.0.1 ——
     * 而如果把 jar 放在电脑上起服务，防火墙入站拦截会让每次验证都变成环境排查。
     *
     * [mode] 有八种，对应下发层与垫片层的验证入口：
     * - `CSP`：正常加载（第二次按下去应该完全命中缓存、不发任何请求）
     * - `CSP_STALE`：ttl 设为负，强制重验（证明缓存不会把旧 jar 永久钉住）
     * - `CSP_RESUME`：先制造一次中途断流，再让它自己续上（证明断点真的可用）
     * - `CSP_SPLIT_PREP`：跨进程准备——断流后不重试、不兜底，把半成品留在磁盘上
     * - `CSP_SPLIT_RESUME`：跨进程续传——进程重启、回环换端口后，按 md5 认领半成品续上
     * - `CSP_OFFLINE`：停掉回环服务，验证过期缓存兜底
     * - `CACHE_CLEAR`：清空缓存目录
     * - `CSP_SHIM`：csp_ThirdParty 远端下发，jar 只用 gson/jsoup/okhttp3 三套宿主垫片
     */
    private suspend fun loadCsp(mode: String): String = withContext(Dispatchers.IO) {
        val log: (String) -> Unit = { msg -> Log.i(TAG, "[CHECK] $msg") }
        try {
            probe.start()

            // bundle 同名类冲突演练：两个 zip 分别验证「入口类重复被拒绝」与
            // 「共享父类走共享 loader 成功」。同一条 csp 下发链路，只有 bundle 内容不同。
            if (mode == "BUNDLE_CONFLICT" || mode == "BUNDLE_SHARED") {
                val asset = if (mode == "BUNDLE_CONFLICT") "spiders/bundle_conflict.zip" else "spiders/bundle_shared.zip"
                val bundleBytes = assets.open(asset).use { it.readBytes() }
                val bundleMd5 = JarIntegrity.md5Hex(bundleBytes)
                val bundleUrl = probe.jarUrl(asset.substringAfterLast('/'))
                val field = "$bundleUrl;md5;$bundleMd5"
                Log.i(TAG, "[CHECK] bundle drill mode=$mode url=$field bytes=${bundleBytes.size}")
                val drillOutcome = try {
                    AppState.loadCspSource(
                        context = this@VodActivity,
                        api = "csp_Demo",
                        spiderField = field,
                        ext = "api=${AppState.DEMO_DYNAMIC_API}&post=${probe.postEchoUrl}",
                        ttlMs = -1L,
                    )
                    "loaded"
                } catch (e: Exception) {
                    e.message ?: "未知错误"
                }
                labelState = sourceLabel()
                if (mode == "BUNDLE_CONFLICT") {
                    // 必须是「致命冲突」被点名拒绝，而不是别的加载失败
                    val rejected = drillOutcome.contains("同名类冲突") || drillOutcome.contains("入口类重复")
                    Log.i(TAG, "[CHECK] bundle conflict verdict rejected=$rejected msg=${drillOutcome.take(160)}")
                    return@withContext if (rejected) {
                        "bundle 冲突已拒绝：入口类 Demo 在两个 jar 重复，已回退演示源"
                    } else {
                        "bundle 冲突未按预期拒绝：$drillOutcome"
                    }
                }
                return@withContext "bundle 共享 loader 演示：drill=$drillOutcome 当前源=$labelState"
            }

            if (mode == "CACHE_CLEAR") {
                val n = AppState.clearJarCache(this@VodActivity)
                return@withContext "已清空 jar 缓存：$n 个文件 · ${AppState.jarCacheStats(this@VodActivity)}"
            }

            // 第三方垫片演练：csp_ThirdParty 按约定推导入口类，jar 里只用 gson/jsoup/okhttp3。
            // 数据全部走回环端点，不依赖外网；状态行写清三套库由宿主 dex 提供。
            if (mode == "CSP_SHIM") {
                val shimBytes = assets.open("spiders/thirdparty_spider.jar").use { it.readBytes() }
                val shimMd5 = JarIntegrity.md5Hex(shimBytes)
                val shimUrl = probe.jarUrl("thirdparty_spider.jar")
                val ext = "api=${AppState.DEMO_DYNAMIC_API}" +
                    "&json=${probe.shimJsonUrl}&html=${probe.shimHtmlUrl}" +
                    "&post=${probe.postEchoUrl}&play=${probe.guardedUrl}"
                Log.i(TAG, "[CHECK] thirdparty drill spider=$shimUrl;md5;$shimMd5 ext=$ext")
                AppState.loadCspSource(
                    context = this@VodActivity,
                    api = "csp_ThirdParty",
                    spiderField = "$shimUrl;md5;$shimMd5",
                    ext = ext,
                )
                labelState = sourceLabel()
                Log.i(TAG, "[CHECK] thirdparty source ready label=$labelState")
                return@withContext "垫片已加载：gson/jsoup/okhttp3 均由宿主 dex 提供"
            }

            val bytes = assets.open(CSP_JAR_ASSET).use { it.readBytes() }
            val md5 = JarIntegrity.md5Hex(bytes)
            val url = probe.jarUrl(CSP_JAR_NAME)
            val spiderField = "$url;md5;$md5"

            if (mode == "CSP_RESUME") {
                val store = JarCacheStore.forContext(this@VodActivity)
                store.clear(url, md5)
                // 端口每次启动都变，上一轮遗留的半成品谁也认领不到，演练前一起清掉
                store.clearAllParts()
                probe.armCut(times = 1, eachBytes = RESUME_CUT_BYTES)
                Log.i(
                    TAG,
                    "[CHECK] resume drill: 清空该地址缓存，并让下一次请求在 $RESUME_CUT_BYTES B 处断开",
                )
                val drill = JarFetcher.fetch(
                    store = store,
                    delivery = JarDelivery(url = url, md5 = md5),
                    ttlMs = -1L,
                    log = { msg -> Log.i(TAG, "[CHECK] drill $msg") },
                )
                Log.i(TAG, "[CHECK] resume drill result: ${drill.describe()}")
                // 续传完成的证据是「reused > 0 且 attempts > 1」：
                // 只有真正从断点接上，才会既多发一次请求又少下了字节
                val ok = drill.resumedFrom > 0 && drill.attempts > 1
                return@withContext if (ok) {
                    "续传演练成功：第 ${drill.attempts} 次请求从 ${drill.resumedFrom}B 续上，共 ${drill.bytes.size}B"
                } else {
                    "续传演练未触发：attempts=${drill.attempts} resumed=${drill.resumedFrom}B（断流开关可能没打上）"
                }
            }

            // 跨进程续传 · 第一阶段：制造一个「进程被杀后」的半成品现场。
            // 故意让断流只发生一次且不做兜底（缓存也清掉），于是 fetch 抛错、半成品留在磁盘上。
            // 此时外部把 App 进程杀掉；重启后回环服务换新端口，地址与这里记录的不同。
            if (mode == "CSP_SPLIT_PREP") {
                val store = JarCacheStore.forContext(this@VodActivity)
                store.clear(url, md5)
                probe.armCut(times = 1, eachBytes = RESUME_CUT_BYTES)
                Log.i(TAG, "[CHECK] split prepare: url=$url md5=$md5 断流@${RESUME_CUT_BYTES}B 且不重试不兜底")
                val single = RetryPolicy(maxAttempts = 1) // 断流后不再重试，把半成品原样留在磁盘
                val thrown = try {
                    JarFetcher.fetch(
                        store = store,
                        delivery = JarDelivery(url = url, md5 = md5),
                        ttlMs = -1L,
                        policy = single,
                        log = { msg -> Log.i(TAG, "[CHECK] split prep $msg") },
                    )
                    null
                } catch (e: Exception) {
                    e
                }
                val kept = store.partBytes(url, md5)
                val meta = store.partState(url, md5)
                Log.i(
                    TAG,
                    "[CHECK] split prepare done: kept=${kept}B etag=${meta?.etag?.take(16) ?: "-"} " +
                        "url=$url thrown=${thrown?.javaClass?.simpleName ?: "无"}",
                )
                return@withContext if (kept > 0L) {
                    "已留下 ${kept}B 半成品（等进程被杀）。现在杀掉 App 进程，重开后点「跨进程续传」"
                } else {
                    "准备失败：磁盘上没有半成品（${thrown?.message ?: "断流未生效"}）"
                }
            }

            // 跨进程续传 · 第二阶段：进程重启后，回环服务换了端口，url 与第一阶段不同。
            // 按 md5 寻址的半成品仍然能找到；ResumePlanner 跨地址续传，靠 If-Range + Content-Range 防拼接。
            if (mode == "CSP_SPLIT_RESUME") {
                val store = JarCacheStore.forContext(this@VodActivity)
                val before = store.partState(url, md5)
                Log.i(
                    TAG,
                    "[CHECK] split resume: 新进程 url=$url 找到半成品=${before?.downloadedBytes ?: 0}B " +
                        "来自=${before?.url?.takeLast(38) ?: "-"} md5一致=${before?.declaredMd5.equals(md5, true)}",
                )
                AppState.loadCspSource(
                    context = this@VodActivity,
                    api = CSP_API,
                    spiderField = spiderField,
                    ext = "api=${AppState.DEMO_DYNAMIC_API}&post=${probe.postEchoUrl}",
                    ttlMs = JarCachePolicy.DEFAULT_TTL_MS,
                )
                labelState = sourceLabel()
                val o = AppState.lastCspFetch
                if (o == null || before == null || o.resumedFrom <= 0L) {
                    return@withContext "跨进程续传未触发：${o?.describe() ?: "无取用结果"} 半成品=${before?.downloadedBytes ?: 0}B"
                }
                Log.i(TAG, "[CHECK] split resume result: ${o.describe()} from=${before.url} to=$url")
                return@withContext "跨进程续传成功：新地址从 ${o.resumedFrom}B 续上，共 ${o.bytes.size}B（${o.describe()}）"
            }

            // 离线兜底演练：先确保缓存里有一份完整的，再把回环服务停掉，制造「网络全挂」。
            // 端口不变意味着缓存 key 不变，于是这次必然只能靠过期缓存起来
            if (mode == "CSP_OFFLINE") {
                val store = JarCacheStore.forContext(this@VodActivity)
                JarFetcher.fetch(
                    store = store,
                    delivery = JarDelivery(url = url, md5 = md5),
                    ttlMs = JarCachePolicy.DEFAULT_TTL_MS,
                    log = { msg -> Log.i(TAG, "[CHECK] offline prime $msg") },
                )
                probe.stop()
                Log.i(TAG, "[CHECK] offline drill: 回环服务已停，接下来只允许用缓存起来")
                AppState.loadCspSource(
                    context = this@VodActivity,
                    api = CSP_API,
                    spiderField = spiderField,
                    ext = "api=${AppState.DEMO_DYNAMIC_API}&post=${probe.postEchoUrl}",
                    ttlMs = -1L,
                )
                labelState = sourceLabel()
                val o = AppState.lastCspFetch
                Log.i(TAG, "[CHECK] offline drill result: stale=${o?.usedStale} verdict=${o?.verdict?.label} ${o?.describe()}")
                return@withContext if (o?.usedStale == true) {
                    "离线兜底成功：网络全挂仍用过期缓存起了源（${o.bytes.size}B, verdict=${o.verdict.label}）"
                } else {
                    "离线兜底未触发：usedStale=${o?.usedStale} verdict=${o?.verdict?.label}（缓存可能刚被清掉）"
                }
            }

            val ttl = if (mode == "CSP_STALE") -1L else JarCachePolicy.DEFAULT_TTL_MS
            Log.i(TAG, "[CHECK] csp spider field=$spiderField asset=${bytes.size}B ttl=$ttl")
            AppState.loadCspSource(
                context = this@VodActivity,
                api = CSP_API,
                spiderField = spiderField,
                ext = "api=${AppState.DEMO_DYNAMIC_API}&post=${probe.postEchoUrl}",
                ttlMs = ttl,
            )
            labelState = sourceLabel()
            val cache = AppState.jarCacheStats(this@VodActivity)
            Log.i(TAG, "[CHECK] csp source ready label=$labelState cache=$cache")
            when (mode) {
                "CSP_STALE" -> "已强制重验并重新下载（ttl<0）· $cache"
                else -> "CSP 远程 jar 已加载：$CSP_API → 推导入口类 · $cache"
            }        } catch (e: Exception) {
            Log.e(TAG, "[CHECK] csp source failed err=${e.javaClass.simpleName}: ${e.message}")
            labelState = sourceLabel()
            e.message?.take(200) ?: "加载失败"
        }
    }

    /**
     * IO 线程取片单。成功顺手落盘，失败回退落盘快照；两者都不成立才如实报错。
     *
     * 返回 [CatalogLoad] 而不是 `List<Vod>`：空列表会把「站点确实没内容」
     * 「断网但还有旧列表」「断网且连缓存都没有」混成同一个空白界面，
     * 用户分不清该点刷新还是该换源。
     */
    private suspend fun loadCatalog(): CatalogLoad {
        val siteId = catalogSiteId()
        val load = withContext(Dispatchers.IO) {
            try {
                val ok = catalogCache.onLoaded(siteId, spider.homeContent())
                Log.i(
                    TAG,
                    "[CHECK] vod catalog: ${ok.items.size} origin=${ok.origin} " +
                        "mode=${AppState.mode} site=$siteId",
                )
                ok
            } catch (e: Exception) {
                val failed = catalogCache.onFailed(siteId, e.message)
                Log.e(
                    TAG,
                    "[CHECK] vod catalog failed: ${e.message} origin=${failed.origin} " +
                        "cached=${failed.items.size} ageMs=${failed.ageMillis} site=$siteId",
                )
                failed
            }
        }
        // 分类表跟着片单一起刷新：换源之后分类必然不同，不刷新就会拿旧源的分类去查新源
        refreshCategories()
        // 收藏也要跟着重算：片单重载等于「站点可能变了」，而收藏是按站点隔离的。
        // 少这一步，换源后顶栏还挂着上一个源的收藏数，点进去一条都没有。
        refreshFavorites()
        return load
    }

    /**
     * 取分类表。苹果CMS 的 class 藏在另一个 ac（`ac=list`）里，所以这是独立一次请求。
     *
     * 失败不抛：分类条会直接不显示，片单照常浏览 —— 不能因为「分类取不到」让整个点播页
     * 变成错误页，那等于把一个附加功能做成了单点故障。
     */
    private suspend fun refreshCategories() {
        val cats = withContext(Dispatchers.IO) {
            try {
                spider.loadCategories()
            } catch (e: Exception) {
                Log.e(TAG, "[CHECK] vod categories failed: ${e.javaClass.simpleName}: ${e.message}")
                emptyList()
            }
        }
        categoriesState = cats
        if (cats.isEmpty()) {
            Log.i(TAG, "[CHECK] vod categories=0（站点没给 class，分类条隐藏）")
        } else {
            Log.i(
                TAG,
                "[CHECK] vod categories=${cats.size} " +
                    "head=${cats.take(8).joinToString(",") { "${it.id}:${it.name}" }} mode=${AppState.mode}",
            )
        }
    }

    /** 分类某页。失败向上抛，由界面呈现「第 N 页失败，点此重试」而不是静默空列表。 */
    private suspend fun loadCategoryPage(category: VodCategory, page: Int): VodPage = withContext(Dispatchers.IO) {
        try {
            val result = spider.categoryPage(category, page)
            Log.i(
                TAG,
                "[CHECK] vod category cat=${category.name} id=${category.id} page=$page " +
                    "items=${result.items.size} pagecount=${result.pageCount} total=${result.total} " +
                    "hasMore=${result.hasMore} mode=${AppState.mode}",
            )
            result
        } catch (e: Exception) {
            Log.e(
                TAG,
                "[CHECK] vod category failed cat=${category.name} id=${category.id} page=$page " +
                    "err=${e.javaClass.simpleName}: ${e.message}",
            )
            throw e
        }
    }

    /** 片单缓存的键：模式 + 站点。换源或换线路后各自独立，不会串用别的站的列表。 */
    private fun catalogSiteId(): String {
        val site = AppState.source.site?.api?.takeIf { it.isNotBlank() } ?: AppState.source.spider.name
        return "${AppState.mode}:$site"
    }

    private suspend fun search(keyword: String): SearchOutcome = withContext(Dispatchers.IO) {
        try {
            val outcome = searchService.search(keyword)
            Log.i(TAG, "[CHECK] vod search keyword=${outcome.keyword} state=${outcome.state} results=${outcome.results.size}")
            outcome
        } catch (e: Exception) {
            Log.e(TAG, "[CHECK] vod search failed: ${e.message}")
            SearchOutcome(keyword, emptyList(), "error")
        }
    }

    private suspend fun loadReal(url: String): String = withContext(Dispatchers.IO) {
        try {
            AppState.loadRealSource(url, this@VodActivity)
            Log.i(TAG, "[CHECK] real source ready url=$url parsers=${AppState.source.dispatcher.resolverNames}")
            labelState = sourceLabel()
            val site = AppState.source.site?.name
            if (AppState.lastConfigFromCache) {
                "已用离线缓存加载：$site（网络不可用，站点列表是上次保存的）"
            } else {
                "真实源已加载：$site"
            }
        } catch (e: Exception) {
            Log.e(TAG, "[CHECK] real source failed: ${e.message}")
            "加载失败：${e.message}"
        }
    }

    /**
     * 解析链路端到端验证（仅 adb intent 触发，不在 UI 暴露）。
     *
     * 走的是 App 正常路径的同一套组件：AppState.loadRealSource → spider.detailContent →
     * spider.playerContent → dispatcher.dispatch，只是把结果打到 logcat 而不直接开播放器。
     * 这样验证的是「真实站线路 → 分享页 → m3u8」这条此前只在单测里跑过的链路。
     */
    private suspend fun runParseVerification(configUrl: String, vodId: String) = withContext(Dispatchers.IO) {
        try {
            AppState.loadRealSource(configUrl, this@VodActivity)
            Log.i(TAG, "[VERIFY] source ready real=${AppState.isReal} parsers=${AppState.source.dispatcher.resolverNames}")

            val spider = AppState.source.spider
            val dispatcher = AppState.source.dispatcher
            // 没指定 id 就用片单第一条，避免把真实 id 硬编码进 App
            val targetId = vodId.ifBlank {
                spider.homeContent().firstOrNull()?.id.orEmpty()
            }
            if (targetId.isBlank()) {
                Log.e(TAG, "[VERIFY] no vod id available")
                return@withContext
            }
            val detail = spider.detailContent(targetId)
            if (detail == null) {
                Log.e(TAG, "[VERIFY] detail null id=$targetId")
                return@withContext
            }
            Log.i(TAG, "[VERIFY] detail name=${detail.vod.name} id=$targetId lines=${detail.lines.size}")

            detail.lines.forEachIndexed { li, line ->
                val episode = line.episodes.firstOrNull() ?: return@forEachIndexed
                val content = spider.playerContent(line.flag, episode.url)
                val needParse = dispatcher.needParse(content, line.flag)
                Log.i(
                    TAG,
                    "[VERIFY] line=$li flag=${line.flag} needParse=$needParse parse=${content.parse} " +
                        "url=${content.url.take(120)}",
                )
                try {
                    val result = dispatcher.dispatch(content, line.flag)
                    Log.i(
                        TAG,
                        "[VERIFY] line=$li OK mode=${result.mode} via=${result.via} " +
                            "url=${result.url.take(160)} headers=${result.headers.keys}",
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "[VERIFY] line=$li FAIL ${e.javaClass.simpleName}: ${e.message}")
                }
            }
            Log.i(TAG, "[VERIFY] done")
        } catch (e: Exception) {
            Log.e(TAG, "[VERIFY] aborted ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun openDetail(vod: Vod) {
        lifecycleScope.launch {
            val detail = withContext(Dispatchers.IO) {
                try {
                    spider.detailContent(vod.id)
                } catch (e: Exception) {
                    Log.e(TAG, "[CHECK] vod detail failed: ${e.message}")
                    null
                }
            }
            if (detail == null) {
                Log.e(TAG, "[CHECK] vod detail null for ${vod.id}")
                return@launch
            }
            Log.i(TAG, "[CHECK] vod detail=${vod.name} lines=${detail.lines.size} episodes=${detail.lines.sumOf { it.episodes.size }}")
            setContent {
                MaterialTheme {
                    DetailScreen(
                        detail = detail,
                        isFavorite = favStore.isFavorite(AppState.siteKey(), detail.vod.id),
                        onToggleFavorite = { toggleFavorite(detail.vod) },
                    ) { episodeIndex -> playEpisode(detail, episodeIndex) }
                }
            }
        }
    }

    /**
     * 播放某一集：把该集在所有线路上的地址都解析出来，汇总成候选列表。
     * 播放页拿到多条候选，才能在首选线路失败时自动换线，而不是直接黑屏。
     * 单条线路解析失败不影响其它线路，全部失败才提示。
     */
    private fun playEpisode(detail: VodDetail, episodeIndex: Int) {
        lifecycleScope.launch {
            val candidates: List<PlayCandidate> = withContext(Dispatchers.IO) {
                detail.lines.mapNotNull { line ->
                    val episode = line.episodes.getOrNull(episodeIndex) ?: return@mapNotNull null
                    try {
                        val content = spider.playerContent(line.flag, episode.url)
                        val result = dispatcher.dispatch(content, line.flag)
                        Log.i(
                            TAG,
                            "[CHECK] vod play line=${line.flag} episode=${episode.name} needParse=${dispatcher.needParse(content, line.flag)} " +
                                "mode=${result.mode} via=${result.via} url=${result.url}",
                        )
                        PlayCandidate(
                            title = episode.name,
                            url = result.url,
                            lineFlag = line.flag,
                            headers = result.headers,
                            parseMode = result.mode,
                            via = result.via,
                            quality = Quality.detect(line.flag),
                        )
                    } catch (e: Exception) {
                        Log.e(TAG, "[CHECK] vod play line=${line.flag} resolve failed: ${e.message}")
                        null
                    }
                }
            }
            if (candidates.isEmpty()) {
                Log.e(TAG, "[CHECK] vod play no candidate for ${detail.vod.name} ep=$episodeIndex")
                return@launch
            }
            val episodeName = detail.lines.firstNotNullOfOrNull { it.episodes.getOrNull(episodeIndex) }?.name
                ?: "第${episodeIndex + 1}集"
            Log.i(TAG, "[CHECK] vod candidates=${candidates.size} lines=${candidates.map { it.lineFlag }} target=$episodeName")

            // 追剧的锚点：只有已收藏的剧才更新「看到第几集」，否则随便点开一部片
            // 都会往收藏夹里塞记录 —— 那是观看记录的活，不是收藏的。
            val site = AppState.siteKey()
            if (favStore.noteEpisode(site, detail.vod.id, episodeName, candidates.first().url)) {
                Log.i(
                    TAG,
                    "[CHECK] favorite episode note site=$site vod=${detail.vod.id} " +
                        "name=${detail.vod.name} ep=$episodeName",
                )
                refreshFavorites()
            }

            startActivity(Intent(this@VodActivity, PlayerActivity::class.java).apply {
                putExtra("name", "${detail.vod.name} · $episodeName")
                putExtra("candidates", CandidateCodec.encode(candidates))
                // 保留 url 供旧入口/单参兜底
                putExtra("url", candidates.first().url)
                putExtra("kind", "VOD")
                putExtra("parseMode", candidates.first().parseMode.name)
                putExtra("parseVia", candidates.first().via)
            })
        }
    }

    companion object {
        const val TAG = "MediaHub"

        /** csp 演示用的 jar 与站点名：配置里只写 `csp_Demo`，类名靠推导。 */
        private const val CSP_JAR_NAME = "catvod_spider.jar"
        private const val CSP_JAR_ASSET = "spiders/$CSP_JAR_NAME"
        private const val CSP_API = "csp_Demo"

        /** 断流演练的断点位置：要明显小于 jar 体积，否则等于没断。 */
        private const val RESUME_CUT_BYTES = 1000
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VodScreen(
    sourceLabel: String,
    searchHistory: List<String>,
    categories: List<VodCategory>,
    favorites: List<Favorite>,
    favoriteIds: Set<String>,
    favoriteNotes: Map<String, String>,
    /** 真的能续看的收藏：播完的不在里面（否则「续看」点了是从头播）。 */
    resumableFavorites: Set<String>,
    /** 其它站点的收藏条数：换源后要解释，不能让收藏「凭空消失」。 */
    otherSiteFavorites: Int,
    catalogLoader: suspend () -> CatalogLoad,
    onSearch: suspend (String) -> SearchOutcome,
    onCategoryPage: suspend (VodCategory, Int) -> VodPage,
    onOpen: (Vod) -> Unit,
    onToggleFavorite: (Vod) -> Boolean,
    onOpenFavorite: (Favorite) -> Unit,
    onResumeFavorite: (Favorite) -> Unit,
    onRemoveFavorite: (Favorite) -> Unit,
    onLoadReal: suspend (String) -> String,
    onLoadDynamic: suspend (String) -> String,
) {
    var keyword by remember { mutableStateOf("") }
    var catalogLoad by remember { mutableStateOf<CatalogLoad?>(null) }
    var outcome by remember { mutableStateOf<SearchOutcome?>(null) }
    var status by remember { mutableStateOf("") }
    // 收藏视图。它和搜索、分类三者互斥：同一个列表位置只能有一个数据源，
    // 否则会出现「切到收藏了但下面的列表还是片单」这种串台。
    var showFavorites by remember { mutableStateOf(false) }
    // 地址默认收起成一行：这个输入框占 80dp，而它一个月也改不了几次，
    // 占的是片单列表的位置 —— 首屏该留给内容。
    var urlEditing by remember { mutableStateOf(false) }
    // 十几项演练入口（JS/JAR/PY/契约/续传/bundle/嗅探…）默认折叠。
    // 它们原本铺满 6 行，把片单标题和列表整个顶到屏幕外，用户以为「片单是空的」。
    var showDebug by remember { mutableStateOf(false) }
    // 默认值来自 local.properties（BuildConfig.MOCK_SITE_URL），代码里不再写死任何 IP。
    // 上次成功加载过的地址优先：换过地址又重启 App 时，不用重新敲一遍。
    val context = androidx.compose.ui.platform.LocalContext.current
    val vodPrefs = remember {
        context.getSharedPreferences("mediahub_vod", android.content.Context.MODE_PRIVATE)
    }
    var realUrl by remember {
        mutableStateOf(
            vodPrefs.getString(KEY_REAL_URL, null)?.takeIf { it.isNotBlank() }
                ?: BuildConfig.MOCK_SITE_URL,
        )
    }
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    // ── 分类浏览与分页 ──
    // 选中的分类（null = 全部片单）。分页只在选中分类后生效：
    // 首页片单本来就是一屏能划完的量，给它编页码只会让人以为后面还有一屏。
    var category by remember { mutableStateOf<VodCategory?>(null) }
    var pageItems by remember { mutableStateOf<List<Vod>>(emptyList()) }
    var pageNo by remember { mutableStateOf(0) }
    var pageCount by remember { mutableStateOf(0) }
    var pageTotal by remember { mutableStateOf(0) }
    var hasMore by remember { mutableStateOf(false) }
    var paging by remember { mutableStateOf(false) }
    var pageError by remember { mutableStateOf("") }

    /**
     * 清掉分类分页状态。搜索是独立视图，进去时必须清 ——
     * 否则分类的页脚「加载更多」会挂在搜索结果下面，点一下往看不见的
     * pageItems 里追加，用户完全不知道发生了什么。
     */
    fun dismissCategory() {
        category = null
        pageItems = emptyList()
        pageNo = 0
        pageCount = 0
        pageTotal = 0
        hasMore = false
        pageError = ""
    }

    /**
     * 把底层网络异常翻译成一句人话。
     *
     * 原始的 `GET failed: https://api.ffzyapi.com/api.php/provide/vod/?ac=videolist&pg=1
     * (Unable to resolve host …)` 前面全是 URL，直接截断会把真正原因切掉 —— 用户看到
     * 半截网址，反而不知道是「断网」还是「站点挂了」。
     *
     * 放在 [catalogSuffix] 之前：Kotlin 局部函数不支持前向引用。
     */
    fun shortError(msg: String?): String {
        val text = msg?.trim().orEmpty()
        return when {
            text.isEmpty() -> "未知原因"
            text.contains("Unable to resolve host", ignoreCase = true) -> "网络不可用（域名解析失败）"
            text.contains("timeout", ignoreCase = true) -> "连接超时"
            text.contains("refused", ignoreCase = true) -> "连接被拒绝"
            else -> text.take(40)
        }
    }

    /**
     * 把片单结果压成一句可拼在状态行后面的短语。
     *
     * 片单标题与来源提示都在搜索框下方，不往上滑看不见；只更新那里等于没反馈。
     * 所以「加载真实源」这类动作要把片单结果一起并进顶部可见的 status。
     */
    fun catalogSuffix(load: CatalogLoad): String = when {
        load.failed -> "；片单拉取失败：${shortError(load.error)}"
        load.fromCache -> "；片单是${load.ageLabel()}的缓存（${load.items.size} 条）"
        load.items.isEmpty() -> "；这个站没有片单"
        else -> ""
    }

    /**
     * 取某一页分类内容。第 1 页替换列表，之后追加 —— 追加而不是重排，
     * 是因为用户翻到第 3 页时，前一页的内容还在他手指上方，重排等于把他弹回顶部。
     *
     * 必须定义在 [openCategory] 之前：Kotlin 局部函数不支持前向引用。
     */
    suspend fun loadPage(cat: VodCategory, page: Int) {
        paging = true
        try {
            val result = onCategoryPage(cat, page)
            pageItems = if (page <= 1) result.items else pageItems + result.items
            pageNo = result.page
            pageCount = result.pageCount
            pageTotal = result.total
            hasMore = result.hasMore
            pageError = ""
            status = buildString {
                append("分类「${cat.name}」第 ${result.page} 页：${result.items.size} 条")
                if (result.pageCount > 0) append("（共 ${result.pageCount} 页 / ${result.total} 条）")
                if (page > 1 && result.items.isEmpty()) append(" · 没有更多了")
            }
        } catch (e: Exception) {
            // 翻页失败不能清空已有内容：用户已经看到的列表还在，只是这一页没取到
            pageError = shortError(e.message)
            hasMore = false
            status = "分类「${cat.name}」第 $page 页加载失败：$pageError"
        } finally {
            paging = false
        }
    }

    /** 切分类。选 null 表示回到全部片单，分类相关内容一起清掉，避免串到下一个分类。 */
    fun openCategory(cat: VodCategory?) {
        // 收藏视图同样要退掉：分类结果只写进 pageItems，留在收藏视图里就看不见
        showFavorites = false
        dismissCategory()
        outcome = null
        if (cat == null) {
            status = "已回到全部片单"
            return
        }
        category = cat
        status = "正在加载分类「${cat.name}」…"
        scope.launch { loadPage(cat, 1) }
    }

    androidx.compose.runtime.LaunchedEffect(Unit) {
        catalogLoad = catalogLoader()
    }

    // 三个视图共用同一个列表位置：搜索结果 > 分类分页 > 首页片单。
    // 只用一个 when 决定内容，就不会出现「切了分类但列表还是旧的」这种串台。
    val shown = when {
        outcome != null -> outcome!!.results
        category != null -> pageItems
        else -> catalogLoad?.items.orEmpty()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                // 单行 + 省略：源名长起来（「真实源 · 公网采集站(非凡)」）会把顶栏撑成两行，
                // 而顶栏每多一行，下面片单就少一行。
                title = {
                    Text(
                        "MediaHub · $sourceLabel",
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                },
                // 收藏入口放顶栏：内容区每一行都在和片单列表抢位置，而顶栏右侧本来就空着，
                // 加一个按钮不占任何垂直空间。这是这个页面里唯一「免费」的位置。
                actions = {
                    androidx.compose.material3.TextButton(onClick = {
                        showFavorites = !showFavorites
                        if (showFavorites) {
                            // 三个视图互斥：进收藏就退掉分类与搜索，否则列表位置会打架
                            dismissCategory()
                            outcome = null
                            status = if (favorites.isEmpty()) {
                                "还没有收藏：在片单或详情页点 ☆ 就能收藏"
                            } else {
                                "收藏 ${favorites.size} 部：点条目进详情，点「续看」接着上次"
                            }
                        } else {
                            status = "已回到片单"
                        }
                    }) {
                        Text(
                            if (showFavorites) "← 片单" else "★ ${favorites.size}",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                },
            )
        }
    ) { padding ->
        Column(Modifier.padding(padding).padding(16.dp).fillMaxSize()) {
            // 地址行：默认只占一行文字，点一下才展开输入框
            if (urlEditing) {
                OutlinedTextField(
                    value = realUrl,
                    onValueChange = { realUrl = it },
                    label = { Text("真实配置地址（电脑本地服务 / 远程订阅）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                androidx.compose.material3.TextButton(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 0.dp),
                    onClick = { urlEditing = false },
                ) { Text("收起地址", style = MaterialTheme.typography.bodySmall) }
            } else {
                Row(
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { urlEditing = true },
                ) {
                    Text("配置源　", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        realUrl,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text("改", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
            Row {
                Button(onClick = {
                    status = "加载中..."
                    // 记住这次用的地址，下次进来直接是它（含输入框里改过的）
                    vodPrefs.edit().putString(KEY_REAL_URL, realUrl).apply()
                    scope.launch {
                        val msg = onLoadReal(realUrl)
                        val load = catalogLoader()
                        catalogLoad = load
                        outcome = null
                        status = msg + catalogSuffix(load)
                    }
                }) { Text("加载真实源") }
                Spacer(Modifier.padding(8.dp))
                Button(onClick = {
                    // 片单标题和来源提示都在搜索框下方，手指不往上滑根本看不见。
                    // 所以刷新结果必须回写到可见的 status 行，否则用户点完只能感觉「没反应」。
                    status = "刷新片单..."
                    scope.launch {
                        val load = catalogLoader()
                        catalogLoad = load
                        outcome = null
                        status = when {
                            load.failed -> "片单拉取失败：${shortError(load.error)}"
                            load.fromCache -> "断网中，显示的是${load.ageLabel()}保存的列表（${load.items.size} 条）"
                            load.items.isEmpty() -> "这个站没有返回片单内容"
                            else -> "片单已更新：${load.items.size} 条"
                        }
                    }
                }) { Text("刷新片单") }
            }
            // 验证入口默认折叠：这 6 行原本把「片单」整块顶到屏幕外，
            // 用户看到的是空白，以为片单没加载出来。
            androidx.compose.material3.TextButton(
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 0.dp),
                onClick = { showDebug = !showDebug },
            ) {
                Text(
                    if (showDebug) "收起验证入口 ▴" else "验证入口（JS / JAR / PY / 契约 / 续传…）▾",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (showDebug) {
                // 展开时限高 + 内部滚动：全展开有 6 行，任它撑高照样会把片单挤出去
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 190.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
            Row {
                Button(onClick = {
                    status = "加载 JS 脚本..."
                    scope.launch { status = onLoadDynamic("JS"); catalogLoad = catalogLoader(); outcome = null }
                }) { Text("JS 爬虫") }
                Spacer(Modifier.padding(8.dp))
                Button(onClick = {
                    status = "加载 JAR dex..."
                    scope.launch { status = onLoadDynamic("JAR"); catalogLoad = catalogLoader(); outcome = null }
                }) { Text("JAR 爬虫") }
                Spacer(Modifier.padding(8.dp))
                Button(onClick = {
                    status = "切回演示源..."
                    AppState.switchToDemo()
                    scope.launch { catalogLoad = catalogLoader(); outcome = null; status = "已切回演示源" }
                }) { Text("演示源") }
            }
            Row {
                // 放进这一行而不是上面那行：上面已经有三个标准按钮，再加会横向溢出；
                // 这里用小号 TextButton，且不新增行 —— 多一行会把下方片单挤出屏幕。
                androidx.compose.material3.TextButton(onClick = {
                    // 首次加载要启动 CPython 解释器（解压 stdlib），比 JS/JAR 慢，先把预期说清楚
                    status = "启动 Python 运行时（首次较慢）..."
                    scope.launch { status = onLoadDynamic("PY"); catalogLoad = catalogLoader(); outcome = null }
                }) { Text("PY 爬虫", style = MaterialTheme.typography.bodySmall) }
                androidx.compose.material3.TextButton(onClick = {
                    status = "加载 catvod 契约 jar..."
                    // 失败会回退演示源，所以无论成败都重取片单，避免列表停留在上一个源的内容
                    scope.launch { status = onLoadDynamic("CATVOD"); catalogLoad = catalogLoader(); outcome = null }
                }) { Text("catvod 兼容源", style = MaterialTheme.typography.bodySmall) }
                androidx.compose.material3.TextButton(onClick = {
                    status = "远程下发 csp jar..."
                    scope.launch { status = onLoadDynamic("CSP"); catalogLoad = catalogLoader(); outcome = null }
                }) { Text("csp 远程 jar", style = MaterialTheme.typography.bodySmall) }
                androidx.compose.material3.TextButton(onClick = {
                    status = "检查 jar 契约..."
                    scope.launch { status = onLoadDynamic("ALIEN"); catalogLoad = catalogLoader(); outcome = null }
                }) { Text("契约自检", style = MaterialTheme.typography.bodySmall) }
            }
            // jar 下发层的四个验证入口。按钮缩小内边距并排在两行之外的单独一行，
            // 避免把上方的输入框挤出屏幕（这个页面元素已经比较密）
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                androidx.compose.material3.TextButton(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp),
                    onClick = {
                        status = "演练断点续传..."
                        scope.launch { status = onLoadDynamic("CSP_RESUME"); catalogLoad = catalogLoader(); outcome = null }
                    },
                ) { Text("续传", style = MaterialTheme.typography.bodySmall) }
                androidx.compose.material3.TextButton(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp),
                    onClick = {
                        status = "再取一次（应命中缓存）..."
                        scope.launch { status = onLoadDynamic("CSP"); catalogLoad = catalogLoader(); outcome = null }
                    },
                ) { Text("缓存命中", style = MaterialTheme.typography.bodySmall) }
                androidx.compose.material3.TextButton(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp),
                    onClick = {
                        status = "强制重验..."
                        scope.launch { status = onLoadDynamic("CSP_STALE"); catalogLoad = catalogLoader(); outcome = null }
                    },
                ) { Text("强制重下", style = MaterialTheme.typography.bodySmall) }
                androidx.compose.material3.TextButton(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp),
                    onClick = {
                        scope.launch { status = onLoadDynamic("CACHE_CLEAR") }
                    },
                ) { Text("清缓存", style = MaterialTheme.typography.bodySmall) }
                androidx.compose.material3.TextButton(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp),
                    onClick = {
                        status = "停掉回环服务，只用缓存..."
                        scope.launch { status = onLoadDynamic("CSP_OFFLINE"); catalogLoad = catalogLoader(); outcome = null }
                    },
                ) { Text("离线兜底", style = MaterialTheme.typography.bodySmall) }
            }
            // 跨进程续传分两步，必须跨一次进程重启才有意义，单独一行并写清顺序
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                androidx.compose.material3.TextButton(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp),
                    onClick = {
                        status = "准备半成品（断流一次后停住）..."
                        scope.launch { status = onLoadDynamic("CSP_SPLIT_PREP"); catalogLoad = catalogLoader(); outcome = null }
                    },
                ) { Text("① 跨进程准备", style = MaterialTheme.typography.bodySmall) }
                androidx.compose.material3.TextButton(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp),
                    onClick = {
                        status = "新进程续传..."
                        scope.launch { status = onLoadDynamic("CSP_SPLIT_RESUME"); catalogLoad = catalogLoader(); outcome = null }
                    },
                ) { Text("② 跨进程续传", style = MaterialTheme.typography.bodySmall) }
                // 与跨进程两个入口同一行：演练按钮多一行，LazyColumn 就会被挤出屏幕，
                // 用户看到的是「片单为空」，实际只是列表被顶到下面去了
                androidx.compose.material3.TextButton(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp),
                    onClick = {
                        status = "加载 gson/jsoup/okhttp3 垫片爬虫..."
                        scope.launch {
                            status = onLoadDynamic("CSP_SHIM")
                            catalogLoad = catalogLoader()
                            outcome = null
                        }
                    },
                ) { Text("第三方垫片", style = MaterialTheme.typography.bodySmall) }
                // proxyLocal 反代演练：与上面几个入口同一行，避免再挤一行把片单顶出屏幕
                androidx.compose.material3.TextButton(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp),
                    onClick = {
                        status = "启动本地反代演练..."
                        scope.launch {
                            status = onLoadDynamic("PROXY")
                            catalogLoad = catalogLoader()
                            outcome = null
                        }
                    },
                ) { Text("本地反代", style = MaterialTheme.typography.bodySmall) }
            }
            // bundle 同名类冲突：一行两个按钮，验证「入口重复拒绝」与「共享 loader 成功」
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                androidx.compose.material3.TextButton(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp),
                    onClick = {
                        status = "加载入口类重复的 bundle（应被拒绝）..."
                        scope.launch { status = onLoadDynamic("BUNDLE_CONFLICT"); catalogLoad = catalogLoader(); outcome = null }
                    },
                ) { Text("① bundle 冲突", style = MaterialTheme.typography.bodySmall) }
                androidx.compose.material3.TextButton(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp),
                    onClick = {
                        status = "加载共享类的 bundle（应走共享 loader）..."
                        scope.launch { status = onLoadDynamic("BUNDLE_SHARED"); catalogLoad = catalogLoader(); outcome = null }
                    },
                ) { Text("② bundle 共享", style = MaterialTheme.typography.bodySmall) }
            }
            // WebView 嗅探：真 WebView 加载网页 → 拦截视频请求 → 播出画面
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                androidx.compose.material3.TextButton(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp),
                    onClick = {
                        status = "启动 WebView 嗅探（加载网页 → 找视频地址）..."
                        scope.launch {
                            status = onLoadDynamic("SNIFF")
                            catalogLoad = catalogLoader()
                            outcome = null
                        }
                    },
                ) { Text("WebView 嗅探", style = MaterialTheme.typography.bodySmall) }
            }
                }
            }
            if (status.isNotEmpty()) {
                // 错误信息可能很长（例如 jar 契约不匹配的完整说明），限高三行并省略，
                // 否则它会把下方的片单整个挤出屏幕，看起来像「加载失败后片单空了」
                Text(
                    status,
                    style = MaterialTheme.typography.bodySmall,
                    // 失败必须标红：这行是用户唯一必然会看到的位置，全用 primary 紫的话
                    // 「片单拉取失败」和「片单已更新」看起来一模一样。
                    color = if (status.contains("失败")) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    maxLines = 3,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(4.dp))

            // 搜索框与两个按钮同一行：省下的一整行（约 48dp）直接给了下方列表
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                OutlinedTextField(
                    value = keyword,
                    onValueChange = { keyword = it },
                    label = { Text("搜索片名 / 分类") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.padding(horizontal = 4.dp))
                Button(onClick = {
                    // 搜索前清掉分类与收藏：三个视图共用同一个列表位置，
                    // 不清就会出现「点了搜索但列表还是收藏」—— 屏幕上毫无反应，看起来像卡住了
                    showFavorites = false
                    dismissCategory()
                    status = "搜索「$keyword」…"
                    scope.launch {
                        val result = onSearch(keyword)
                        outcome = result
                        // 搜索结果必须回写到可见的状态行：标题在搜索框下方，
                        // 键盘弹起时正好被挡住，用户点完「搜索」什么都看不到。
                        status = when (result.state) {
                            "empty" -> "请输入关键词"
                            "error" -> "搜索失败：${shortError(null)}，可换个词或点「刷新片单」"
                            else -> "搜索「${result.keyword}」：${result.results.size} 条"
                        }
                    }
                }) { Text("搜索") }
                androidx.compose.material3.TextButton(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp),
                    onClick = {
                        keyword = ""
                        outcome = null
                    },
                ) { Text("清空", style = MaterialTheme.typography.bodySmall) }
            }
            if (searchHistory.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text("历史: ${searchHistory.joinToString(" / ")}", style = MaterialTheme.typography.bodySmall)
            }
            // 分类条：横向滚动，占用固定 34dp。
            // 只在站点真的给出了分类表（带 type_id）时出现 —— 拿不到 id 就宁可不显示，
            // 也不要摆一排点了必定空的分裂，那比没有分类更让人困惑。
            if (categories.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                LazyRow(
                    modifier = Modifier.fillMaxWidth().height(34.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    item {
                        CategoryChip(label = "全部", selected = category == null) { openCategory(null) }
                    }
                    items(categories) { item ->
                        CategoryChip(label = item.name, selected = category?.id == item.id) {
                            openCategory(item)
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))

            // 深色高亮用的是「谁在控制列表」而不是「点了哪个按钮」：
            // 搜索与分类是互斥的两个视图，同时亮着会让人以为结果是叠加的。
            val searchOutcome = outcome
            val activeCategory = category
            val browsing = !showFavorites && searchOutcome == null && activeCategory == null
            val title = when {
                showFavorites -> "追剧收藏（${favorites.size}）"
                searchOutcome != null -> "搜索「${searchOutcome.keyword}」(${shown.size})"
                activeCategory != null -> buildString {
                    append("分类「${activeCategory.name}」")
                    if (pageNo > 0) {
                        append(" 第 $pageNo")
                        if (pageCount > 0) append("/$pageCount")
                        append(" 页")
                    }
                }
                else -> "片单 (${shown.size})"
            }
            Text(title, style = MaterialTheme.typography.titleMedium)

            // 片单来源 / 失败提示。只在浏览全部片单时出现 —— 搜索无结果由 outcome 自己解释，
            // 分类为空由页脚解释，都不该再叠一行把列表往下顶。
            // 硬约束：最多一行 bodySmall，否则多出来的行会把下方列表顶出屏幕。
            if (browsing) {
                catalogLoad?.let { load ->
                    val hint = when {
                        load.failed -> "片单拉取失败：${shortError(load.error)}　点「刷新片单」重试"
                        load.fromCache -> "断网中，显示的是${load.ageLabel()}保存的列表"
                        load.items.isEmpty() -> "这个站没有返回片单内容，可点「刷新片单」重试"
                        else -> null
                    }
                    if (hint != null) {
                        Text(
                            hint,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (load.failed) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                        )
                    }
                }
            }
            // weight(1f)：列表吃掉剩余高度，无论上方状态文字多长都保证列表可见
            LazyColumn(modifier = Modifier.weight(1f)) {
                if (showFavorites) {
                    if (favorites.isEmpty()) {
                        // 空收藏必须给动作提示：只留白的话，用户会以为「点了 ★ 但没生效」
                        item {
                            Text(
                                if (otherSiteFavorites > 0) {
                                    "这个源下没有收藏（另有 $otherSiteFavorites 条属于其它源，切回对应源可见）"
                                } else {
                                    "还没有收藏。在片单里点条目右侧的 ☆，或在详情页点右上角「☆ 收藏」。"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    items(favorites, key = { it.key }) { favorite ->
                        FavoriteCard(
                            favorite = favorite,
                            note = favoriteNotes[favorite.key].orEmpty(),
                            canResume = favorite.key in resumableFavorites,
                            onOpen = { onOpenFavorite(favorite) },
                            onResume = { onResumeFavorite(favorite) },
                            onRemove = {
                                onRemoveFavorite(favorite)
                                status = "已取消收藏「${favorite.title}」"
                            },
                        )
                    }
                    // 换源之后收藏变少是正常行为（收藏按站点隔离），但必须解释一句，
                    // 否则看起来就是「收藏丢了」。
                    // 收藏为空时不重复说：上面的空态提示已经把「其它源还有几条」讲过了。
                    if (otherSiteFavorites > 0 && favorites.isNotEmpty()) {
                        item {
                            Text(
                                "另有 $otherSiteFavorites 条收藏属于其它源（收藏按站点隔离，不同站的 id 会撞）",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                } else {
                    items(shown) { vod ->
                        val starred = vod.id in favoriteIds
                        Card(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .clickable { onOpen(vod) }
                        ) {
                            Row(
                                Modifier.padding(start = 14.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                                    Text("${vod.name}  [${vod.category}]", style = MaterialTheme.typography.bodyLarge)
                                    Text(vod.desc, style = MaterialTheme.typography.bodySmall)
                                }
                                // 星标用 TextButton 而不是 IconButton：不引额外图标依赖，
                                // 点击区仍然够大，也不会把标题挤成省略号。
                                androidx.compose.material3.TextButton(
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp),
                                    onClick = {
                                        val added = onToggleFavorite(vod)
                                        status = if (added) "已收藏「${vod.name}」" else "已取消收藏「${vod.name}」"
                                    },
                                ) {
                                    Text(
                                        if (starred) "★" else "☆",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = if (starred) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                }
                            }
                        }
                    }
                    // 分页页脚。做成「手动加载更多」而不是滚动到底自动翻页：
                    // 采集站一页 20 条、页数动辄上百，自动翻页会连着打好几个请求下去，
                    // 而用户的意图往往只是「划两下看看」。
                    if (activeCategory != null) {
                        item {
                            Column(
                                Modifier.fillMaxWidth().padding(vertical = 10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                when {
                                    paging -> Text(
                                        "加载中…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    pageError.isNotEmpty() -> androidx.compose.material3.TextButton(
                                        onClick = { scope.launch { loadPage(activeCategory, pageNo + 1) } },
                                    ) { Text("第 ${pageNo + 1} 页失败，点此重试（$pageError）", style = MaterialTheme.typography.bodySmall) }
                                    hasMore -> Button(
                                        onClick = { scope.launch { loadPage(activeCategory, pageNo + 1) } },
                                    ) {
                                        Text(
                                            if (pageCount > 0) "加载更多（第 ${pageNo + 1}/$pageCount 页）"
                                            else "加载更多（第 ${pageNo + 1} 页）",
                                        )
                                    }
                                    pageItems.isEmpty() -> Text(
                                        "该分类暂无内容",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    else -> Text(
                                        "已经到底了 · 共 ${if (pageTotal > 0) pageTotal else pageItems.size} 条",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 分类胶囊。不用 FilterChip 是为了不受 material3 版本差异影响（不同版本 chip 的
 * 默认高度与内边距差 4~8dp，而这个页面每一 dp 都在和片单列表抢位置）。
 */
@Composable
private fun CategoryChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val background = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
    val foreground = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(background)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 5.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = foreground,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
    }
}

/**
 * 收藏卡片。比片单卡片多两样东西：追剧进度行和「续看」按钮。
 *
 * 「续看」只在真的有续看地址时出现 —— 摆一个点了没反应的按钮，比不摆更糟。
 */
@Composable
private fun FavoriteCard(
    favorite: Favorite,
    note: String,
    canResume: Boolean,
    onOpen: () -> Unit,
    onResume: () -> Unit,
    onRemove: () -> Unit,
) {
    Card(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clickable(onClick = onOpen)
    ) {
        Column(Modifier.padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(favorite.title, style = MaterialTheme.typography.bodyLarge)
                    val meta = listOf(favorite.category, favorite.year).filter { it.isNotBlank() }.joinToString(" · ")
                    if (meta.isNotEmpty()) {
                        Text(
                            meta,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (canResume) {
                    Button(onClick = onResume) {
                        Text("续看", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    note,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (favorite.hasProgress) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.weight(1f),
                )
                androidx.compose.material3.TextButton(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp),
                    onClick = onRemove,
                ) {
                    Text(
                        "取消收藏",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** 收藏 → 片单条目：进详情时复用同一套 `openDetail(vod)`，不另开一条取详情的路径。 */
private fun Favorite.toVod(): Vod = Vod(
    id = vodId,
    name = title,
    category = category,
    year = year,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(
    detail: VodDetail,
    isFavorite: Boolean,
    onToggleFavorite: () -> Boolean,
    onPlay: (Int) -> Unit,
) {
    // 本地状态先亮起来：真的写盘在 Activity 侧，这里只负责让星星立刻变
    var starred by remember(isFavorite) { mutableStateOf(isFavorite) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(detail.vod.name) },
                actions = {
                    androidx.compose.material3.TextButton(onClick = { starred = onToggleFavorite() }) {
                        Text(
                            if (starred) "★ 已收藏" else "☆ 收藏",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (starred) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                },
            )
        }
    ) { padding ->
        Column(Modifier.padding(padding).padding(16.dp).fillMaxSize()) {
            Text(detail.vod.desc, style = MaterialTheme.typography.bodyMedium)
            Text("${detail.vod.year} · ${detail.vod.category}", style = MaterialTheme.typography.bodySmall)
            Text(
                "共 ${detail.lines.size} 条线路，点任意一集开始播放（会自动汇总同集的其他线路做备用）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(12.dp))

            detail.lines.forEach { line ->
                val isVip = "VIP" in line.flag
                Text(
                    "线路：${line.flag}${if (isVip) "  [需解析]" else "  [直链]"}",
                    style = MaterialTheme.typography.titleMedium,
                    color = if (isVip) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
                line.episodes.forEachIndexed { index, episode ->
                    Card(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp)
                            .clickable { onPlay(index) }
                    ) {
                        Row(Modifier.padding(12.dp)) {
                            Text("▶ ${episode.name}", style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}
