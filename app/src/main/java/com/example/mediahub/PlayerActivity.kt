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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.example.mediahub.core.player.DecodeMode
import com.example.mediahub.core.player.PlayCandidate
import com.example.mediahub.core.player.Quality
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
                    onSelectDecodeMode = { m -> PlaybackBridge.current()?.setDecodeMode(m) },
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

    override fun onStop() {
        // 后台播放期间服务还在放，这里只落一次进度与观看记录，供首页「继续观看」立刻可见
        PlaybackBridge.current()?.saveProgressAndRecord()
        super.onStop()
    }

    override fun onDestroy() {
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
    onSelectDecodeMode: (DecodeMode) -> Unit,
    onSeek: (Long) -> Unit,
    onSpeed: (Float) -> Unit,
    onRetry: () -> Unit,
) {
    val speeds = listOf(0.75f, 1f, 1.5f, 2f)
    var position by remember { mutableStateOf(0L) }
    var duration by remember { mutableStateOf(0L) }
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableStateOf(0f) }
    val decodeMode = DecodeMode.fromLabel(state.decodeMode)

    LaunchedEffect(state.index, state.status) {
        while (true) {
            val p = playerProvider()
            if (p != null && !dragging) {
                position = p.currentPosition.coerceAtLeast(0L)
                duration = p.duration.coerceAtLeast(0L)
            }
            delay(400)
        }
    }

    // 画面铺满整屏：原先标题、进度条、控制条都在 Column 里占高度，横屏下把 16:9 画面
    // 挤成一小条，两侧留大片白边。现在画面全屏，控制条改为半透明浮层，点画面可收起。
    var controlsVisible by remember { mutableStateOf(true) }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                    // FIT 会按 16:9 等比缩放，内容区比 16:9 更宽时两侧留黑边。
                    // ZOOM 放大到铺满容器（上下各裁掉一点边缘），左右零黑边。
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                }
            },
            update = { view -> view.player = playerProvider() },
            modifier = Modifier.fillMaxSize().clickable { controlsVisible = !controlsVisible },
        )

        if (controlsVisible) {
            // 顶部：频道名 + 关键状态；调试用的线路/清晰度等收进第二行小字
            Column(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.58f))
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
                        "${state.status} · ${state.speed}x",
                        color = Color.White.copy(alpha = 0.9f),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                    )
                }
                Text(
                    "${state.lineLabel} · ${state.quality} · ${state.qualityFilter} · ${state.decodeMode} · ${state.sourceType}",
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
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                // 自建进度条：可拖动定位；直播场景 duration 为 0 时禁用
                val seekable = duration > 0
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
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

                // 倍速 / 解码 / 清晰度 / 线路 / 重试：横向滚动，白字保证浮层上可读
                LazyRow(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    items(speeds) { speed ->
                        val active = speed == state.speed
                        TextButton(
                            onClick = { onSpeed(speed) },
                            colors = ButtonDefaults.textButtonColors(contentColor = Color.White),
                        ) {
                            Text(if (active) "●${speed}x" else "${speed}x", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    // 解码模式：切换会重建播放器（解码器在 ExoPlayer 构建时注入），进度会保留。
                    item {
                        Text(" 解码 ", color = Color.White.copy(alpha = 0.75f), style = MaterialTheme.typography.bodySmall)
                    }
                    items(DecodeMode.entries.toList()) { mode ->
                        val active = mode == decodeMode
                        TextButton(
                            onClick = { onSelectDecodeMode(mode) },
                            colors = ButtonDefaults.textButtonColors(contentColor = Color.White),
                        ) {
                            Text(if (active) "●${mode.label}" else mode.label, style = MaterialTheme.typography.bodySmall)
                        }
                    }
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
                    item {
                        Text(
                            " 线路 ${state.candidates.size} 条 / 失败 ${state.failedFlags.size} ",
                            color = Color.White.copy(alpha = 0.75f),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    items(state.candidates) { candidate ->
                        val failed = candidate.lineFlag in state.failedFlags
                        val active = candidate.lineFlag == state.lineLabel
                        Text(
                            text = "${candidate.lineFlag.ifEmpty { "默认" }}${if (candidate.quality != Quality.UNKNOWN) " · ${candidate.quality.label}" else ""}",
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
        }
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
