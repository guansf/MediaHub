package com.example.mediahub

import android.content.Context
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.example.mediahub.core.favorite.Favorite
import com.example.mediahub.core.history.WatchKind
import com.example.mediahub.core.history.WatchRecord
import com.example.mediahub.core.model.Vod
import com.example.mediahub.core.player.PlaylistMatcher
import com.example.mediahub.core.player.VodPlaylist
import com.example.mediahub.core.vod.CatalogCache
import com.example.mediahub.shim.PowDetector
import com.example.mediahub.core.vod.CatalogLoad
import com.example.mediahub.core.vod.SearchOutcome
import com.example.mediahub.core.vod.VodCategory
import com.example.mediahub.core.vod.VodPage
import com.example.mediahub.ui.theme.AppBottomBar
import com.example.mediahub.ui.theme.AppTab
import com.example.mediahub.ui.theme.ChannelTabs
import com.example.mediahub.ui.theme.EmptyState
import com.example.mediahub.ui.theme.MediaHubColors
import com.example.mediahub.ui.theme.MediaHubIcons
import com.example.mediahub.ui.theme.MediaHubTheme
import com.example.mediahub.ui.theme.PosterCard
import com.example.mediahub.ui.theme.PosterImage
import com.example.mediahub.ui.theme.PrimaryButton
import com.example.mediahub.ui.theme.SearchInputBar
import com.example.mediahub.ui.theme.SectionHeader
import com.example.mediahub.ui.theme.Space
import com.example.mediahub.ui.theme.StatusLine
import com.example.mediahub.ui.theme.StatusTone
import com.example.mediahub.ui.theme.Tag
import com.example.mediahub.ui.theme.posterFallbackColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 影视仓式首页：推荐入口 + 继续观看 + 海报墙。
 *
 * 以前首页和直播共用 MainActivity，底部「首页」点了等于没点。这里把它拆成独立的一页：
 * 首页读同一份点播源片单，直播仍是单独一页；四 Tab 不再互相冒充。
 */
class HomeActivity : ComponentActivity() {

    private val catalogCache by lazy {
        CatalogCache(VodCatalogCache(this), powProbe = { PowDetector.consumeRecent() })
    }
    private val favStore by lazy { FavoriteStore.get(this) }

    private var categoriesState by mutableStateOf<List<VodCategory>>(emptyList())
    private var reloadToken by mutableStateOf(0)
    private var resumeRecords by mutableStateOf<List<WatchRecord>>(emptyList())
    /** 首页「我的收藏」：只取当前站点的收藏，换源后跟着刷新。 */
    private var favoritesState by mutableStateOf<List<Favorite>>(emptyList())
    /** 片单状态提到 Activity：冷启动先把上次快照塞进来秒显，网络回来再替换。 */
    private var catalogState by mutableStateOf<CatalogLoad?>(null)
    /** 设置页换了配置源再按返回时，首页要重新拉片单，不能还挂着上一个源的推荐位。 */
    private var sourceUrlAtCreate = ""
    /** 上次成功拿到片单的时刻：回首页时据此判断该不该补一次网络请求。 */
    private var catalogLoadedAt = 0L
    /** 冷启动的第一次 onResume 不补拉：那时首屏加载正在跑，补拉只会多打一次请求。 */
    private var firstResume = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 和 MainActivity 一样先把真源恢复起来；init 现在是幂等的，进首页不会把真源打回演示源。
        AppState.init()
        AppState.ensureLocalProxy(this)
        AppState.startRestore(this)
        sourceUrlAtCreate = VodSourceStore.get(this).url()
        refreshResume()
        refreshFavorites()
        // 冷启动时 AppState 先在演示源上恢复，真实站点要等异步恢复完成；
        // 只等片单加载完再刷收藏会让首页顶栏在片单慢时长时间显示「收藏 0」
        // （这台设备上 catvod 片单能等 50 秒）。恢复一落地就按真实站点重算。
        lifecycleScope.launch {
            AppState.awaitRestore()
            refreshFavorites()
        }

        setContent {
            MediaHubTheme {
                HomeScreen(
                    resumeRecords = resumeRecords,
                    catalog = catalogState,
                    onCatalogLoaded = { catalogState = it },
                    categories = categoriesState,
                    reloadToken = reloadToken,
                    catalogLoader = { loadCatalog() },
                    onSearch = { keyword -> search(keyword) },
                    onCategoryPage = { category, page -> loadCategoryPage(category, page) },
                    onOpen = { vod -> openDetail(vod) },
                    onResumePlay = { record -> resumePlay(record) },
                    favorites = favoritesState,
                    onOpenFavorite = { favorite -> openDetailById(favorite.vodId) },
                    onOpenFavorites = { openFavorites() },
                    onOpenVod = { openVod() },
                    onOpenLive = { openLive() },
                    onOpenSettings = { openTab(SettingsActivity::class.java) },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshResume()
        refreshFavorites()
        if (firstResume) {
            firstResume = false
        } else if (catalogLoadedAt == 0L ||
            System.currentTimeMillis() - catalogLoadedAt > CATALOG_TTL_MS
        ) {
            // 回到首页时片单要么没成功拿过、要么过期了，才补一次。
            // 有内容且还新鲜时什么都不做：重拉会把首屏清空重画，
            // 用户看到的正是「切回来一片空白、要等它加载」。
            reloadToken += 1
            Log.i(TAG, "[CHECK] home catalog stale on resume, reload token=$reloadToken")
        }
        val configured = VodSourceStore.get(this).url()
        if (configured != sourceUrlAtCreate) {
            sourceUrlAtCreate = configured
            reloadToken += 1
            Log.i(TAG, "[CHECK] home source changed outside, reload url=$configured")
        }
    }

    /**
     * 刚播完一集回首页，继续观看要立刻变成新的那条。
     *
     * 只取点播、按剧去重：连看三集同一部剧只占一个位置，
     * 否则「继续观看」永远只有那一部剧的几集，看着像只记住了三个视频。
     */
    private fun refreshResume() {
        val records = WatchHistoryStore.get(this).resumableVod(RESUME_LIMIT)
        resumeRecords = records
        Log.i(TAG, "[CHECK] home resume entries=${records.size} ${records.map { it.title }}")
    }

    /** 收藏和观看记录一样按站点隔离：进页面、从详情/收藏页回来都要重读。 */
    private fun refreshFavorites() {
        val site = AppState.siteKey()
        favoritesState = favStore.onSite(site)
        Log.i(TAG, "[CHECK] home favorites site=$site count=${favoritesState.size}")
    }

    /** 片单来自点播页同一份缓存：首页与点播页看到的列表必须一致。 */
    private suspend fun loadCatalog(): CatalogLoad {
        // 冷启动第一件事：把上次成功的片单先摆上屏，不等配置恢复也不等网络。
        // 实测这台机器上从进首页到网络片单回来要 20 多秒，空等就是一片空白。
        if (catalogState == null) {
            catalogCache.peekLatest()?.let { catalogState = it }
        }
        // 杀进程重进时启动恢复还在联网：不等它就会用演示源拉一遍片单，
        // 而且这一份「成功」的演示片单会把 catalogLoadedAt 顶掉，十分钟内不再重试。
        AppState.awaitRestore()
        val siteId = catalogSiteId()
        val load = withContext(Dispatchers.IO) {
            try {
                val ok = catalogCache.onLoaded(siteId, AppState.source.spider.homeContent())
                Log.i(
                    TAG,
                    "[CHECK] home catalog: ${ok.items.size} origin=${ok.origin} mode=${AppState.mode} site=$siteId",
                )
                if (ok.items.isNotEmpty()) catalogLoadedAt = System.currentTimeMillis()
                ok
            } catch (e: Exception) {
                val failed = catalogCache.onFailed(siteId, e.message)
                Log.e(TAG, "[CHECK] home catalog failed: ${e.message} cached=${failed.items.size}")
                failed
            }
        }
        // 分类取不到时保留上一次的分类表，不用空列表覆盖：分类条消失比
        // 分类暂时是旧的更让人困惑。
        val cats: List<VodCategory>? = withContext(Dispatchers.IO) {
            try {
                AppState.source.spider.loadCategories()
            } catch (e: Exception) {
                Log.e(TAG, "[CHECK] home categories failed: ${e.message}")
                null
            }
        }
        if (cats != null) categoriesState = cats
        // 启动恢复完成后 siteKey 可能从 demo 变成真实站点，收藏要按新站点重算。
        refreshFavorites()
        // 片单就绪说明源站已经恢复，这时再给老记录补海报，避免冷启动打到演示源。
        fillResumePosters()
        return load
    }

    /**
     * 老版本的观看记录没有 pic 字段，首页拿不到海报。
     * 按剧名搜一次把图补上并写回历史；补不到就由卡片显示片名首字占位。
     * 整段异步吞异常，绝不影响首页首屏。
     */
    private fun fillResumePosters() {
        val missing = resumeRecords.filter { it.pic.isBlank() }
        if (missing.isEmpty()) return
        val store = WatchHistoryStore.get(this)
        lifecycleScope.launch {
            // 串行：没海报的都是老记录，一条条补；并发十条会同时打站点搜索，
            // 冷启动本来就在抢带宽（这台机器上片单要 20 多秒才回来）
            missing.forEach { record ->
                val base = record.title.substringBefore(" · ")
                val pic = withContext(Dispatchers.IO) {
                    try {
                        val results = AppState.searchService.search(base).results
                        results.firstOrNull { it.name == base && it.pic.isNotBlank() }?.pic
                            ?: results.firstOrNull { it.pic.isNotBlank() }?.pic.orEmpty()
                    } catch (_: Exception) {
                        ""
                    }
                }
                if (pic.isBlank()) return@forEach
                store.updatePic(record.key, pic)
                resumeRecords = resumeRecords.map {
                    if (it.key == record.key) it.copy(pic = pic) else it
                }
            }
        }
    }

    private suspend fun loadCategoryPage(category: VodCategory, page: Int): VodPage =
        withContext(Dispatchers.IO) {
            try {
                AppState.source.spider.categoryPage(category, page)
            } catch (e: Exception) {
                Log.e(TAG, "[CHECK] home category failed cat=${category.name} page=$page err=${e.message}")
                throw e
            }
        }

    private suspend fun search(keyword: String): SearchOutcome = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        try {
            val outcome = AppState.searchService.search(keyword)
            Log.i(TAG, "[CHECK] home search keyword=${outcome.keyword} results=${outcome.results.size} cost=${System.currentTimeMillis() - started}ms")
            outcome
        } catch (e: Exception) {
            Log.e(TAG, "[CHECK] home search failed: ${e.message}")
            SearchOutcome(keyword, emptyList(), "error")
        }
    }

    private fun catalogSiteId(): String {
        val site = AppState.source.site?.api?.takeIf { it.isNotBlank() } ?: AppState.source.spider.name
        return "${AppState.mode}:$site"
    }

    private fun openDetail(vod: Vod) {
        Log.i(TAG, "[CHECK] home open detail id=${vod.id} name=${vod.name}")
        startActivity(detailIntent(this, vod.id))
    }

    private fun openDetailById(vodId: String) {
        Log.i(TAG, "[CHECK] home open favorite detail id=$vodId")
        startActivity(detailIntent(this, vodId))
    }

    /**
     * 首页进收藏夹：带参数进点播页的收藏视图。
     * 不能用 openTab（REORDER_TO_FRONT 复用已有实例时新 Intent 会丢），
     * 与首页进详情同属带参二级跳转，返回时自然回到首页。
     */
    private fun openFavorites() {
        Log.i(TAG, "[CHECK] home open favorites count=${favoritesState.size}")
        startActivity(Intent(this, VodActivity::class.java).apply {
            putExtra("showFavorites", true)
        })
    }

    private fun resumePlay(record: WatchRecord) {
        Log.i(TAG, "[CHECK] home resume play title=${record.title} at=${record.positionMs}ms vodId=${record.vodId}")
        startActivity(Intent(this, PlayerActivity::class.java).apply {
            putExtra("name", record.title)
            putExtra("url", record.url)
            putExtra("kind", record.kind.name)
            // 带上站点 id：引擎会写进观看记录，下次续播还能回来补清单
            putExtra("vodId", record.vodId)
            putExtra("pic", record.pic)
            putExtra("switchAt", android.os.SystemClock.elapsedRealtime())
        })
        // 起播是即时的，清单是补的：先保证能看，再补上「播完接下一集」
        hydratePlaylist(record)
    }

    /**
     * 「继续观看」只有一条播放地址，没有剧集清单，也没有同集的其它线路。
     *
     * 起播后异步问一次详情，把清单和同集其它线路一并补齐：清单供自动连播，
     * 线路供播放页手动切换。补不上的代价只是少一次自动连播/切线路，
     * 绝不影响正在播的内容，所以整段都吞异常。
     */
    private fun hydratePlaylist(record: WatchRecord) {
        if (record.kind != WatchKind.VOD || record.title.isBlank()) return
        lifecycleScope.launch {
            // 先等播放器把标题写出来，再决定要不要发网络请求：
            // 缓存命中时引擎已经有清单和线路，这一次搜索+详情纯属白发
            val engine = awaitEngine() ?: return@launch
            val keyword = record.title.substringBefore(" · ")
            fun stillPlaying(): Boolean = engine.currentTitle().contains(keyword)
            if (!stillPlaying()) {
                Log.i(TAG, "[CHECK] resume hydrate dropped: 当前在播 ${engine.currentTitle()}")
                return@launch
            }
            if (engine.hasPlaylist() && engine.state.value.candidates.size > 1) {
                Log.i(TAG, "[CHECK] resume hydrate skipped: 清单与线路已就绪")
                return@launch
            }
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    val playlist = loadPlaylist(record) ?: return@runCatching null
                    val index = PlaylistMatcher.indexOf(playlist, record.title)
                    if (index < 0) {
                        Log.w(TAG, "[CHECK] resume playlist no episode match: ${playlist.title} title=${record.title}")
                        return@runCatching null
                    }
                    val source = AppState.source
                    val candidates = VodCandidateResolver.resolve(
                        source.spider,
                        source.dispatcher,
                        playlist.episodes[index],
                    )
                    Triple(playlist, index, candidates)
                }.onFailure {
                    Log.e(TAG, "[CHECK] resume hydrate failed: ${it.message}")
                }.getOrNull()
            } ?: return@launch
            // IO 期间用户可能已经换了片，合并前再确认一次，别把别的剧的线路灌进来
            if (!stillPlaying()) {
                Log.i(TAG, "[CHECK] resume hydrate dropped after io: 当前在播 ${engine.currentTitle()}")
                return@launch
            }
            val (playlist, index, candidates) = loaded
            val added = engine.mergeCandidates(candidates)
            Log.i(TAG, "[CHECK] resume candidates ready: +$added title=${record.title}")
            if (!engine.hasPlaylist()) {
                Log.i(TAG, "[CHECK] resume playlist ready: ${playlist.title} ep=${index + 1}/${playlist.episodes.size}")
                engine.attachPlaylist(playlist, index)
            }
        }
    }

    /** 等播放服务把当前内容接上（标题非空），最多约 2 秒。 */
    private suspend fun awaitEngine(): PlaybackEngine? {
        repeat(8) {
            val engine = PlaybackBridge.current()
            if (engine != null && engine.currentTitle().isNotEmpty()) return engine
            delay(250)
        }
        return PlaybackBridge.current()
    }

    /**
     * 拉这部剧的剧集清单：记录里有站点 id 就按 id 取，没有（老记录）就按剧名搜一次。
     * 恢复逻辑与播放器播完时的兜底共用 [PlaylistRecovery]，两条路径口径一致。
     */
    private fun loadPlaylist(record: WatchRecord): VodPlaylist? =
        PlaylistRecovery.resolve(AppState.source.spider, record.title, record.vodId)

    private fun openVod() {
        openTab(VodActivity::class.java)
    }

    private fun openLive() {
        openTab(MainActivity::class.java)
    }

    companion object {
        const val TAG = "MediaHub"

        /**
         * 「继续观看」最多显示几条。
         *
         * 原来是 3，写死在 refreshResume 里——历史存了 30 条也只看得到 3 条。
         * 横向可滑，一屏露 3 张半，10 条够翻两三下又不会滑不到头。
         */
        private const val RESUME_LIMIT = 10

        /** 首页/搜索点到条目时，直接进点播页的详情，不让用户再找一遍片名。 */
        fun detailIntent(context: Context, vodId: String): Intent =
            Intent(context, VodActivity::class.java).apply {
                putExtra("vodDetailId", vodId)
            }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    resumeRecords: List<WatchRecord>,
    /** 由 Activity 持有：冷启动时先注入上次快照，网络回来再替换。 */
    catalog: CatalogLoad?,
    onCatalogLoaded: (CatalogLoad) -> Unit,
    categories: List<VodCategory>,
    reloadToken: Int,
    catalogLoader: suspend () -> CatalogLoad,
    onSearch: suspend (String) -> SearchOutcome,
    onCategoryPage: suspend (VodCategory, Int) -> VodPage,
    onOpen: (Vod) -> Unit,
    onResumePlay: (WatchRecord) -> Unit,
    favorites: List<Favorite>,
    onOpenFavorite: (Favorite) -> Unit,
    onOpenFavorites: () -> Unit,
    onOpenVod: () -> Unit,
    onOpenLive: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    var keyword by remember { mutableStateOf("") }
    var outcome by remember { mutableStateOf<SearchOutcome?>(null) }
    var category by remember { mutableStateOf<VodCategory?>(null) }
    var pageItems by remember { mutableStateOf<List<Vod>>(emptyList()) }
    /** 分类当前页与是否还有下一页：首页只拉第一页就没了下文，用户只能去点播页翻。 */
    var pageNo by remember { mutableStateOf(1) }
    var hasMore by remember { mutableStateOf(false) }
    var paging by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var selectedTab by remember { mutableStateOf(0) }
    // 搜索进行中：输入条显示转圈，同时挡住重复提交（等不到结果连点会把源站打限流）
    var searching by remember { mutableStateOf(false) }
    var searchKeyword by remember { mutableStateOf("") }
    var searchJob by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()

    // 换 Tab 回来重新拉一次片单：设置页换源后，首页不能还挂着上一个源的推荐位。
    androidx.compose.runtime.LaunchedEffect(reloadToken) {
        val load = catalogLoader()
        onCatalogLoaded(load)
        status = when {
            load.failed -> "片单加载失败：${load.error.orEmpty().take(40)}"
            load.fromCache ->
                "${load.error.orEmpty().ifBlank { "站点暂时没返回" }}，显示的是${load.ageLabel()}保存的片单"
            load.items.isEmpty() -> "片单为空，可去点播页检查配置源"
            else -> ""
        }
    }

    val tabLabels = remember(categories) {
        listOf("推荐") + categories.take(6).map { it.name } + listOf("直播")
    }
    val allItems = catalog?.items.orEmpty()

    // 单一视图原则：搜索结果和分类结果互斥，不能同时挂在同一个列表上。
    val shown = when {
        outcome != null -> outcome!!.results
        category != null -> pageItems
        else -> allItems
    }
    val featured = allItems.firstOrNull()
    // 每行 3 张；chunked 只在列表变化时算一次，不然每次重组都重新切一份出来
    val rows = remember(shown) { shown.chunked(3) }

    fun clearSearch() {
        searchJob?.cancel()
        searching = false
        keyword = ""
        outcome = null
    }

    /**
     * 提交搜索：必须等用户按下「搜索」键才发请求，逐字触发会把源站打爆。
     *
     * 同一个关键词正在搜时再按一次直接忽略：以前每次都新起协程，用户等不及
     * 连按几下就叠出好几个并发请求，源站限流后全部超时，越点越慢。
     */
    fun submitSearch() {
        val kw = keyword.trim()
        if (kw.isEmpty()) {
            status = "请输入关键词"
            return
        }
        if (searching && kw == searchKeyword) return
        category = null
        searching = true
        searchKeyword = kw
        status = "正在搜索「$kw」…"
        // 换了关键词才取消上一次：旧结果晚回来时不会覆盖新关键词的结果
        searchJob?.cancel()
        searchJob = scope.launch {
            val result = onSearch(kw)
            outcome = result
            searching = false
            // 成功时清空状态行：标题已经显示「搜索「kw」」，右侧已显示「N 条」，
            // 再挂一行「搜索「kw」：N 条」是同一句话重复三遍。
            status = when (result.state) {
                "empty" -> "请输入关键词"
                "error" -> "搜索失败，可去点播页重试"
                else -> ""
            }
        }
    }

    fun openCategory(cat: VodCategory?, index: Int) {
        if (cat == null) {
            scope.launch {
                onCatalogLoaded(catalogLoader())
                outcome = null
                category = null
                pageItems = emptyList()
                pageNo = 1
                hasMore = false
                status = "已回到推荐片单"
            }
            return
        }
        selectedTab = index
        outcome = null
        status = "正在加载「${cat.name}」…"
        scope.launch {
            try {
                val result = onCategoryPage(cat, 1)
                pageItems = result.items
                pageNo = result.page
                hasMore = result.hasMore
                category = cat
                status = "「${cat.name}」第 ${result.page} 页：${result.items.size} 条"
            } catch (e: Exception) {
                status = "「${cat.name}」加载失败：${e.message.orEmpty().take(40)}"
            }
        }
    }

    /** 分类翻页：接着上一页往后追加，失败时已有内容不丢。 */
    fun loadMoreCategory() {
        val cat = category ?: return
        if (paging || !hasMore) return
        paging = true
        scope.launch {
            try {
                val result = onCategoryPage(cat, pageNo + 1)
                pageItems = pageItems + result.items
                pageNo = result.page
                hasMore = result.hasMore
                status = if (result.items.isEmpty()) {
                    "「${cat.name}」没有更多了"
                } else {
                    "「${cat.name}」已加载 ${pageItems.size} 条"
                }
            } catch (e: Exception) {
                status = "第 ${pageNo + 1} 页加载失败：${e.message.orEmpty().take(40)}"
            } finally {
                paging = false
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            AppBottomBar(current = AppTab.HOME, onSelect = { tab ->
                when (tab) {
                    AppTab.HOME -> Unit
                    AppTab.LIVE -> onOpenLive()
                    AppTab.VOD -> onOpenVod()
                    AppTab.SETTINGS -> onOpenSettings()
                }
            })
        },
        topBar = {
            TopAppBar(
                title = {
                    // 标题左边的橙红小方块去掉了：它每屏都在，占掉强调色预算里的一处，
                    // 却没传达任何信息。品牌感交给字重，不靠色块。
                    Text(
                        "MediaHub",
                        maxLines = 1,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                },
                colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
                actions = {
                    TextButton(
                        onClick = onOpenFavorites,
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(
                            horizontal = Space.sm,
                            vertical = Space.xs,
                        ),
                    ) {
                        Icon(
                            MediaHubIcons.Star,
                            contentDescription = "我的收藏",
                            tint = MediaHubColors.TextSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(Space.xs))
                        Text(
                            "收藏 ${favorites.size}",
                            style = MaterialTheme.typography.labelLarge,
                            color = MediaHubColors.TextSecondary,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier
                .padding(padding)
                .fillMaxSize(),
        ) {
            item {
                // 搜索框统一走 SearchInputBar：原来这里是 Material OutlinedTextField + Button，
                // 和直播页那套胶囊条不是同一个东西，两页放一起像两个 App。
                // 提交改成按输入法「搜索」键，不再额外放一个按钮——搜索框右边已经有清空键了。
                SearchInputBar(
                    value = keyword,
                    onValueChange = { keyword = it },
                    hint = "搜索片名 / 分类",
                    loading = searching,
                    onSubmit = { submitSearch() },
                    modifier = Modifier.padding(horizontal = Space.lg),
                )
                Spacer(Modifier.height(Space.md))
                ChannelTabs(
                    items = tabLabels,
                    selectedIndex = selectedTab,
                    onSelect = { index ->
                        if (tabLabels[index] == "直播") {
                            onOpenLive()
                            return@ChannelTabs
                        }
                        selectedTab = index
                        if (index == 0) {
                            openCategory(null, 0)
                        } else {
                            val cat = categories.getOrNull(index - 1)
                            if (cat != null) openCategory(cat, index)
                        }
                    },
                    modifier = Modifier.padding(horizontal = Space.lg),
                )
                Spacer(Modifier.height(Space.md))
            }

            // 首页 Banner：影视仓把正在推荐的一条压在大图上，点图直接进详情。
            if (featured != null && outcome == null && category == null) {
                item {
                    HomeBanner(
                        vod = featured,
                        onClick = { onOpen(featured) },
                        modifier = Modifier.padding(horizontal = Space.lg),
                    )
                    Spacer(Modifier.height(Space.lg))
                }
            }

            if (resumeRecords.isNotEmpty() && outcome == null && category == null) {
                item {
                    Column(Modifier.padding(horizontal = Space.lg)) {
                        SectionHeader(title = "继续观看", trailing = "最近 ${resumeRecords.size} 条")
                        Spacer(Modifier.height(Space.md))
                        val resumeListState = rememberLazyListState()
                        // 置顶项换了（刚看完一部回首页）就把列表拉回起点：
                        // 否则停在原来的滑动位置，新记录正好落在屏幕外，看着像没更新
                        LaunchedEffect(resumeRecords.firstOrNull()?.key) {
                            if (resumeRecords.isNotEmpty()) resumeListState.scrollToItem(0)
                        }
                        LazyRow(
                            state = resumeListState,
                            horizontalArrangement = Arrangement.spacedBy(Space.md),
                        ) {
                            // key 用记录主键：补海报、换集后重排，卡片不会整行重建
                            items(resumeRecords, key = { it.key }) { record ->
                                // 记录自带海报是新路径；老记录没有 pic，才退回片单按剧名找。
                                // 片名带「· 第 N 集」后缀，必须去掉再比，否则永远匹配不上。
                                val base = record.title.substringBefore(" · ")
                                val fallback = allItems.firstOrNull { it.name == record.title }
                                    ?: allItems.firstOrNull { it.name == base || base.startsWith(it.name) }
                                val poster = record.pic.ifBlank { fallback?.pic.orEmpty() }
                                ResumeCard(
                                    title = record.title.substringBefore(" · "),
                                    // 集数单独给：按剧去重后一行只剩一部剧，卡片宽度不够把
                                    // 「剧名 · 第N集」整串放下，截断后就看不出续的是哪一集
                                    episode = record.title.substringAfter(" · ", "").trim(),
                                    pic = poster,
                                    progress = record.positionLabel(),
                                    percent = record.percent() ?: 0,
                                    onClick = { onResumePlay(record) },
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(Space.lg))
                }
            }

            // 我的收藏：把「收藏了但找不到在哪看」这件事在首屏解决掉。
            if (favorites.isNotEmpty() && outcome == null && category == null) {
                item {
                    Column(Modifier.padding(horizontal = Space.lg)) {
                        SectionHeader(
                            title = "我的收藏",
                            trailing = "查看全部 ›",
                            onTrailingClick = onOpenFavorites,
                        )
                        Spacer(Modifier.height(Space.md))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(Space.md)) {
                            items(favorites, key = { it.key }) { favorite ->
                                // 收藏只存标题等短字段，海报从当前片单里按 vodId 取；
                                // 片单还没到/这条不在首页时由 PosterCard 用片名首字兜底。
                                val pic = catalog?.items
                                    ?.firstOrNull { it.id == favorite.vodId }
                                    ?.pic.orEmpty()
                                PosterCard(
                                    title = favorite.title,
                                    pic = pic,
                                    onClick = { onOpenFavorite(favorite) },
                                    modifier = Modifier.width(96.dp),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(Space.lg))
                }
            }

            item {
                Column(Modifier.padding(horizontal = Space.lg)) {
                    val title = when {
                        outcome != null -> "搜索「${outcome!!.keyword}」"
                        category != null -> "分类「${category!!.name}」"
                        else -> "最新热门"
                    }
                    val browsing = outcome == null && category == null
                    // 标题行只放两样东西：标题 + 右侧一个动作。
                    // 以前这里是「标题 + 计数 + 状态行 + 左对齐的查看全部按钮」四样，
                    // 每个分区都因此多出一行留白，整页节奏被拉散。
                    SectionHeader(
                        title = title,
                        trailing = if (browsing) "查看全部 ›" else "${shown.size} 条",
                        onTrailingClick = if (browsing) onOpenVod else null,
                    )
                    if (status.isNotBlank()) {
                        Spacer(Modifier.height(Space.sm))
                        StatusLine(
                            status,
                            tone = if (status.contains("失败")) StatusTone.Error else StatusTone.Neutral,
                        )
                    }
                    if (shown.isEmpty()) {
                        Spacer(Modifier.height(Space.sm))
                        // 搜索无结果和片单为空不是一回事：前者不该让用户去「刷新片单」，
                        // 也不该暗示源坏了。
                        if (outcome != null && outcome!!.state != "error") {
                            EmptyState(
                                text = "没有找到「${outcome!!.keyword}」相关影片，换个关键词试试",
                            )
                        } else {
                            // 空态走统一组件：以前这里是手写的 Card + 标题 + 说明 + 按钮，
                            // 和 EmptyState 是两套写法。
                            EmptyState(
                                text = "暂时没有片单，去点播页检查配置源",
                                action = {
                                    PrimaryButton(
                                        text = "刷新片单",
                                        onClick = {
                                            scope.launch {
                                                onCatalogLoaded(catalogLoader())
                                                clearSearch()
                                            }
                                        },
                                    )
                                },
                            )
                        }
                    }
                }
            }

            items(rows, key = { row -> row.first().id }) { row ->
                Row(
                    Modifier
                        .padding(horizontal = Space.lg, vertical = Space.xs)
                        .fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Space.sm),
                ) {
                    row.forEach { vod ->
                        Box(Modifier.weight(1f)) {
                            PosterCard(
                                title = vod.name,
                                pic = vod.pic,
                                onClick = { onOpen(vod) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    // 最后一行不足 3 张时用空位补齐，否则 weight(1f) 会把剩下的海报撑满整行
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }

            // 分类分页：首页以前只拉第一页就没了，用户想在首页多看几页只能跳到点播页
            if (category != null && (hasMore || paging)) {
                item {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = Space.md),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (paging) {
                            Text(
                                "正在加载第 ${pageNo + 1} 页…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            // 加载更多是次级动作：不用按钮，文字链即可，避免和「刷新片单」抢主操作位
                            Text(
                                "加载更多",
                                style = MaterialTheme.typography.labelLarge,
                                color = MediaHubColors.TextSecondary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(Space.sm))
                                    .clickable { loadMoreCategory() }
                                    .padding(horizontal = Space.lg, vertical = Space.sm),
                            )
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(Space.xl)) }
        }
    }
}

@Composable
private fun HomeBanner(
    vod: Vod,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .fillMaxWidth()
            .height(156.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MediaHubColors.SurfaceMuted)
            .clickable(onClick = onClick),
    ) {
        if (vod.pic.isNotBlank()) {
            PosterImage(
                url = vod.pic,
                contentDescription = vod.name,
                modifier = Modifier.fillMaxSize(),
                // 整宽 Banner 最多 1080px 宽，按卡片尺寸降采样会发虚
                maxWidthPx = 1080,
            )
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color(0xDD1B1F2A)),
                    ),
                ),
        )
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .padding(Space.lg),
        ) {
            // 「专题」压在海报上：白字 + 半透明黑底，任何亮度的图片上都能读。
            // 强调色留给底栏选中项和进度条。
            Tag("专题", color = Color.White, containerColor = Color(0x66000000))
            Spacer(Modifier.height(Space.sm))
            Text(
                vod.name,
                style = MaterialTheme.typography.titleLarge,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = listOf(vod.category, vod.year).filter { it.isNotBlank() }.joinToString(" · ")
            if (meta.isNotBlank()) {
                Text(
                    meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.84f),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun ResumeCard(
    title: String,
    episode: String,
    pic: String,
    progress: String,
    percent: Int,
    onClick: () -> Unit,
) {
    // 用 Surface + 描边而不是裸 Card：MediaCard 自带 12dp 内边距，这里图片要顶到边，
    // 套不上；分层语言保持一致（白底 + 1dp 描边 + 0 阴影）。
    androidx.compose.material3.Surface(
        modifier = Modifier
            // 116 而不是 104：按剧去重后标题要能看出「第几集」，窄一点就被省略掉
            .width(116.dp)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = MediaHubColors.Surface,
        shadowElevation = 0.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, MediaHubColors.Outline),
    ) {
        Column {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(70.dp)
                    // 占位色和 PosterCard 用同一套：原来的浅灰底 + 白字在浅色页面上
                    // 几乎看不见，看着像「加载失败」而不是「海报还没到」。
                    .background(posterFallbackColor(title)),
            ) {
                // 首字兜底垫在图片下方：海报还在下、或者防盗链拿不到时，
                // 显示的是一块和剧名对得上的色底，而不是无信息的灰块
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = title.take(1),
                        style = MaterialTheme.typography.titleLarge,
                        color = Color.White.copy(alpha = 0.82f),
                    )
                }
                if (pic.isNotBlank()) {
                    PosterImage(url = pic, contentDescription = title, modifier = Modifier.fillMaxSize())
                }
            }
            Column(Modifier.padding(horizontal = Space.sm, vertical = Space.sm)) {
                Text(
                    title,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    // 单集片没有「· 第N集」，只显示进度
                    text = if (episode.isBlank()) progress else "$episode · $progress",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(Space.xs))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(MediaHubColors.SurfaceMuted),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(percent.coerceIn(0, 100) / 100f)
                            .height(3.dp)
                            .background(MediaHubColors.Accent),
                    )
                }
            }
        }
    }
}

/**
 * 片单的「新鲜期」。
 *
 * 10 分钟内回到首页直接用现有内容，不重拉：一次片单请求在这台机器上要 5～10 秒，
 * 每次都重拉就等于每次切回来都先白屏一会儿。超过这个时间才在后台补一次，
 * 补的时候旧内容仍然留在屏幕上，不会清空重画。
 */
private const val CATALOG_TTL_MS = 10 * 60_000L
