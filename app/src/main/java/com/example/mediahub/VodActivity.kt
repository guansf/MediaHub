package com.example.mediahub

import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope

import com.example.mediahub.core.favorite.Favorite
import com.example.mediahub.core.history.WatchRecord
import com.example.mediahub.core.model.Vod

import com.example.mediahub.core.player.CandidateCodec
import com.example.mediahub.core.player.PlayCandidate
import com.example.mediahub.core.player.PlaylistBuilder
import com.example.mediahub.core.player.PlaylistCodec
import com.example.mediahub.core.player.Quality
import com.example.mediahub.core.vod.CatalogCache
import com.example.mediahub.core.vod.CatalogLoad
import com.example.mediahub.core.vod.CatalogOrigin
import com.example.mediahub.core.vod.SearchOutcome
import com.example.mediahub.core.vod.VodCategory
import com.example.mediahub.core.vod.VodDetail
import com.example.mediahub.core.vod.VodPage
import com.example.mediahub.ui.theme.AppTab
import com.example.mediahub.ui.theme.AppBottomBar
import com.example.mediahub.ui.theme.EmptyState
import com.example.mediahub.ui.theme.PosterCard
import com.example.mediahub.ui.theme.MediaCard
import com.example.mediahub.ui.theme.MediaHubColors
import com.example.mediahub.ui.theme.MediaHubTheme
import com.example.mediahub.ui.theme.SectionHeader
import com.example.mediahub.ui.theme.StatusLine
import com.example.mediahub.ui.theme.StatusTone
import com.example.mediahub.ui.theme.Tag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 加载真实源的结果。
 *
 * [ok] 不能靠 message 前缀猜：成功要落盘地址，失败要回滚输入框，
 * 两件事正好相反，靠字符串判断迟早出错。
 */
data class LoadOutcome(val ok: Boolean, val message: String)
class VodActivity : ComponentActivity() {

    private val spider get() = AppState.source.spider
    private val dispatcher get() = AppState.source.dispatcher
    private val searchService get() = AppState.searchService

    /**
     * 片单快照缓存。断网时能退回上一份列表，但界面会标明"几小时前"，
     * 不把旧列表伪装成刚拉的 —— 片单会随时间变旧，静默顶替比空列表更坑。
     */
    private val catalogCache by lazy { CatalogCache(VodCatalogCache(this)) }

    /** 片单状态提到 Activity：冷启动先把上次快照塞进来秒显，网络回来再替换。 */
    private var catalogState by mutableStateOf<CatalogLoad?>(null)

    private var labelState by mutableStateOf("")

    /**
     * 设置页换过源之后自增，推给 [VodScreen] 触发片单重拉。
     *
     * 配置源的唯一编辑入口在设置页，点播页只是展示 —— 用户改完源按返回回到这里，
     * 片单还是旧的会让人以为没生效。
     */
    private var reloadToken by mutableStateOf(0)

    /** 上次看到的源地址。和 store 比对，用来判断「源在别处被换过」。 */
    private var lastSeenSourceUrl = ""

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        labelState = sourceLabel()
        Log.i(TAG, "[CHECK] vod catalog mode=${AppState.mode} real=${AppState.isReal}")
        Log.i(TAG, "[CHECK] parsers registered: ${dispatcher.resolverNames}")
        refreshFavorites()

        // 首页点海报进详情：直接带 vod_id 过来，避免让用户再搜一遍片名。
        // 这里只传 id 不传详情对象：详情数据必须走当前源的 spider，传对象会跨源串数据。
        intent.getStringExtra("vodDetailId")?.takeIf { it.isNotBlank() }?.let { vodId ->
            Log.i(TAG, "[CHECK] vod detail requested from intent id=$vodId")
            lifecycleScope.launch {
                AppState.awaitRestore()
                openDetailById(vodId)
            }
        }

        // adb 设源入口：中文域名没法用 `input text` 输入，只能这样传入 UTF-8 地址。
        // 走的是和界面手填完全相同的 loadReal 路径。
        val presetUrl = intent.getStringExtra("vodSourceUrl")
        if (!presetUrl.isNullOrBlank() && savedInstanceState == null) {
            Log.i(TAG, "[CHECK] vod source preset via intent url=$presetUrl")
            // 先落盘再建界面：地址框的初始值来自 store，晚一步写就会先显示旧地址
            VodSourceStore.get(this).save(presetUrl)
            lifecycleScope.launch {
                // 先等启动恢复跑完，否则恢复线程可能拿旧地址把刚设的地址覆盖掉
                AppState.awaitRestore()
                loadReal(presetUrl)
                labelState = sourceLabel()
            }
        }

        // 记下进页面时的源地址：onResume 靠它判断源是否在设置页被换过。
        // 必须在 preset 落盘之后读，否则 intent 入口会被自己误判成「外部换源」。
        lastSeenSourceUrl = VodSourceStore.get(this).url()

        setContent {
            MediaHubTheme {
                VodScreen(
                    sourceLabel = labelState,
                    searchHistory = searchService.history,
                    categories = categoriesState,
                    favorites = favoritesState,
                    favoriteIds = favoriteIdsState,
                    favoriteNotes = favoriteNotesState,
                    resumableFavorites = resumableFavorites,
                    otherSiteFavorites = otherSiteFavorites,
                    catalog = catalogState,
                    onCatalogLoaded = { catalogState = it },
                    catalogLoader = { loadCatalog() },
                    onSearch = { keyword -> search(keyword) },
                    onCategoryPage = { category, page -> loadCategoryPage(category, page) },
                    onOpen = { vod -> openDetail(vod) },
                    onToggleFavorite = { vod -> toggleFavorite(vod) },
                    onOpenFavorite = { favorite -> openDetail(favorite.toVod()) },
                    onResumeFavorite = { favorite -> resumeFavorite(favorite) },
                    onRemoveFavorite = { favorite -> removeFavorite(favorite) },
                    reloadToken = reloadToken,
                    onOpenSettings = {
                        Log.i(TAG, "[CHECK] vod open settings from source row")
                        openTab(SettingsActivity::class.java)
                    },
                    onOpenHome = { openTab(HomeActivity::class.java) },
                    onOpenLive = { openTab(MainActivity::class.java) },
                )
            }
        }
    }

    /** 从播放页回来时进度变了，收藏列表里的「看到哪儿」得跟着更新。 */
    override fun onResume() {
        super.onResume()
        refreshFavorites()
        syncSourceFromStore()
    }

    /**
     * 把设置页改过的配置源同步进界面。
     *
     * 设置页和点播页在同一个进程里，AppState 已经被换掉了，但 Composable 里的
     * `sourceLabel` 和片单还是进页面时那份 —— 不推一次 token，用户会看到
     * 「标题写着新源、列表还是旧片单」，然后怀疑自己改错了。
     */
    private fun syncSourceFromStore() {
        val configured = VodSourceStore.get(this).url()
        if (configured == lastSeenSourceUrl) return
        lastSeenSourceUrl = configured
        labelState = sourceLabel()
        reloadToken += 1
        Log.i(TAG, "[CHECK] vod source changed outside, reload catalog url=$configured label=$labelState")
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

    private fun sourceLabel(): String = when {
        // 源名自身已经带「动态源」语义（JS / JAR / CSP），标题里再拼一次会变成
        // 「动态源 · JAR(catvod) 动态源」，看着像两个源
        // 动态源的名字本身已带来源类型（JS / JAR / CSP），再拼「动态源 ·」会把
        // TopAppBar 撑成两行，把下方列表又挤掉一截
        AppState.mode == AppState.SourceMode.DYNAMIC -> AppState.source.spider.name.removeSuffix(" 动态源")
        // 真实源只说「哪份配置」（饭太硬 / 创享影视）。解析后锁定的是哪个站点是内部实现，
        // 摆在标题里会让人以为自己填错了地址；站点名仍留在日志的 csp auto ready 里。
        AppState.isReal -> AppState.sourceTitle.ifBlank { "真实源 · ${AppState.source.spider.name}" }
        else -> "内置演示片单"
    }

    /**
     * IO 线程取片单。成功顺手落盘，失败回退落盘快照；两者都不成立才如实报错。
     *
     * 返回 [CatalogLoad] 而不是 `List<Vod>`：空列表会把「站点确实没内容」
     * 「断网但还有旧列表」「断网且连缓存都没有」混成同一个空白界面，
     * 用户分不清该点刷新还是该换源。
     */
    private suspend fun loadCatalog(): CatalogLoad {
        // 冷启动第一件事：把上次成功的片单先摆上屏，不等配置恢复也不等网络。
        // 实测网络片单要 20 多秒才回来，空等就是一片空白。
        if (catalogState == null) {
            catalogCache.peekLatest()?.let { catalogState = it }
        }
        // 杀进程重进时，启动恢复可能还在联网拉配置。先等它落地，
        // 否则首屏会用演示源拉一遍片单，用户以为"自动恢复没生效"。
        // 幂等：已恢复完或没配地址时立即返回。
        if (AppState.awaitRestore()) {
            labelState = sourceLabel()
        }
        val siteId = catalogSiteId()
        val load = withContext(Dispatchers.IO) {
            try {
                val ok = catalogCache.onLoaded(siteId, spider.homeContent())
                Log.i(
                    TAG,
                    "[CHECK] vod catalog: ${ok.items.size} origin=${ok.origin} " +
                        "mode=${AppState.mode} site=$siteId active=${AppState.source.spider.name}",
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
        // 多站配置要到 homeContent 才锁定实际站点，标题得在这之后重算一次，
        // 否则一直显示「多站（16）」或者第一个（可能是挂掉的）站名。
        labelState = sourceLabel()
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

    private suspend fun loadReal(url: String): LoadOutcome = withContext(Dispatchers.IO) {
        try {
            AppState.loadRealSource(url, this@VodActivity)
            // 只有加载成功才记住地址。失败也落盘的话，下次启动会拿这个坏地址自动恢复，
            // 表现成「昨天还能看，今天重进掉回演示片单」，而且真凶藏在一行日志里。
            VodSourceStore.get(this@VodActivity).save(url)
            Log.i(TAG, "[CHECK] real source ready url=$url parsers=${AppState.source.dispatcher.resolverNames}")
            labelState = sourceLabel()
            // 状态行说配置源名，不说内部站点名：用户填的是「饭太硬」，
            // 告诉他「已加载：🌞光影┃不卡」只会让他怀疑是不是用错了配置。
            val name = AppState.sourceTitle.ifBlank { AppState.source.site?.name ?: "配置源" }
            val site = AppState.source.site?.name
            Log.i(TAG, "[CHECK] real source site locked=$site title=$name")
            LoadOutcome(
                ok = true,
                message = if (AppState.lastConfigFromCache) {
                    "已用离线缓存加载：$name（网络不可用，站点列表是上次保存的）"
                } else {
                    "配置源已加载：$name"
                },
            )
        } catch (e: Exception) {
            Log.e(TAG, "[CHECK] real source failed: ${e.message}")
            LoadOutcome(ok = false, message = "加载失败：${e.message}")
        }
    }

    /** 片单点条目：已知 Vod，直接进详情。 */
    private fun openDetail(vod: Vod) {
        lifecycleScope.launch { openDetailById(vod.id, vod.name) }
    }

    /**
     * 按 id 取详情并渲染。首页/搜索结果可能只带 id；详情一律重新问当前 spider，
     * 这样换源之后点旧条目不会拿上一站的详情串数据。
     */
    private suspend fun openDetailById(vodId: String, fallbackName: String = "") {
        val detail = withContext(Dispatchers.IO) {
            try {
                spider.detailContent(vodId)
            } catch (e: Exception) {
                Log.e(TAG, "[CHECK] vod detail failed id=$vodId: ${e.message}")
                null
            }
        }
        if (detail == null) {
            Log.e(TAG, "[CHECK] vod detail null for id=$vodId fallback=$fallbackName")
            return
        }
        Log.i(
            TAG,
            "[CHECK] vod detail=${detail.vod.name} lines=${detail.lines.size} " +
                "episodes=${detail.lines.sumOf { it.episodes.size }}",
        )
        setContent {
            MediaHubTheme {
                DetailScreen(
                    detail = detail,
                    isFavorite = favStore.isFavorite(AppState.siteKey(), detail.vod.id),
                    onToggleFavorite = { toggleFavorite(detail.vod) },
                ) { episodeIndex -> playEpisode(detail, episodeIndex) }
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
                // 剧集清单 + 当前集索引：播放器播完这一集后要自己解析并接下一集，
                // 那一刻详情页可能已经销毁，所以骨架必须跟着请求一起走。
                // 清单结构由 core 的 PlaylistBuilder 统一生成，首页补清单用的是同一份逻辑。
                putExtra("playlist", PlaylistCodec.encode(PlaylistBuilder.from(detail)))
                putExtra("episodeIndex", episodeIndex)
                // 站点 id 只用于观看记录：首页「继续观看」靠它回来重新拉详情补清单
                putExtra("vodId", detail.vod.id)
                // 海报随播放请求落盘：首页「继续观看」不用再靠剧名去片单里猜
                putExtra("pic", detail.vod.pic)
            })
        }
    }

    companion object {
        const val TAG = "MediaHub"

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
    /** 由 Activity 持有：冷启动时先注入上次快照，网络回来再替换。 */
    catalog: CatalogLoad?,
    onCatalogLoaded: (CatalogLoad) -> Unit,
    catalogLoader: suspend () -> CatalogLoad,
    onSearch: suspend (String) -> SearchOutcome,
    onCategoryPage: suspend (VodCategory, Int) -> VodPage,
    onOpen: (Vod) -> Unit,
    onToggleFavorite: (Vod) -> Boolean,
    onOpenFavorite: (Favorite) -> Unit,
    onResumeFavorite: (Favorite) -> Unit,
    onRemoveFavorite: (Favorite) -> Unit,
    /** 设置页换过配置源后自增：片单要按新源重拉。0 是首次进入。 */
    reloadToken: Int,
    /** 配置源只在设置页改；点播页这一行只是入口。 */
    onOpenSettings: () -> Unit,
    onOpenHome: () -> Unit = {},
    onOpenLive: () -> Unit = {},
) {
    var keyword by remember { mutableStateOf("") }
    var outcome by remember { mutableStateOf<SearchOutcome?>(null) }
    var status by remember { mutableStateOf("") }
    // 收藏视图。它和搜索、分类三者互斥：同一个列表位置只能有一个数据源，
    // 否则会出现「切到收藏了但下面的列表还是片单」这种串台。
    var showFavorites by remember { mutableStateOf(false) }
    // 地址只认用户存过的那一个，不再给构建期测试地址兜底：
    // 验证期那个 127.0.0.1 是本机 mock，留在默认地址里会让真机用户以为"线路是本地的"。
    // 没配地址就该是空的——点播页本身有内置演示片单，不靠一个死地址撑首屏。
    val context = androidx.compose.ui.platform.LocalContext.current
    val vodStore = remember { VodSourceStore.get(context) }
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
            // 用 known* 而不是原始字段：站点爱把 2147483647（Int.MAX_VALUE）当「未知」塞进来，
            // 原样显示就是「第 2/2147483647 页」，看着像站坏了。
            pageCount = result.knownPageCount
            pageTotal = result.knownTotal
            hasMore = result.hasMore
            pageError = ""
            status = buildString {
                append("分类「${cat.name}」第 ${result.page} 页：${result.items.size} 条")
                when {
                    pageCount > 0 && pageTotal > 0 -> append("（共 $pageCount 页 / $pageTotal 条）")
                    pageCount > 0 -> append("（共 $pageCount 页）")
                    pageTotal > 0 -> append("（共 $pageTotal 条）")
                }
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

    androidx.compose.runtime.LaunchedEffect(reloadToken) {
        // reloadToken 变化 = 设置页换过配置源，片单必须按新源重拉；
        // 首次进入（0）也走这里，不要另开一个 LaunchedEffect(Unit) 重复请求一次。
        onCatalogLoaded(catalogLoader())
    }

    // 三个视图共用同一个列表位置：搜索结果 > 分类分页 > 首页片单。
    // 只用一个 when 决定内容，就不会出现「切了分类但列表还是旧的」这种串台。
    val shown = when {
        outcome != null -> outcome!!.results
        category != null -> pageItems
        else -> catalog?.items.orEmpty()
    }
    // 每行 3 张：只在列表内容变化时重新分块，避免每次重组都切一份新的 List
    val posterRows = remember(shown) { shown.chunked(3) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            AppBottomBar(current = AppTab.VOD, onSelect = { tab ->
                when (tab) {
                    AppTab.VOD -> Unit
                    AppTab.HOME -> onOpenHome()
                    AppTab.LIVE -> onOpenLive()
                    AppTab.SETTINGS -> onOpenSettings()
                }
            })
        },
        topBar = {
            TopAppBar(
                // 单行 + 省略：源名长起来（配置里写了很长的名字、或回退到内部站点名）
                // 会把顶栏撑成两行，而顶栏每多一行，下面片单就少一行。
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .width(8.dp)
                                .height(8.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(MaterialTheme.colorScheme.primary),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "MediaHub",
                            maxLines = 1,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.width(8.dp))
                        // 源名单独成标签：之前拼在标题里，长源名会把「MediaHub」挤成省略号
                        Tag(sourceLabel, color = MaterialTheme.colorScheme.primary)
                    }
                },
                colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                    actionIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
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
        Column(Modifier.padding(padding).padding(horizontal = 16.dp).padding(top = 4.dp).fillMaxSize()) {
            // 配置源只展示、不在这里改：地址的统一入口是设置页。
            // 之前点播页也能展开编辑，同一份地址两处可改，用户会疑惑「到底哪个生效」——
            // 实际生效的永远只是最后一次点了「加载」的那份。
            // 做成整条可点的描边条：原来只是裸文字 + 一个「改」字，视觉上不像能点的地方。
            Row(
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.medium)
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .clickable { onOpenSettings() }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
            ) {
                Text(
                    "配置源",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    if (vodStore.url().isBlank()) {
                        "未设置（当前为内置演示片单）"
                    } else {
                        sourceLabel.ifBlank { vodStore.url() }
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                    color = if (vodStore.url().isBlank()) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.onSurface,
                )
                Text("改 ›", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.height(8.dp))
            Row(
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = {
                        // 片单标题和来源提示都在搜索框下方，手指不往上滑根本看不见。
                        // 所以刷新结果必须回写到可见的 status 行，否则用户点完只能感觉「没反应」。
                        status = "刷新片单..."
                        scope.launch {
                            val load = catalogLoader()
                            onCatalogLoaded(load)
                            outcome = null
                            status = when {
                                load.failed -> "片单拉取失败：${shortError(load.error)}"
                                load.fromCache -> "${load.error.orEmpty().ifBlank { "站点暂时没返回" }}，显示的是${load.ageLabel()}保存的列表（${load.items.size} 条）"
                                load.items.isEmpty() -> "这个站没有返回片单内容"
                                else -> "片单已更新：${load.items.size} 条"
                            }
                        }
                    },
                    shape = MaterialTheme.shapes.medium,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        horizontal = 16.dp,
                        vertical = 9.dp,
                    ),
                ) { Text("刷新片单", style = MaterialTheme.typography.labelLarge) }
                androidx.compose.material3.OutlinedButton(
                    onClick = onOpenSettings,
                    shape = MaterialTheme.shapes.medium,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        horizontal = 16.dp,
                        vertical = 9.dp,
                    ),
                ) { Text("设置", style = MaterialTheme.typography.labelLarge) }
            }
            if (status.isNotEmpty()) {
                // 错误信息可能很长（例如 jar 契约不匹配的完整说明），限高三行并省略，
                // 否则它会把下方的片单整个挤出屏幕，看起来像「加载失败后片单空了」
                StatusLine(
                    status,
                    // 失败必须标红：这行是用户唯一必然会看到的位置，全用同一个颜色的话
                    // 「片单拉取失败」和「片单已更新」看起来一模一样。
                    tone = if (status.contains("失败")) StatusTone.Error else StatusTone.Accent,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            Spacer(Modifier.height(6.dp))

            // 搜索框与两个按钮同一行：省下的一整行（约 48dp）直接给了下方列表
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                OutlinedTextField(
                    value = keyword,
                    onValueChange = { keyword = it },
                    label = { Text("搜索片名 / 分类") },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.padding(horizontal = 4.dp))
                Button(
                    onClick = {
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
                    },
                    shape = MaterialTheme.shapes.medium,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        horizontal = 18.dp,
                        vertical = 12.dp,
                    ),
                ) { Text("搜索", style = MaterialTheme.typography.labelLarge) }
                androidx.compose.material3.TextButton(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp),
                    onClick = {
                        keyword = ""
                        outcome = null
                    },
                ) { Text("清空", style = MaterialTheme.typography.labelMedium) }
            }
            if (searchHistory.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "历史：${searchHistory.joinToString(" / ")}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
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
                showFavorites -> "追剧收藏"
                searchOutcome != null -> "搜索「${searchOutcome.keyword}」"
                activeCategory != null -> buildString {
                    append("分类「${activeCategory.name}」")
                    if (pageNo > 0) {
                        append(" 第 $pageNo")
                        if (pageCount > 0) append("/$pageCount")
                        append(" 页")
                    }
                }
                else -> "片单"
            }
            SectionHeader(
                title = title,
                trailing = "${shown.size} 条",
                modifier = Modifier.padding(bottom = 4.dp),
            )

            // 片单来源 / 失败提示。只在浏览全部片单时出现 —— 搜索无结果由 outcome 自己解释，
            // 分类为空由页脚解释，都不该再叠一行把列表往下顶。
            // 硬约束：最多一行 bodySmall，否则多出来的行会把下方列表顶出屏幕。
            if (browsing) {
                catalog?.let { load ->
                    val hint = when {
                        load.failed -> "片单拉取失败：${shortError(load.error)}　点「刷新片单」重试"
                        load.fromCache -> "${load.error.orEmpty().ifBlank { "站点暂时没返回" }}，显示的是${load.ageLabel()}保存的列表"
                        load.items.isEmpty() -> "这个站没有返回片单内容，可点「刷新片单」重试"
                        else -> null
                    }
                    if (hint != null) {
                        StatusLine(
                            hint,
                            tone = if (load.failed) StatusTone.Error else StatusTone.Accent,
                            modifier = Modifier.padding(bottom = 4.dp),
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
                            EmptyState(
                                if (otherSiteFavorites > 0) {
                                    "这个源下没有收藏\n另有 $otherSiteFavorites 条属于其它源，切回对应源可见"
                                } else {
                                    "还没有收藏\n在片单里点条目右侧的 ☆，或在详情页点右上角「☆ 收藏」"
                                },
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
                            StatusLine(
                                "另有 $otherSiteFavorites 条收藏属于其它源（收藏按站点隔离，不同站的 id 会撞）",
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                } else {
                    // 影视仓式海报网格：一行 3 张竖版海报，点封面进详情。
                    // 用 chunked(3) + Row 而不是 LazyVerticalGrid：外层已经是 LazyColumn，
                    // 嵌套网格会有滚动冲突；分块后仍是同一个列表，分页/收藏视图共用一套状态。
                    items(posterRows, key = { row -> row.first().id }) { row ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                        ) {
                            row.forEach { vod ->
                                val starred = vod.id in favoriteIds
                                Box(Modifier.weight(1f)) {
                                    PosterCard(
                                        title = vod.name,
                                        pic = vod.pic,
                                        onClick = { onOpen(vod) },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    // 收藏星标浮在右上角：改成小按钮叠在海报上，
                                    // 不再占列表的一整列（原来星标按钮把片名挤成两行）
                                    androidx.compose.material3.TextButton(
                                        onClick = {
                                            val added = onToggleFavorite(vod)
                                            status = if (added) "已收藏「${vod.name}」" else "已取消收藏「${vod.name}」"
                                        },
                                        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .size(32.dp),
                                    ) {
                                        Text(
                                            if (starred) "★" else "☆",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = if (starred) MediaHubColors.Accent else Color.White,
                                        )
                                    }
                                }
                            }
                            // 最后一行不足 3 张时用空位补齐，否则 weight(1f) 会把剩下的海报撑满整行
                            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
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
                                    paging -> StatusLine("加载中…", tone = StatusTone.Accent)
                                    pageError.isNotEmpty() -> androidx.compose.material3.TextButton(
                                        onClick = { scope.launch { loadPage(activeCategory, pageNo + 1) } },
                                    ) { Text("第 ${pageNo + 1} 页失败，点此重试（$pageError）", style = MaterialTheme.typography.bodySmall) }
                                    hasMore -> androidx.compose.material3.OutlinedButton(
                                        onClick = { scope.launch { loadPage(activeCategory, pageNo + 1) } },
                                        shape = MaterialTheme.shapes.medium,
                                    ) {
                                        Text(
                                            if (pageCount > 0) "加载更多（第 ${pageNo + 1}/$pageCount 页）"
                                            else "加载更多（第 ${pageNo + 1} 页）",
                                            style = MaterialTheme.typography.labelLarge,
                                        )
                                    }
                                    pageItems.isEmpty() -> StatusLine("该分类暂无内容")
                                    else -> StatusLine(
                                        // 站点说过总数就用它；没说过（含 2147483647 这类哨兵值）
                                        // 只说「已加载多少条」—— 不假装知道这个分类一共多少
                                        if (pageTotal > 0) "已经到底了 · 共 $pageTotal 条"
                                        else "没有更多了 · 已加载 ${pageItems.size} 条",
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
    // 选中态用实心琥珀 + 深色字：之前靠 surfaceVariant 与 primary 的差别区分，
    // 深色底上两者亮度太接近，选中哪个基本看不出来。
    val background = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.surfaceContainer
    }
    val foreground = if (selected) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Box(
        Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(background)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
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
            .padding(vertical = 3.dp)
            .clickable(onClick = onOpen),
        shape = MaterialTheme.shapes.medium,
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
        elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        favorite.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                    val meta = listOf(favorite.category, favorite.year).filter { it.isNotBlank() }.joinToString(" · ")
                    if (meta.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            meta,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (canResume) {
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = onResume,
                        shape = MaterialTheme.shapes.medium,
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(
                            horizontal = 14.dp,
                            vertical = 7.dp,
                        ),
                    ) {
                        Text("续看", style = MaterialTheme.typography.labelMedium)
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
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        detail.vod.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                },
                colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                ),
                actions = {
                    androidx.compose.material3.TextButton(onClick = { starred = onToggleFavorite() }) {
                        Text(
                            if (starred) "★ 已收藏" else "☆ 收藏",
                            style = MaterialTheme.typography.labelLarge,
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
        Column(Modifier.padding(padding).padding(horizontal = 16.dp).padding(top = 4.dp).fillMaxSize().verticalScroll(androidx.compose.foundation.rememberScrollState())) {
            // 影视仓式详情头图：海报 + 片名 + 视频/讨论/弹幕 Tab。
            // 讨论与弹幕位保留但明确标注「暂未开放」——你这个 App 没有社区能力，
            // 摆一个能点的空壳比不放更糟，所以直接灰掉并标注。
            Row(
                Modifier.fillMaxWidth().padding(bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .width(72.dp)
                        .height(104.dp)
                        .clip(MaterialTheme.shapes.small)
                        .background(MediaHubColors.SurfaceMuted),
                ) {
                    if (detail.vod.pic.isNotBlank()) {
                        com.example.mediahub.ui.theme.PosterImage(
                            url = detail.vod.pic,
                            contentDescription = detail.vod.name,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Text(detail.vod.name.take(1), style = MaterialTheme.typography.headlineMedium, color = MediaHubColors.TextTertiary)
                        }
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(detail.vod.name, style = MaterialTheme.typography.titleLarge, color = MediaHubColors.TextPrimary, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        listOf(detail.vod.year, detail.vod.category).filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MediaHubColors.TextSecondary,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)) {
                        Text("视频", style = MaterialTheme.typography.labelMedium, color = MediaHubColors.Accent, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                        Text("讨论", style = MaterialTheme.typography.labelMedium, color = MediaHubColors.TextTertiary)
                        Text("弹幕", style = MaterialTheme.typography.labelMedium, color = MediaHubColors.TextTertiary)
                    }
                    Spacer(Modifier.height(2.dp))
                    Text("讨论 / 弹幕暂未开放", style = MaterialTheme.typography.labelSmall, color = MediaHubColors.TextTertiary)
                }
            }
            // 简介做成一张卡：原来三行裸文字铺在页面上，和下面的选集列表混成一片
            MediaCard {
                if (detail.vod.desc.isNotBlank()) {
                    Text(
                        detail.vod.desc,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (detail.vod.category.isNotBlank()) {
                        Tag(detail.vod.category)
                        Spacer(Modifier.width(6.dp))
                    }
                    if (detail.vod.year.isNotBlank()) {
                        Tag(detail.vod.year, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.height(8.dp))
                StatusLine(
                    "共 ${detail.lines.size} 条线路，点任意一集开始播放（会自动汇总同集的其他线路做备用）",
                    tone = StatusTone.Accent,
                )
            }
            Spacer(Modifier.height(14.dp))

            detail.lines.forEach { line ->
                val isVip = "VIP" in line.flag
                SectionHeader(
                    title = line.flag,
                    trailing = if (isVip) "需解析" else "直链",
                    modifier = Modifier.padding(bottom = 6.dp),
                )
                line.episodes.forEachIndexed { index, episode ->
                    Card(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp)
                            .clickable { onPlay(index) },
                        shape = MaterialTheme.shapes.medium,
                        colors = androidx.compose.material3.CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        ),
                        elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 0.dp),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "▶",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                episode.name,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}
