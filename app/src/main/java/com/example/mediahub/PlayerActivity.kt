package com.example.mediahub

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.example.mediahub.core.player.PlayCandidate
import com.example.mediahub.core.player.Quality
import com.example.mediahub.ui.theme.MediaHubColors
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.delay

/**
 * 播放页（现在只是一个「遥控器」）。
 *
 * 播放器本体在 [PlaybackService] 里，本类职责收窄成三件事：
 * 1. 把调用方的 Intent 转交服务（首次进入时）
 * 2. 用 [MediaController] 接上会话，把画面渲染到 [PlayerView]、把进度条读出来
 * 3. 把引擎里那些非标准操作（换线路、选清晰度、重建解码器）转给 [PlaybackBridge]
 *
 * 这样「按 Home / 锁屏」不再等于「停止播放」，而「按返回」仍然是真的退出播放。
 */
class PlayerActivity : ComponentActivity() {

    private var controller: MediaController? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private val connected = mutableStateOf<MediaController?>(null)

    /** 通知权限（API 33+）申请结果只用于打日志：没授权时服务仍在前台，只是通知栏看不到控制条。 */
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            Log.i(TAG, "[CHECK] notification permission granted=$granted")
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 播放页是真正的全屏：进页就收掉系统状态栏，画面延伸到屏幕最上沿。
        hidePlayerStatusBars(this)

        val reopen = intent.getBooleanExtra("reopen", false)
        val request = PlaybackRequest.fromIntent(intent)
        if (request == null) {
            Log.e(TAG, "[CHECK] no playable candidate")
            setContent {
                MaterialTheme {
                    Column(Modifier.fillMaxSize().padding(24.dp)) {
                        Text("没有可播放的地址", style = MaterialTheme.typography.titleMedium)
                        Text("请回上一页确认线路是否解析成功", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            return
        }

        ensureNotificationPermission()

        // 压测专用：驻留指定时长后自行退出
        val autoFinishMs = intent.getLongExtra("autoFinishMs", 0L)
        if (autoFinishMs > 0L) {
            Log.i(TAG, "[CHECK] soak auto finish in ${autoFinishMs}ms")
            Handler(Looper.getMainLooper()).postDelayed({
                if (!isFinishing) finish()
            }, autoFinishMs)
        }

        val engine = PlaybackBridge.current()
        val same = engine?.currentKey() == request.key
        // 换台语义（switchAt>0）必须重起；点通知回来（reopen）只在服务已经没了时才重起
        val needStart = when {
            reopen -> engine == null
            else -> !same || request.switchAt > 0L
        }
        Log.i(
            TAG,
            "[CHECK] player activity open reopen=$reopen sameContent=$same needStart=$needStart " +
                "kind=${request.kind} title=${request.title}",
        )
        if (needStart) PlaybackBridge.startPlayback(this, intent)

        setContent {
            MaterialTheme {
                val engineState by PlaybackBridge.state.collectAsState()
                PlayScreen(
                    title = engineState.title.ifEmpty { request.title },
                    state = engineState,
                    playerProvider = { connected.value },
                    onSelectLine = { c -> PlaybackBridge.current()?.selectLine(c) },
                    onSelectQuality = { q -> PlaybackBridge.current()?.selectQuality(q) },
                    onTogglePlay = {
                        val c = connected.value
                        if (c != null) {
                            when {
                                // 播完停在结尾：直接从头重播，否则按下去没有任何反应
                                c.playbackState == Player.STATE_ENDED -> {
                                    c.seekTo(0L)
                                    c.play()
                                }
                                c.playWhenReady -> c.pause()
                                else -> c.play()
                            }
                        }
                    },
                    onSeek = { ms -> connected.value?.seekTo(ms) },
                    onSpeed = { s -> PlaybackBridge.current()?.setSpeed(s) },
                    onRetry = { PlaybackBridge.current()?.retry() },
                )
            }
        }
    }

    /**
     * Android 13 起通知需要运行时授权。拒绝不影响播放，只是通知栏没有控制条 ——
     * 所以这里不阻塞、不弹二次说明，如实记一条日志即可。
     */
    private fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Log.i(TAG, "[CHECK] notification permission not required sdk=${Build.VERSION.SDK_INT}")
            return
        }
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        Log.i(TAG, "[CHECK] notification permission before request granted=$granted")
        if (!granted) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onStart() {
        super.onStart()
        if (controller != null || controllerFuture != null) return
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({
            runCatching { future.get() }
                .onSuccess { c ->
                    controller = c
                    connected.value = c
                    Log.i(TAG, "[CHECK] controller connected playing=${c.isPlaying} state=${c.playbackState}")
                }
                .onFailure { Log.e(TAG, "[CHECK] controller connect failed: ${it.message}") }
        }, ContextCompat.getMainExecutor(this))
    }

    /**
     * 从后台/通知回到播放页时系统会重新绘制状态栏，这里再收一次，保证全屏状态不被打断。
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hidePlayerStatusBars(this)
    }

    /**
     * 离开播放页前落一次进度与观看记录，供首页「继续观看」立刻可见。
     *
     * 必须在 onPause 写而不是 onStop：返回首页时对方 onResume 早于本页 onStop，
     * 写到 onStop 就赶不上首页那次刷新 —— 刚看的片子回首页看不到排在最前，
     * 要再进出一次才更新。切后台（Home/锁屏）也会先走 onPause，覆盖到。
     */
    override fun onPause() {
        PlaybackBridge.current()?.saveProgressAndRecord()
        super.onPause()
    }

    override fun onDestroy() {
        showPlayerStatusBars(this)
        if (isFinishing) {
            // 返回键离开 = 不看了：停服务、释放播放器。切后台（Home/锁屏）不会走到这里
            Log.i(TAG, "[CHECK] player activity finishing, stopping playback service")
            PlaybackBridge.stopPlayback(this)
        }
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        controller?.release()
        controller = null
        connected.value = null
        super.onDestroy()
    }

    /**
     * 遥控器快进快退：左右键每次 10s，长按由系统重复的 KeyEvent 自然累进。
     * 直播流 duration<=0 时 seek 无意义，跳过并记日志，避免用户以为按键坏了。
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val delta = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> -SEEK_STEP_MS
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> SEEK_STEP_MS
            else -> 0L
        }
        if (delta != 0L) {
            val p = controller
            val duration = p?.duration ?: -1L
            if (p == null || duration <= 0) {
                Log.i(TAG, "[CHECK] remote seek skipped (live or no player) key=$keyCode")
                return true
            }
            val target = (p.currentPosition + delta).coerceIn(0L, duration)
            p.seekTo(target)
            Log.i(TAG, "[CHECK] remote seek: ${if (delta > 0) "+${delta / 1000}s" else "${delta / 1000}s"} -> ${target}ms of ${duration}ms repeat=${event?.repeatCount ?: 0}")
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    companion object {
        const val TAG = "MediaHub"
        const val PREFS = "mediahub_playback"
        const val KEY_DECODE_MODE = "decode_mode"
        private const val SEEK_STEP_MS = 10_000L
    }
}

@Composable
fun PlayScreen(
    title: String,
    state: EngineState,
    playerProvider: () -> Player?,
    onSelectLine: (PlayCandidate) -> Unit,
    onSelectQuality: (Quality?) -> Unit,
    onTogglePlay: () -> Unit,
    onSeek: (Long) -> Unit,
    onSpeed: (Float) -> Unit,
    onRetry: () -> Unit,
) {
    val speeds = listOf(0.75f, 1f, 1.5f, 2f)
    val context = LocalContext.current
    var position by remember { mutableStateOf(0L) }
    var duration by remember { mutableStateOf(0L) }
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableStateOf(0f) }
    // 「用户是否要播放」而不是「此刻是否在出帧」：缓冲中 playWhenReady 仍为 true，
    // 按钮应该还是暂停，按下去能取消这次播放；用 isPlaying 会在每次缓冲时闪成三角形。
    var playing by remember { mutableStateOf(false) }

    LaunchedEffect(state.index, state.status) {
        while (true) {
            val p = playerProvider()
            if (p != null) {
                playing = p.playWhenReady && p.playbackState != Player.STATE_ENDED
                if (!dragging) {
                    position = p.currentPosition.coerceAtLeast(0L)
                    duration = p.duration.coerceAtLeast(0L)
                }
            } else {
                // 控制器还在异步连接时拿不到播放状态，先用引擎状态兜底，
                // 否则刚进播放页那一刻会出现「画面在播、按钮却是三角形」。
                playing = state.status == "播放中"
            }
            delay(400)
        }
    }

    // 画面铺满整屏：原先标题、进度条、控制条都在 Column 里占高度，横屏下把 16:9 画面
    // 挤成一小条，两侧留大片白边。现在画面全屏，控制条改为半透明浮层。
    var controlsVisible by remember { mutableStateOf(true) }
    // 倍速收成竖排下拉：展开时面板浮在按钮上方，不占布局高度。
    var expandedMenu by remember { mutableStateOf(false) }
    // 同一时刻只允许一个下拉展开，否则两个面板会叠在一起
    var expandedFill by remember { mutableStateOf(false) }
    // 画面缩放：默认「适应」，保证画面完整。片源的画面比例差别很大
    // （实测有 2.39:1 的动画片），铺满会把左右两侧各切掉一截，
    // 演职员表、字幕边缘这种贴边内容首当其冲，所以不能让铺满当默认。
    // 选区写进 prefs：这是长期偏好，不该每次进播放页重新选。
    val videoPrefs = remember { context.getSharedPreferences(PlayerActivity.PREFS, Context.MODE_PRIVATE) }
    var fillScreen by remember { mutableStateOf(videoPrefs.getBoolean(KEY_FILL_SCREEN, false)) }

    /**
     * 点画面 = 暂停/继续。
     *
     * 之前是「点画面切控制条显隐」，但横屏看片时最常用的操作就是暂停，
     * 底部那个 30dp 的按钮每次都得瞄准。现在整块画面就是开关：
     * 暂停时控制条留在屏幕上（要拖进度、切集），继续播放后几秒自动收起。
     *
     * 控制条的空白区域也走这一个入口：暂停后想继续，不用特意躲开控制条去点画面中央。
     */
    val onTapPlayArea: () -> Unit = {
        // 系统状态栏被临时滑出后，点一下画面就重新收起
        hidePlayerStatusBars(context)
        when {
            // 面板开着时，点画面先收面板：此刻用户的意图是「关掉这个弹层」，
            // 顺带把片子暂停了会很突兀
            expandedMenu || expandedFill -> {
                expandedMenu = false
                expandedFill = false
            }
            else -> {
                controlsVisible = true
                onTogglePlay()
            }
        }
    }
    // 画面和两层浮层共用同一个交互源：indication 关掉了，不需要各自的涟漪状态
    val tapInteraction = remember { MutableInteractionSource() }

    // 播放中自动收起控制条；暂停时一直留着。拖动进度条、展开倍速面板期间也不收，
    // 否则手还在进度条上，控制条就没了。
    LaunchedEffect(playing, controlsVisible, dragging, expandedMenu, expandedFill) {
        if (controlsVisible && playing && !dragging && !expandedMenu && !expandedFill) {
            delay(AUTO_HIDE_CONTROLS_MS)
            // 这段时间里用户可能刚好点了暂停：再确认一次，别把暂停后的控制条也收掉
            if (playing && !dragging && !expandedMenu && !expandedFill) controlsVisible = false
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                }
            },
            update = { view ->
                view.player = playerProvider()
                // 缩放模式必须跟着状态走。默认 FIT：ZOOM 铺满是以「裁掉超出部分」换来的，
                // 片源比屏幕宽时左右两侧会被切掉 —— 实测一条 2.39:1 的动画片，
                // 铺满时左右各裁约 17%，演职员表直接切在屏幕外。
                // 想铺满的用户可以在「画面」里自己选，选择会被记住。
                view.resizeMode = if (fillScreen) {
                    AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                } else {
                    AspectRatioFrameLayout.RESIZE_MODE_FIT
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = tapInteraction,
                    indication = null,
                    onClick = onTapPlayArea,
                ),
        )

        if (controlsVisible) {
            // 顶部：频道名 + 关键状态；调试用的线路/清晰度等收进第二行小字
            Column(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.58f))
                    // 浮层自己吃掉点击（走同一个「点画面=暂停」入口）：
                    // 不拦的话点在这块空白处会穿透到下面的 AndroidView，手势语义就分裂了
                    .clickable(interactionSource = tapInteraction, indication = null) { onTapPlayArea() }
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        title,
                        color = Color.White,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        // 引擎的 status 只在 READY/ENDED 时更新，用户暂停后不会变，
                        // 这里按播放意图覆盖一下，免得暂停了右上角还写着「播放中」。
                        "${if (!playing && state.status != "播放结束") "已暂停" else state.status} · ${state.speed}x",
                        color = Color.White.copy(alpha = 0.9f),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                    )
                }
                Text(
                    // 只留用户看得懂的：清晰度 + 流类型。线路名/筛选词属于内部概念，
                    // 之前那行「默认 · 720P · 全部 · HLS」容易被当成「清晰度选项」。
                    // 清晰度识别不出来（HLS 源常常没标）时直接不写，别挂个「未知」。
                    listOfNotNull(
                        state.quality.takeIf { it.isNotEmpty() && it != Quality.UNKNOWN.label },
                        state.sourceType.takeIf { it.isNotEmpty() },
                    ).joinToString(" · "),
                    color = Color.White.copy(alpha = 0.62f),
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                )
                if (state.notice.isNotEmpty()) {
                    Text(
                        state.notice,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                    )
                }
            }

            // 底部：进度条 + 控制按钮，半透明浮层，不再挤占画面高度
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.62f))
                    // 画面已延伸到手势区，控制条内容要抬起来，避免按钮落在手势热区。
                    .navigationBarsPadding()
                    // 同顶部：空白处的点击也交给「点画面=暂停」，不让它漏到画面层
                    .clickable(interactionSource = tapInteraction, indication = null) { onTapPlayArea() }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                // 自建进度条：可拖动定位；直播场景 duration 为 0 时禁用
                val seekable = duration > 0
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    // 暂停/继续放在进度条最左侧，符合播放器惯例，也不和横滑的线路按钮抢位置。
                    PlayPauseButton(isPlaying = playing, onToggle = onTogglePlay)
                    Spacer(Modifier.width(4.dp))
                    Text(
                        formatTime(if (dragging) dragValue.toLong() else position),
                        color = Color.White,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Slider(
                        value = if (dragging) {
                            dragValue
                        } else {
                            position.toFloat().coerceIn(0f, duration.coerceAtLeast(1L).toFloat())
                        },
                        onValueChange = { v ->
                            dragging = true
                            dragValue = v
                        },
                        onValueChangeFinished = {
                            val target = dragValue.toLong()
                            Log.i(PlayerActivity.TAG, "[CHECK] user seek to ${target}ms of ${duration}ms")
                            onSeek(target)
                            position = target
                            dragging = false
                        },
                        enabled = seekable,
                        valueRange = 0f..duration.coerceAtLeast(1L).toFloat(),
                        modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
                    )
                    Text(
                        formatTime(duration),
                        color = Color.White,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }

                // 第二行：只在「确实有得选」的时候露选项，平时不拿排障信息占屏幕。
                // 清晰度要多档才有意义，线路要多条才有得切，「重试」只在播放真的失败时出现。
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                LazyRow(
                    Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 清晰度筛选：只在候选中实际出现过的档位里生成按钮，避免点了没线路。
                    if (state.qualities.size > 1) {
                        item {
                            Text(" 清晰度 ", color = Color.White.copy(alpha = 0.75f), style = MaterialTheme.typography.bodySmall)
                        }
                        item {
                            val active = state.activeQuality == null
                            TextButton(
                                onClick = { onSelectQuality(null) },
                                colors = ButtonDefaults.textButtonColors(contentColor = Color.White),
                            ) {
                                Text(if (active) "●全部" else "全部", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        items(state.qualities) { q ->
                            val active = state.activeQuality == q
                            TextButton(
                                onClick = { onSelectQuality(q) },
                                colors = ButtonDefaults.textButtonColors(contentColor = Color.White),
                            ) {
                                Text(if (active) "●${q.label}" else q.label, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    // 只有一条线路时没有可切换的对象，整组隐藏；标签统一成「线路N」，
                    // 避免片源里的「默认」「高清」这类别名被误认成清晰度。
                    if (state.candidates.size > 1) {
                        item {
                            Text(
                                " 线路 ",
                                color = Color.White.copy(alpha = 0.75f),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        items(state.candidates.size) { index ->
                            val candidate = state.candidates[index]
                            val failed = candidate.lineFlag in state.failedFlags
                            // 按索引判断高亮：同一条线路可能有多档清晰度，lineFlag 会重复
                            val active = index == state.index
                            Text(
                                text = "线路${index + 1}",
                                style = MaterialTheme.typography.bodySmall,
                                color = when {
                                    active -> MaterialTheme.colorScheme.onPrimary
                                    failed -> Color.Gray
                                    else -> Color.White
                                },
                                modifier = Modifier
                                    .padding(end = 8.dp)
                                    .background(
                                        color = if (active) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.18f),
                                        shape = RoundedCornerShape(12.dp),
                                    )
                                    .clickable { onSelectLine(candidate) }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                    // 全部线路都失败才给重试；正常播放时不占位置。
                    if (state.status == "播放失败") {
                        item {
                            TextButton(
                                onClick = onRetry,
                                colors = ButtonDefaults.textButtonColors(contentColor = Color.White),
                            ) {
                                Text("重试", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                Spacer(Modifier.width(6.dp))
                // 画面缩放放在倍速左边：倍速是每次看片都可能调的，位置保持最靠右的手指落点
                DropdownTrigger(
                    label = "画面 ${if (fillScreen) "铺满" else "适应"}",
                    title = "画面缩放",
                    expanded = expandedFill,
                    options = listOf("适应", "铺满"),
                    selected = if (fillScreen) "铺满" else "适应",
                    onToggle = {
                        expandedFill = !expandedFill
                        expandedMenu = false
                    },
                    onPick = { value ->
                        fillScreen = value == "铺满"
                        // 落盘失败也不影响这一次播放，只是下次回来会回到默认值
                        videoPrefs.edit().putBoolean(KEY_FILL_SCREEN, fillScreen).apply()
                        expandedFill = false
                    },
                )
                DropdownTrigger(
                    label = "倍速 ${state.speed}x",
                    title = "播放速度",
                    expanded = expandedMenu,
                    options = speeds.map { "${it}x" },
                    selected = "${state.speed}x",
                    onToggle = {
                        expandedMenu = !expandedMenu
                        expandedFill = false
                    },
                    onPick = { value ->
                        value.dropLast(1).toFloatOrNull()?.let(onSpeed)
                        expandedMenu = false
                    },
                )
                }
            }
        }
    }
}

/**
 * 播放/暂停按钮。图标用 Canvas 自绘：项目没有引入 material-icons-extended，
 * 为了两个三角形/竖条多拉一个图标库不值得。
 * 尺寸跟倍速入口对齐（30dp 高），点击由自己消费，不会穿透到画面触发「点屏幕暂停」。
 */
@Composable
private fun PlayPauseButton(isPlaying: Boolean, onToggle: () -> Unit) {
    Box(
        Modifier
            .size(30.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onToggle),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(13.dp)) {
            if (isPlaying) {
                // 暂停：两根竖条
                val barWidth = size.width * 0.3f
                drawRect(Color.White, topLeft = Offset(0f, 0f), size = Size(barWidth, size.height))
                drawRect(
                    Color.White,
                    topLeft = Offset(size.width - barWidth, 0f),
                    size = Size(barWidth, size.height),
                )
            } else {
                // 播放：右向三角形。左边留一点空隙，视觉重心才不偏。
                val path = Path().apply {
                    moveTo(size.width * 0.12f, 0f)
                    lineTo(size.width, size.height / 2f)
                    lineTo(size.width * 0.12f, size.height)
                    close()
                }
                drawPath(path, Color.White)
            }
        }
    }
}

/**
 * 播放器底部的折叠入口：按钮显示当前值，点击向上弹竖排单列面板。
 * 尺寸按原型压到最小：面板宽 116dp、内边距 6dp、选项 12sp/上下 5dp，
 * 选中项用主题橙红高亮，点选后由调用方收起。
 *
 * 注意：入口盒子必须固定成按钮高度（30dp）。面板一旦作为普通子项参与测量，
 * 展开后会把整行、进而把底部控制条整体撑高，把进度条顶到画面中间去。
 * 这里用 wrapContentHeight(unbounded = true) 让面板按内容高度测量后向上溢出绘制，
 * 父链没有 clip，画得出来但不占布局高度。
 */
@Composable
private fun DropdownTrigger(
    label: String,
    title: String,
    expanded: Boolean,
    options: List<String>,
    selected: String,
    onToggle: () -> Unit,
    onPick: (String) -> Unit,
) {
    Box(Modifier.height(30.dp)) {
        TextButton(
            onClick = onToggle,
            colors = ButtonDefaults.textButtonColors(contentColor = Color.White),
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
            modifier = Modifier.height(30.dp),
        ) {
            Text(label, style = MaterialTheme.typography.bodySmall, maxLines = 1)
            Spacer(Modifier.width(3.dp))
            Text(if (expanded) "▴" else "▾", color = Color.White.copy(alpha = 0.7f), fontSize = 10.sp)
        }
        if (expanded) {
            Column(
                Modifier
                    .align(Alignment.BottomEnd)
                    // 面板可以超出 30dp 的入口盒子，按自身高度向上排。
                    .wrapContentHeight(align = Alignment.Bottom, unbounded = true)
                    // 面板底部抬到按钮上沿之上 6dp，不遮挡按钮本身。
                    .offset(y = (-36).dp)
                    .width(116.dp)
                    .background(Color(0xFF1A1B20).copy(alpha = 0.96f), RoundedCornerShape(10.dp))
                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
                    .padding(6.dp),
            ) {
                Text(
                    title,
                    color = Color.White.copy(alpha = 0.52f),
                    fontSize = 10.sp,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
                options.forEachIndexed { index, option ->
                    val active = option == selected
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(
                                if (active) MediaHubColors.Accent else Color.White.copy(alpha = 0.08f),
                            )
                            .clickable { onPick(option) }
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(option, color = Color.White, fontSize = 12.sp)
                    }
                    if (index < options.lastIndex) Spacer(Modifier.height(2.dp))
                }
            }
        }
    }
}

/**
 * 只隐藏顶部状态栏，不动底部导航栏/手势区：
 * 底部手势保留系统返回路径，控制条再单独加 navigationBarsPadding 避让，
 * 避免之前 MIUI 手势区吃掉按钮点击的问题复发。
 */
private fun hidePlayerStatusBars(context: android.content.Context) {
    val activity = context as? android.app.Activity ?: return
    WindowCompat.setDecorFitsSystemWindows(activity.window, false)
    WindowInsetsControllerCompat(activity.window, activity.window.decorView).apply {
        hide(WindowInsetsCompat.Type.statusBars())
        // 从顶部下滑可临时呼出状态栏，松手后自动收起，不会把用户锁在全屏里。
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }
}

/** 离开播放页时恢复状态栏；每个 Activity 有独立 Window，这里只恢复本页。 */
private fun showPlayerStatusBars(context: android.content.Context) {
    val activity = context as? android.app.Activity ?: return
    runCatching {
        WindowInsetsControllerCompat(activity.window, activity.window.decorView)
            .show(WindowInsetsCompat.Type.statusBars())
    }
}

private fun formatTime(ms: Long): String {
    if (ms <= 0) return "00:00"
    val totalSec = ms / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
}

/**
 * 播放中控制条的自动收起时间。
 *
 * 3 秒够看清标题与进度，又不至于一直压在画面上；暂停时不走这条逻辑，控制条会一直留着。
 */
private const val AUTO_HIDE_CONTROLS_MS = 3_000L

/**
 * 画面缩放的偏好键：true = 铺满（裁掉超出部分），false = 适应（完整画面）。
 *
 * 默认值是「适应」—— 裁剪是不可逆的信息损失，宽银幕片源动辄左右各切掉六分之一，
 * 而且切掉的正好是贴边的演职员表、字幕。想铺满的用户点一次就会被记住。
 */
private const val KEY_FILL_SCREEN = "screen_fill"
