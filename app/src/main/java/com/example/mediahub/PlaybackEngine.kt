package com.example.mediahub

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.example.mediahub.core.history.WatchKind
import com.example.mediahub.core.parse.ParseMode
import com.example.mediahub.core.player.CandidateCodec
import com.example.mediahub.core.player.DecodeMode
import com.example.mediahub.core.player.EpisodeRef
import com.example.mediahub.core.player.FailureKind
import com.example.mediahub.core.player.FailoverPlanner
import com.example.mediahub.core.player.PlayCandidate
import com.example.mediahub.core.player.PlaybackProgress
import com.example.mediahub.core.player.PlaybackRouter
import com.example.mediahub.core.player.PlaylistCache
import com.example.mediahub.core.player.PlaylistCodec
import com.example.mediahub.core.player.PlaylistMatcher
import com.example.mediahub.core.player.Quality
import com.example.mediahub.core.player.QualityFilter
import com.example.mediahub.core.player.SourceType
import com.example.mediahub.core.player.VodPlaylist
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 一次播放请求。等价于原来 [PlayerActivity] 从 Intent 里读的那一堆 extra。
 *
 * 抽出来是为了让「谁起的播放」与「播放器在哪个组件里」解耦：
 * 现在播放器归前台服务（[PlaybackService]）所有，播放页只负责把请求转交出去再画 UI。
 */
data class PlaybackRequest(
    val title: String,
    val candidates: List<PlayCandidate>,
    val kind: WatchKind,
    /** 用户点频道那一刻的 `elapsedRealtime`，0 表示不是换台语义。 */
    val switchAt: Long,
    val parseMode: String,
    val parseVia: String,
    val isCatchup: Boolean,
    val isProxyDrill: Boolean,
    /** 整部剧的剧集清单：有它才能在播完后自动接下一集。直播/单片为 null。 */
    val playlist: VodPlaylist? = null,
    /** 当前播的是清单里第几集，-1 表示没有清单或不适用。 */
    val episodeIndex: Int = -1,
    /** 点播条目的站点 id：只用于写进观看记录，让「继续观看」能回来补清单。 */
    val vodId: String = "",
    /** 海报 URL：只用于写进观看记录，让首页「继续观看」有图可显示。 */
    val pic: String = "",
    /**
     * 是否按上次进度续播。
     *
     * 用户主动点开 = 续播；自动接下一集 = 从头播 —— 刚看完第 1 集的人不该被送回
     * 第 2 集上次的断点（那可能是几天前留下的）。
     */
    val resumeFromSaved: Boolean = true,
) {
    /** 判定「是不是同一个播放请求」用：同一内容的首选地址相同即视为同一次。 */
    val key: String get() = candidates.firstOrNull()?.url.orEmpty()

    companion object {
        /**
         * 解析调用方 Intent。地址缺省与候选缺省的处理与原播放页保持一致：
         * 没有 `candidates` 时用单条 `url` 造一个候选，这样直播/回看/HLS 都能走同一条路径。
         */
        fun fromIntent(intent: Intent): PlaybackRequest? {
            val name = intent.getStringExtra("name") ?: "未知频道"
            val candidatesJson = intent.getStringExtra("candidates").orEmpty()
            val rawUrl = intent.getStringExtra("url").orEmpty()
            val legacyHeaders = CandidateCodec.decodeHeaders(intent.getStringExtra("headers").orEmpty())
            val parseMode = intent.getStringExtra("parseMode").orEmpty()
            val parseVia = intent.getStringExtra("parseVia").orEmpty()
            val isCatchup = intent.getBooleanExtra("isCatchup", false)

            val candidates = CandidateCodec.decode(candidatesJson).ifEmpty {
                if (rawUrl.isEmpty()) {
                    emptyList()
                } else {
                    listOf(
                        PlayCandidate(
                            title = name,
                            url = rawUrl,
                            lineFlag = if (isCatchup) "回看" else "默认",
                            headers = legacyHeaders,
                            parseMode = ParseMode.fromTvbox(0),
                            via = parseVia,
                            quality = Quality.detect(name),
                        )
                    )
                }
            }
            if (candidates.isEmpty()) return null

            val kind = when (intent.getStringExtra("kind").orEmpty().uppercase()) {
                "VOD" -> WatchKind.VOD
                "CATCHUP" -> WatchKind.CATCHUP
                else -> WatchKind.LIVE
            }
            return PlaybackRequest(
                title = name,
                candidates = candidates,
                kind = kind,
                switchAt = intent.getLongExtra("switchAt", 0L),
                parseMode = parseMode,
                parseVia = parseVia,
                isCatchup = isCatchup,
                isProxyDrill = intent.getBooleanExtra("proxyDrill", false),
                playlist = PlaylistCodec.decode(intent.getStringExtra("playlist").orEmpty()),
                episodeIndex = intent.getIntExtra("episodeIndex", -1),
                vodId = intent.getStringExtra("vodId").orEmpty(),
                pic = intent.getStringExtra("pic").orEmpty(),
            )
        }
    }
}

/**
 * 播放页要显示的引擎状态。
 *
 * 播放器搬进服务后，UI 不能再直接读 `ExoPlayer` 的字段来决定展示（换线、清晰度、解码模式
 * 都是引擎内部状态），所以这些信息统一从这里下发，播放页只做渲染。
 */
data class EngineState(
    val title: String = "",
    val index: Int = 0,
    val lineLabel: String = "",
    val quality: String = "",
    val qualityFilter: String = "全部",
    val decodeMode: String = DecodeMode.AUTO.label,
    val sourceType: String = "",
    val status: String = "",
    val notice: String = "",
    val failedFlags: List<String> = emptyList(),
    val candidates: List<PlayCandidate> = emptyList(),
    val qualities: List<Quality> = emptyList(),
    val activeQuality: Quality? = null,
    val speed: Float = 1f,
    val requested: Boolean = false,
)

/**
 * 播放引擎：候选线路、失败换线、清晰度筛选、解码模式、进度与观看记录，全在这里。
 *
 * 为什么不在 Activity 里了：手机端用户切走是常态，播放器必须活在 Activity 之外。
 * 现在由 [PlaybackService]（前台服务 + MediaSession）持有，Activity 只是它的一个遥控器。
 *
 * 线程模型：所有方法都要求在主线程调用（ExoPlayer 的约束），服务与 Activity 同进程同主线程，
 * 因此不需要额外的串行化。
 */
class PlaybackEngine(
    private val context: Context,
    /**
     * 解析某一集的候选地址。由服务注入 spider + 解析器实现，
     * 引擎本身不认识任何站点，只负责「播完了要下一集」这件事。
     * 为 null 时（如直播）不启用自动连播。
     */
    private val episodeResolver: (suspend (EpisodeRef) -> List<PlayCandidate>)? = null,
    /**
     * 「没有清单时，把剧集清单找回来」。参数是当前播放标题（`剧名 · 第N集`）。
     *
     * 这是最后一道保险：首页补清单失败、或从别的入口起播没带清单时，
     * 播完最后一帧还能现场恢复一次，而不是让用户盯着「播放结束」发愣。
     */
    private val playlistResolver: (suspend (String) -> VodPlaylist?)? = null,
) {

    private val _state = MutableStateFlow(EngineState())
    val state: StateFlow<EngineState> = _state.asStateFlow()

    /** 自动连播的解析任务跑在这里；release 时取消，避免服务销毁后还有回调写状态。 */
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** 当前剧集清单与位置，进播放请求时带进来。 */
    private var playlist: VodPlaylist? = null
    private var episodeIndex = -1

    /** 防止 STATE_ENDED 重复回调把下一集连播两次。 */
    private var nextLoading = false

    /** 当前播放器。解码模式切换会整体重建，所以外部不要长期缓存这个引用。 */
    var player: ExoPlayer? = null
        private set

    /** 播放器被重建（解码模式切换）时通知服务把 MediaSession 换绑到新实例。 */
    var onPlayerReplaced: ((ExoPlayer) -> Unit)? = null

    private var planner = FailoverPlanner(emptyList<PlayCandidate>())
    private var allCandidates: List<PlayCandidate> = emptyList()
    private var activeQuality: Quality? = null
    private var decodeMode: DecodeMode = DecodeMode.AUTO
    private val decoderSelector = DecoderSelector { decodeMode }

    /** 换线过程中屏蔽重复错误回调，避免一次故障触发多次重建。 */
    private var switching = false

    /** 换线后要恢复到的位置（毫秒）。 */
    private var pendingPosition = 0L

    private var request: PlaybackRequest? = null
    private var tapAt = 0L
    private var startAt = 0L
    private var switchTimingDone = false

    /** 本次起播是否已经落过一次观看记录（直播在 READY 时就记，见 onPlaybackStateChanged）。 */
    private var startRecorded = false

    private val prefs by lazy { context.getSharedPreferences(PlayerActivity.PREFS, Context.MODE_PRIVATE) }

    /** 服务一创建就把播放器建好：MediaSession 需要一个非空的 Player 才能构造。 */
    fun prepare() {
        if (player == null) {
            // 解码统一交给系统默认：ExoPlayer 的 MediaCodec 选择器会优先用硬解，
            // 该解码器不支持时按 enableDecoderFallback 自动回落到其它实现，用户无需干预。
            //
            // 曾经在播放页暴露过「硬解 / 软解」开关，但切换必须重建播放器；重建后
            // PlayerView 的 surface 不会自动挂到新实例上，实测会变成「只有声音没有画面」。
            // 既然自动模式已经覆盖了软解的兜底场景，这里固定 AUTO，并清掉老版本存下的选择，
            // 避免设备上残留的「软解」让播放一进去就黑屏。
            decodeMode = DecodeMode.AUTO
            if (prefs.contains(PlayerActivity.KEY_DECODE_MODE)) {
                prefs.edit().remove(PlayerActivity.KEY_DECODE_MODE).apply()
                Log.i(PlayerActivity.TAG, "[CHECK] stale decode mode cleared, force AUTO")
            }
            player = buildPlayer()
            Log.i(PlayerActivity.TAG, "[CHECK] engine ready decodeMode=${decodeMode.label}")
        }
    }

    /** 当前内容的首选地址，供调用方判断「是不是同一个请求」。 */
    fun currentKey(): String = request?.key.orEmpty()

    fun currentTitle(): String = request?.title.orEmpty()

    /** 手里有没有剧集清单：首页续播据此决定要不要再拉一次详情。 */
    fun hasPlaylist(): Boolean = playlist != null

    /**
     * 载入一次播放请求。
     *
     * @return false 表示没有可播地址，调用方应提示用户而不是留个黑屏。
     */
    fun load(req: PlaybackRequest): Boolean {
        prepare()
        request = req
        tapAt = req.switchAt
        startAt = SystemClock.elapsedRealtime()
        switchTimingDone = false
        startRecorded = false
        pendingPosition = 0L
        switching = false
        nextLoading = false
        // 首页「继续观看」只带单个地址，没有剧集清单。这里用缓存下来的清单
        // 按下标补齐（靠「第N集」在标题里的匹配），让续播播完也能自动接下一集。
        val cached = if (req.playlist == null && req.kind == WatchKind.VOD) cachedPlaylist(req.title) else null
        playlist = req.playlist ?: cached?.first
        episodeIndex = if (req.playlist != null) req.episodeIndex else (cached?.second ?: -1)
        if (req.playlist != null) savePlaylistCache(req.playlist)
        Log.i(
            PlayerActivity.TAG,
            "[CHECK] playlist=" + (
                playlist?.let { "${it.title} ep=${episodeIndex + 1}/${it.episodes.size} fromCache=${req.playlist == null}" }
                    ?: "none（播完不会自动接下一集）"
                ),
        )
        allCandidates = req.candidates
        activeQuality = null
        planner = FailoverPlanner(req.candidates)

        Log.i(PlayerActivity.TAG, "[CHECK] player candidates=${req.candidates.size} ordered=${planner.ordered.map { "${it.lineFlag}/${it.quality.label}" }}")
        Log.i(PlayerActivity.TAG, "[CHECK] available qualities=${QualityFilter.availableQualities(req.candidates).map { it.label }}")
        if (req.parseMode.isNotEmpty()) Log.i(PlayerActivity.TAG, "[CHECK] player parseMode=${req.parseMode} via=${req.parseVia}")
        if (req.isCatchup) Log.i(PlayerActivity.TAG, "[CHECK] catchup playback mode")
        if (req.isProxyDrill) Log.i(PlayerActivity.TAG, "[CHECK] proxyLocal drill playback (headers 在 query 里由反代透传)")

        val first = planner.current()
        if (first == null) {
            Log.e(PlayerActivity.TAG, "[CHECK] no playable candidate")
            _state.update {
                it.copy(requested = true, title = req.title, status = "没有可播放的地址", candidates = emptyList())
            }
            return false
        }

        // 续播：按首选线路 URL 取上次进度（自动连播时跳过，见 resumeFromSaved）
        val saved = if (req.resumeFromSaved) prefs.getLong(PlaybackRouter.progressKey(first.url) + "_pos", 0L) else 0L
        val savedDur = if (req.resumeFromSaved) prefs.getLong(PlaybackRouter.progressKey(first.url) + "_dur", 0L) else 0L
        val progress = PlaybackProgress(saved, savedDur)
        val resumeAt = if (progress.resumable()) progress.positionMs else 0L
        if (resumeAt > 0) {
            Log.i(PlayerActivity.TAG, "[CHECK] resume from ${resumeAt}ms of ${progress.durationMs}ms")
        }
        pendingPosition = resumeAt

        _state.update {
            it.copy(
                title = req.title,
                requested = true,
                candidates = planner.ordered,
                qualities = QualityFilter.availableQualities(allCandidates),
                qualityFilter = "全部",
                decodeMode = decodeMode.label,
                speed = 1f,
            )
        }
        startPlayback(first)
        return true
    }

    /** 按候选构建数据源并播放。只换源、不重建播放器（解码模式切换才重建）。 */
    private fun startPlayback(candidate: PlayCandidate) {
        val exo = player ?: buildPlayer().also { player = it }
        switching = false

        val sourceType = PlaybackRouter.detect(candidate.url)
        val ua = candidate.headers.entries
            .firstOrNull { it.key.equals("User-Agent", true) }?.value
            ?: DEFAULT_UA
        val otherHeaders = candidate.headers.filterKeys { !it.equals("User-Agent", true) }

        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(ua)
            .setDefaultRequestProperties(otherHeaders)
            .setConnectTimeoutMs(TIMEOUT_MS)
            .setReadTimeoutMs(TIMEOUT_MS)
            .setAllowCrossProtocolRedirects(true)
        val dataSourceFactory = DefaultDataSource.Factory(context, httpFactory)

        // 标题/副标题挂在 MediaItem 上：通知栏与锁屏读的就是这份元数据
        val mediaItem = MediaItem.Builder()
            .setUri(candidate.url)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(request?.title ?: candidate.title)
                    .setArtist(candidate.lineFlag.ifEmpty { "默认" })
                    .build()
            )
            .build()
        val mediaSource = when (sourceType) {
            SourceType.HLS -> HlsMediaSource.Factory(dataSourceFactory).createMediaSource(mediaItem)
            else -> ProgressiveMediaSource.Factory(dataSourceFactory).createMediaSource(mediaItem)
        }

        Log.i(PlayerActivity.TAG, "[CHECK] player uri: ${candidate.url}")
        Log.i(PlayerActivity.TAG, "[CHECK] source type: $sourceType line=${candidate.lineFlag} quality=${candidate.quality.label}")
        Log.i(PlayerActivity.TAG, "[CHECK] request headers applied: ua=${ua.take(24)} keys=${otherHeaders.keys}")

        exo.stop()
        exo.setMediaSource(mediaSource)
        // 内置测试片段只有几秒，循环播放才能看清画面与进度条变化
        exo.repeatMode = if (candidate.url.startsWith("android.resource")) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        // 倍速跟随用户选择，而不是播放器默认值：解码模式切换会整体重建播放器，
        // 新实例默认 1x；换线与切清晰度虽然复用同一个实例，这里统一写一次也不会有副作用。
        // 注意要用 Media3 的 PlaybackParameters（继承 Player.PlaybackParameters），避免与项目里的 okhttp3 垫片混淆。
        val keepSpeed = _state.value.speed
        exo.playbackParameters = PlaybackParameters(keepSpeed)
        exo.prepare()
        exo.playWhenReady = true

        _state.update {
            it.copy(
                index = planner.index,
                lineLabel = candidate.lineFlag.ifEmpty { "默认" },
                quality = candidate.quality.label,
                sourceType = sourceType.name,
                status = "缓冲中",
                failedFlags = planner.failedFlags(),
            )
        }
    }

    /**
     * 建立播放器。音视频属性里同时挂上音频焦点与「耳机拔出即暂停」，
     * 这两件事决定了切后台、来电、拔耳机时会不会自顾自地放下去。
     */
    private fun buildPlayer(): ExoPlayer {
        val renderersFactory = DefaultRenderersFactory(context)
            .setMediaCodecSelector(decoderSelector)
            .setEnableDecoderFallback(true)
        val exo = ExoPlayer.Builder(context, renderersFactory).build().apply {
            // handleAudioFocus = true：来电/别的 App 抢焦点时 Media3 会自动压低或暂停
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            // 拔耳机/断蓝牙：不暂停就等于在公共场合外放
            setHandleAudioBecomingNoisy(true)
            // 息屏继续播：不持唤醒锁的话，屏幕一灭 CPU 就睡，网络流会在几秒内断供
            setWakeMode(C.WAKE_MODE_NETWORK)
            addListener(playerListener)
        }
        Log.i(PlayerActivity.TAG, "[CHECK] player built (audioFocus=true, becomingNoisy=true)")
        return exo
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            Log.i(PlayerActivity.TAG, "[CHECK] playback state: ${if (isPlaying) "PLAYING" else "NOT_PLAYING"}")
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            // 记录真实画面比例：画面被裁与否取决于它和屏幕比例的关系，
            // 没有这行日志就只能靠肉眼猜，排查「两边被裁掉」时无从下手。
            val par = videoSize.pixelWidthHeightRatio
            val dar = if (videoSize.height > 0) videoSize.width * par / videoSize.height else 0f
            Log.i(
                PlayerActivity.TAG,
                "[CHECK] video size ${videoSize.width}x${videoSize.height} par=$par dar=${"%.4f".format(dar)}",
            )
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // 焦点丢失/耳机拔出会让 playWhenReady 变 false，reason 是唯一能区分「用户暂停」与「系统打断」的地方
            val label = when (reason) {
                Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST -> return
                Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS -> "AUDIO_FOCUS_LOSS"
                Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> "AUDIO_BECOMING_NOISY"
                Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM -> "END_OF_MEDIA_ITEM"
                Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE -> "REMOTE"
                else -> "reason=$reason"
            }
            Log.i(PlayerActivity.TAG, "[CHECK] playWhenReady=$playWhenReady by $label")
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) {
                _state.update { it.copy(status = "被其他应用/来电打断") }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            handlePlaybackError(error)
        }

        override fun onPlaybackStateChanged(state: Int) {
            val label = when (state) {
                Player.STATE_IDLE -> "IDLE"
                Player.STATE_BUFFERING -> "BUFFERING"
                Player.STATE_READY -> "READY"
                Player.STATE_ENDED -> "ENDED"
                else -> "UNKNOWN"
            }
            Log.i(PlayerActivity.TAG, "[CHECK] playback state: $label")
            if (state == Player.STATE_READY) {
                switching = false
                recordSwitchTiming()
                val target = pendingPosition
                if (target > 0 && (player?.currentPosition ?: 0L) < target) {
                    player?.seekTo(target)
                    Log.i(PlayerActivity.TAG, "[CHECK] seeked to position: ${target}ms")
                }
                pendingPosition = 0L
                _state.update { it.copy(status = "播放中") }
                // 直播没有进度可续，能播就说明「这个台看上了」，先把记录落下：
                // 只靠退出播放页时那次落盘，回电视页的 onResume 会比它早几十毫秒，
                // 「上次观看」就永远慢一拍，显示的是再上一条。
                if (!startRecorded) {
                    startRecorded = true
                    if (watchKind == WatchKind.LIVE) saveProgressAndRecord()
                }
            }
            if (state == Player.STATE_ENDED) {
                _state.update { it.copy(status = "播放结束") }
                // 剧集播完自动接下一集；电影/单片没有清单，这里直接返回。
                playNextEpisode()
            }
        }
    }

    /**
     * 换台耗时打点：首次 READY 时结算一次。
     *
     * 口径说明：有 `switchAt` 时算「点频道 → 可播」，否则算「引擎启动 → 可播」。
     * 播放器搬进服务后，Activity 创建耗时不再计入 —— 这个成本原来混在里面，
     * 现在单独看服务侧，反而更接近「解码 + 首片」的真实耗时。
     */
    private fun recordSwitchTiming() {
        if (switchTimingDone) return
        switchTimingDone = true
        val now = SystemClock.elapsedRealtime()
        val engineCost = now - startAt
        val total = if (tapAt > 0) now - tapAt else engineCost
        val from = if (tapAt > 0) "tap" else "engine"
        Log.i(PlayerActivity.TAG, "[CHECK] switch timing: $from→ready=${total}ms engine→ready=${engineCost}ms")
        SwitchStats.record(total)
    }

    /**
     * 从「最近看过的若干部」缓存里找出与 [title] 对应的剧集位置。
     *
     * 顺序：先按剧名槽位取（多部，最近优先），再退回旧版本的单槽键 ——
     * 升级后第一次续播还能命中上次看的那部，不至于白丢一次连播能力。
     * 任何一步对不上都当作没有清单，绝不让播放因此失败。
     */
    private fun cachedPlaylist(title: String): Pair<VodPlaylist, Int>? {
        if (title.isEmpty()) return null
        val titles = readCachedTitles()
        val hit = PlaylistCache.pickTitle(titles, title)
        val list = (
            if (hit != null) PlaylistCodec.decode(prefs.getString(cacheKey(hit), "").orEmpty())
            else PlaylistCodec.decode(prefs.getString(KEY_CACHED_PLAYLIST, "").orEmpty())
                ?.takeIf { title.contains(it.title) }
            ) ?: return null
        val index = PlaylistMatcher.indexOf(list, title)
        if (index < 0) return null
        Log.i(
            PlayerActivity.TAG,
            "[CHECK] auto next cache hit: ${list.title} ep=${index + 1}/${list.episodes.size} slot=${hit ?: "legacy"}",
        )
        return list to index
    }

    /**
     * 起播后补清单：首页「继续观看」拿不到详情页的剧集结构，只能起播后再拉一次详情。
     *
     * 只在「当前还没有清单」时接受注入，避免覆盖详情页带进来的准确清单；
     * 如果补上时这一集已经播完（极短的片子），立刻接下一集而不是让用户盯着黑屏。
     */
    fun attachPlaylist(list: VodPlaylist, index: Int) {
        if (playlist != null) {
            Log.i(PlayerActivity.TAG, "[CHECK] attach playlist ignored: already have ${playlist?.title}")
            return
        }
        if (list.episodes.isEmpty() || index < 0 || index >= list.episodes.size) {
            Log.w(PlayerActivity.TAG, "[CHECK] attach playlist rejected: index=$index size=${list.episodes.size}")
            return
        }
        playlist = list
        episodeIndex = index
        savePlaylistCache(list)
        Log.i(
            PlayerActivity.TAG,
            "[CHECK] attach playlist: ${list.title} ep=${index + 1}/${list.episodes.size}",
        )
        if (player?.playbackState == Player.STATE_ENDED) {
            Log.i(PlayerActivity.TAG, "[CHECK] attach playlist after ended, play next now")
            _state.update { it.copy(status = "播放结束", notice = "") }
            playNextEpisode()
        }
    }

    /**
     * 起播后补线路：首页「继续观看」只带一条地址，详情拉回来后把同集其它线路并进来。
     *
     * 按 URL 去重：当前在播的地址已经占了一个候选，不能再以另一条线路名重复加入，
     * 否则「线路1 / 线路2」会是同一个地址。合并只更新列表与失败换线顺序，
     * 不重启播放器、不打断当前播放。返回实际新增条数。
     */
    fun mergeCandidates(extra: List<PlayCandidate>): Int {
        val knownUrls = allCandidates.map { it.url }.toSet()
        val unique = extra.filter { it.url.isNotEmpty() && it.url !in knownUrls }
        val added = planner.merge(unique)
        if (added == 0) return 0
        allCandidates = allCandidates + unique
        _state.update {
            it.copy(
                candidates = planner.ordered,
                qualities = QualityFilter.availableQualities(allCandidates),
                failedFlags = planner.failedFlags(),
            )
        }
        Log.i(
            PlayerActivity.TAG,
            "[CHECK] candidates merged: +$added total=${planner.ordered.size} " +
                "ordered=${planner.ordered.map { "${it.lineFlag}/${it.quality.label}" }}",
        )
        return added
    }

    /** 缓存槽的键：剧名 hash 足够，槽位只在本机用，不需要可读性。 */
    private fun cacheKey(title: String): String = KEY_CACHED_PLAYLIST_PREFIX + Integer.toHexString(title.hashCode())

    /**
     * 落盘清单：按剧名分槽保留最近 [PlaylistCache.DEFAULT_SLOTS] 部，
     * 被挤出槽位的旧清单顺手删掉，避免 prefs 无限长大。
     */
    private fun savePlaylistCache(list: VodPlaylist) {
        if (list.title.isEmpty() || list.episodes.isEmpty()) return
        val previous = readCachedTitles()
        val next = PlaylistCache.touch(previous, list.title)
        val editor = prefs.edit()
        for (dropped in previous.filter { it !in next }) {
            editor.remove(cacheKey(dropped))
        }
        // 剧名按行分隔而不是拼 JSON：剧名里不会有换行，省掉一层转义，读坏也只是少一个槽位
        editor.putString(KEY_CACHED_PLAYLIST_TITLES, next.joinToString("\n"))
        editor.putString(cacheKey(list.title), PlaylistCodec.encode(list))
        editor.apply()
        Log.i(PlayerActivity.TAG, "[CHECK] playlist cached: ${list.title} slots=${next.size}/${PlaylistCache.DEFAULT_SLOTS}")
    }

    private fun readCachedTitles(): List<String> =
        prefs.getString(KEY_CACHED_PLAYLIST_TITLES, "").orEmpty()
            .split('\n')
            .filter { it.isNotBlank() }

    /**
     * 播完一集自动接下一集。
     *
     * 只对「带剧集清单的点播」生效：清单在进播放页时随请求带进来，
     * 播放器播完最后一帧时详情页可能已经不在了，所以解析下一集只能在这里做。
     *
     * 下一集的候选要现解析（playerContent + 解析分发），所以放协程里跑；
     * 解析期间先把状态改成「正在加载第 x 集」，避免用户看到画面停在黑屏上不动。
     */
    private fun playNextEpisode() {
        val list = playlist
        if (list == null) {
            recoverPlaylistThenNext()
            return
        }
        val resolver = episodeResolver
        if (resolver == null) {
            Log.i(PlayerActivity.TAG, "[CHECK] auto next skipped: 引擎没有注入解析器")
            return
        }
        if (nextLoading) {
            Log.i(PlayerActivity.TAG, "[CHECK] auto next skipped: 上一集的下一集还在解析中")
            return
        }
        if (episodeIndex < 0) {
            Log.i(PlayerActivity.TAG, "[CHECK] auto next skipped: no episode index")
            return
        }
        val next = episodeIndex + 1
        if (next >= list.episodes.size) {
            Log.i(PlayerActivity.TAG, "[CHECK] auto next finished: ${episodeIndex + 1}/${list.episodes.size}")
            if (list.episodes.size <= 1) {
                _state.update { it.copy(notice = "这部剧只有一集") }
            } else {
                _state.update { it.copy(notice = "已经是最后一集") }
            }
            return
        }

        val episode = list.episodes[next]
        nextLoading = true
        _state.update { it.copy(status = "正在加载${episode.name}", notice = "") }
        Log.i(
            PlayerActivity.TAG,
            "[CHECK] auto next: ${episodeIndex + 1} -> ${next + 1}/${list.episodes.size} name=${episode.name} lines=${episode.lines.size}",
        )
        scope.launch {
            val candidates = runCatching { resolver(episode) }
                .onFailure { Log.e(PlayerActivity.TAG, "[CHECK] auto next resolve failed: ${it.message}") }
                .getOrNull()
                .orEmpty()
            nextLoading = false
            if (candidates.isEmpty()) {
                Log.e(PlayerActivity.TAG, "[CHECK] auto next no candidate for ${episode.name}")
                _state.update {
                    it.copy(status = "播放结束", notice = "${episode.name} 没有可播放地址，未能自动播放")
                }
                return@launch
            }
            episodeIndex = next
            load(
                PlaybackRequest(
                    title = "${list.title} · ${episode.name}",
                    candidates = candidates,
                    kind = watchKind,
                    switchAt = 0L,
                    parseMode = candidates.first().parseMode.name,
                    parseVia = candidates.first().via,
                    isCatchup = false,
                    isProxyDrill = false,
                    playlist = list,
                    episodeIndex = next,
                    vodId = request?.vodId.orEmpty(),
                    pic = request?.pic.orEmpty(),
                    // 自动接下一集从头播：不该把用户送回这一集几天前的断点
                    resumeFromSaved = false,
                )
            )
        }
    }

    /**
     * 播完了但手里没有清单：现场恢复一次再接着播。
     *
     * 什么时候会走到这里：从首页「继续观看」起播（只有一条地址）、补清单那一步
     * 因为网络/换源失败、或者别的入口压根没带清单。没有这条兜底，
     * 用户看到的就是「进度条走到头 + 播放结束」—— 正是最初报的那个现象。
     */
    private fun recoverPlaylistThenNext() {
        val recover = playlistResolver
        val title = request?.title.orEmpty()
        if (watchKind != WatchKind.VOD) {
            Log.i(PlayerActivity.TAG, "[CHECK] auto next skipped: 非点播内容 kind=$watchKind")
            return
        }
        if (recover == null || title.isEmpty()) {
            Log.i(PlayerActivity.TAG, "[CHECK] auto next skipped: 没有剧集清单也没有恢复入口")
            _state.update { it.copy(notice = "没有剧集清单，无法自动播放下一集") }
            return
        }
        if (nextLoading) return
        nextLoading = true
        _state.update { it.copy(status = "播放结束", notice = "正在查找下一集…") }
        Log.i(PlayerActivity.TAG, "[CHECK] auto next recover: title=$title")
        scope.launch {
            val recovered = runCatching { recover(title) }
                .onFailure { Log.e(PlayerActivity.TAG, "[CHECK] auto next recover failed: ${it.message}") }
                .getOrNull()
            nextLoading = false
            val index = recovered?.let { PlaylistMatcher.indexOf(it, title) } ?: -1
            if (recovered == null || index < 0) {
                Log.e(PlayerActivity.TAG, "[CHECK] auto next recover miss: title=$title")
                _state.update { it.copy(notice = "没找到这部剧的剧集清单，无法自动播放下一集") }
                return@launch
            }
            playlist = recovered
            episodeIndex = index
            savePlaylistCache(recovered)
            Log.i(
                PlayerActivity.TAG,
                "[CHECK] auto next recovered: ${recovered.title} ep=${index + 1}/${recovered.episodes.size}",
            )
            playNextEpisode()
        }
    }

    /**
     * 播放失败：记录失败原因 → 交给 planner 决策是否换线。
     * 换线保留当前播放位置，避免用户从第 30 分钟被打回片头。
     */
    private fun handlePlaybackError(error: PlaybackException) {
        if (switching) return
        switching = true
        val current = planner.current()
        // 只取 error.message 会得到泛化的 "Source error"，真实原因在 errorCodeName / cause 里。
        val detail = listOfNotNull(error.errorCodeName, error.cause?.message, error.message).joinToString(" ")
        val kind = FailureKind.classify(detail)
        val keepPosition = player?.currentPosition ?: 0L
        Log.e(
            PlayerActivity.TAG,
            "[CHECK] playback error: code=${error.errorCodeName} msg=${error.message} " +
                "cause=${error.cause?.message} kind=${kind.label} at=${keepPosition}ms",
        )
        Log.e(PlayerActivity.TAG, "[CHECK] failover inspect line=${current?.lineFlag} attempts=${planner.attempts}")

        val next = current?.let { planner.markFailed(it, kind) }
        if (next == null) {
            Log.e(PlayerActivity.TAG, "[CHECK] failover exhausted attempts=${planner.attempts} tried=${planner.failedFlags()}")
            _state.update {
                it.copy(
                    status = "播放失败",
                    notice = "所有线路均失败（${planner.failedFlags().joinToString("、")}），原因：${kind.label}",
                    failedFlags = planner.failedFlags(),
                )
            }
            return
        }
        pendingPosition = keepPosition
        Log.i(PlayerActivity.TAG, "[CHECK] failover switch: ${current.lineFlag} -> ${next.lineFlag} (${kind.label}) attempt=${planner.attempts}")
        _state.update {
            it.copy(
                notice = "线路「${current.lineFlag}」失败（${kind.label}），已自动切到「${next.lineFlag}」",
                failedFlags = planner.failedFlags(),
            )
        }
        startPlayback(next)
    }

    /** 用户手动点线路：不记失败、不占尝试次数。 */
    fun selectLine(target: PlayCandidate) {
        if (!planner.select(target)) return
        val keep = player?.currentPosition ?: 0L
        pendingPosition = keep
        Log.i(PlayerActivity.TAG, "[CHECK] manual line switch: ${target.lineFlag} quality=${target.quality.label} keep=${keep}ms")
        _state.update { it.copy(notice = "手动切到「${target.lineFlag}」") }
        startPlayback(target)
    }

    /**
     * 用户手动选清晰度：把 planner 的候选范围收缩到该档，自动换线也只在这档内进行。
     * 切换时保留播放位置；该档无线路时 QualityFilter 会回退到全部并给出提示。
     */
    fun selectQuality(quality: Quality?) {
        if (quality == activeQuality) return
        val keep = player?.currentPosition ?: 0L
        val filtered = QualityFilter.filter(allCandidates, quality)
        activeQuality = if (filtered.fellBack) null else quality
        planner = FailoverPlanner(filtered.candidates)
        pendingPosition = keep
        val notice = if (filtered.fellBack) {
            "${quality?.label ?: "当前"} 暂无线路，已显示全部清晰度"
        } else {
            "已切到${quality?.label ?: "全部"}清晰度（${filtered.candidates.size} 条线路）"
        }
        Log.i(PlayerActivity.TAG, "[CHECK] quality filter: ${quality?.label ?: "全部"} -> ${filtered.candidates.size} lines fellBack=${filtered.fellBack} keep=${keep}ms")
        _state.update {
            it.copy(
                qualityFilter = activeQuality?.label ?: "全部",
                activeQuality = activeQuality,
                notice = notice,
                failedFlags = emptyList(),
            )
        }
        val first = planner.current() ?: return
        startPlayback(first)
    }

    /**
     * 切换硬解/软解。
     *
     * 当前播放页已不再暴露这个开关（见 [prepare] 的说明：重建播放器会让 surface 掉线，
     * 表现为黑屏只有声音；而自动模式本身已包含软解兜底）。方法保留，供后续
     * 需要「先建播放器再挂 surface」的改造复用，不要在 UI 上直接调用。
     */
    fun setDecodeMode(mode: DecodeMode) {
        if (mode == decodeMode) return
        val keep = player?.currentPosition ?: 0L
        decodeMode = mode
        pendingPosition = keep
        Log.i(PlayerActivity.TAG, "[CHECK] decode mode switch: ${mode.label} keep=${keep}ms")
        _state.update { it.copy(decodeMode = mode.label, notice = "已切到${mode.label}（重建播放器）") }

        player?.release()
        val rebuilt = buildPlayer().also { player = it }
        onPlayerReplaced?.invoke(rebuilt)

        val current = planner.current() ?: return
        startPlayback(current)
    }

    /** 失败后用户点「重试」：清空失败记录，从首选线路重来。 */
    fun retry() {
        planner.reset()
        val first = planner.current() ?: return
        pendingPosition = 0L
        Log.i(PlayerActivity.TAG, "[CHECK] failover retry from scratch: ${first.lineFlag}")
        _state.update { it.copy(notice = "已重置，重试「${first.lineFlag}」", failedFlags = emptyList()) }
        startPlayback(first)
    }

    fun setSpeed(speed: Float) {
        player?.playbackParameters = PlaybackParameters(speed)
        Log.i(PlayerActivity.TAG, "[CHECK] playback speed: ${speed}x")
        _state.update { it.copy(speed = speed) }
    }

    /** 当前内容类型，来自请求；没写就按直播处理。 */
    val watchKind: WatchKind get() = request?.kind ?: WatchKind.LIVE

    fun currentCandidate(): PlayCandidate? = planner.current() ?: planner.ordered.firstOrNull()

    /**
     * 存进度 + 记观看记录。
     *
     * 原来是播放页 `onStop` 干的活，现在搬家了：播放页退到后台时播放器还在放，
     * 真正的「离开」是服务被销毁或用户划掉任务，所以调用点跟着播放器走，
     * 同时保留播放页 onStop 调一次的旧行为（首页「继续观看」要立刻看到）。
     */
    fun saveProgressAndRecord() {
        val exo = player ?: return
        val candidate = currentCandidate() ?: return
        val live = watchKind == WatchKind.LIVE
        val duration = if (live) 0L else exo.duration.let { if (it > 0L) it else 0L }
        val position = if (live) 0L else exo.currentPosition.coerceAtLeast(0L)

        if (!live && duration > 0) {
            val key = PlaybackRouter.progressKey(candidate.url)
            prefs.edit().putLong(key + "_pos", position).putLong(key + "_dur", duration).apply()
            Log.i(PlayerActivity.TAG, "[CHECK] progress saved: ${position}ms / ${duration}ms key=$key")
        }

        val title = request?.title ?: candidate.title
        // vodId 一起落盘：首页「继续观看」靠它回来重新拉详情、补上剧集清单
        WatchHistoryStore.get(context)
            .record(
                title, candidate.url, watchKind, position, duration,
                request?.vodId.orEmpty(), request?.pic.orEmpty(),
            )
        Log.i(PlayerActivity.TAG, "[CHECK] history recorded kind=$watchKind title=$title pos=${position}ms dur=${duration}ms vodId=${request?.vodId}")
    }

    fun release() {
        scope.cancel()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        playlist = null
        episodeIndex = -1
        nextLoading = false
        player?.release()
        player = null
        request = null
        _state.value = EngineState()
        Log.i(PlayerActivity.TAG, "[CHECK] engine released")
    }

    companion object {
        private const val TIMEOUT_MS = 15_000

        /** 旧版本的单槽清单缓存，升级后仍读一次，之后由多槽缓存接管。 */
        private const val KEY_CACHED_PLAYLIST = "cached_playlist"

        /** 多槽缓存的剧名索引，按行分隔、最近优先。 */
        private const val KEY_CACHED_PLAYLIST_TITLES = "cached_playlist_titles"

        /** 单个槽位的前缀，后面接剧名 hash。 */
        private const val KEY_CACHED_PLAYLIST_PREFIX = "cached_playlist_"
        private const val DEFAULT_UA =
            "Mozilla/5.0 (Linux; Android 10; MI 6) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
    }
}
