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
import androidx.media3.common.Player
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
import com.example.mediahub.core.player.FailureKind
import com.example.mediahub.core.player.FailoverPlanner
import com.example.mediahub.core.player.PlayCandidate
import com.example.mediahub.core.player.PlaybackProgress
import com.example.mediahub.core.player.PlaybackRouter
import com.example.mediahub.core.player.Quality
import com.example.mediahub.core.player.QualityFilter
import com.example.mediahub.core.player.SourceType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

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
class PlaybackEngine(private val context: Context) {

    private val _state = MutableStateFlow(EngineState())
    val state: StateFlow<EngineState> = _state.asStateFlow()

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

    private val prefs by lazy { context.getSharedPreferences(PlayerActivity.PREFS, Context.MODE_PRIVATE) }

    /** 服务一创建就把播放器建好：MediaSession 需要一个非空的 Player 才能构造。 */
    fun prepare() {
        if (player == null) {
            player = buildPlayer()
            decodeMode = DecodeMode.fromLabel(prefs.getString(PlayerActivity.KEY_DECODE_MODE, "").orEmpty())
            Log.i(PlayerActivity.TAG, "[CHECK] engine ready decodeMode=${decodeMode.label}")
        }
    }

    /** 当前内容的首选地址，供调用方判断「是不是同一个请求」。 */
    fun currentKey(): String = request?.key.orEmpty()

    fun currentTitle(): String = request?.title.orEmpty()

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
        pendingPosition = 0L
        switching = false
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

        // 续播：按首选线路 URL 取上次进度
        val saved = prefs.getLong(PlaybackRouter.progressKey(first.url) + "_pos", 0L)
        val savedDur = prefs.getLong(PlaybackRouter.progressKey(first.url) + "_dur", 0L)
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
            }
            if (state == Player.STATE_ENDED) {
                _state.update { it.copy(status = "播放结束") }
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
     * 切换硬解/软解：解码器是在 ExoPlayer 构建时注入的，必须重建播放器才能生效。
     * 保留当前进度并恢复到同一位置，避免用户误以为切换把播放打断了。
     *
     * 重建后要把 MediaSession 换绑到新实例，否则通知栏按的还是已释放的那个播放器。
     */
    fun setDecodeMode(mode: DecodeMode) {
        if (mode == decodeMode) return
        val keep = player?.currentPosition ?: 0L
        decodeMode = mode
        prefs.edit().putString(PlayerActivity.KEY_DECODE_MODE, mode.label).apply()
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
        player?.playbackParameters = androidx.media3.common.PlaybackParameters(speed)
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
        WatchHistoryStore.get(context).record(title, candidate.url, watchKind, position, duration)
        Log.i(PlayerActivity.TAG, "[CHECK] history recorded kind=$watchKind title=$title pos=${position}ms dur=${duration}ms")
    }

    fun release() {
        player?.release()
        player = null
        request = null
        _state.value = EngineState()
        Log.i(PlayerActivity.TAG, "[CHECK] engine released")
    }

    companion object {
        private const val TIMEOUT_MS = 15_000
        private const val DEFAULT_UA =
            "Mozilla/5.0 (Linux; Android 10; MI 6) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
    }
}
