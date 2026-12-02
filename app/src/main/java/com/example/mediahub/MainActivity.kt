package com.example.mediahub

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.mediahub.core.MockData
import com.example.mediahub.core.epg.EpgRepository
import com.example.mediahub.core.history.WatchKind
import com.example.mediahub.core.history.WatchRecord
import com.example.mediahub.core.live.PlaylistParser
import com.example.mediahub.core.live.ProgramDetailBuilder
import com.example.mediahub.core.live.RemoteChannelInput
import com.example.mediahub.core.model.Channel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 遥控器命令：Activity 采集按键后转成命令，MainScreen 观察并消费。 */
sealed interface RemoteCommand {
    /** 数字键跳频道，携带频道列表下标。 */
    data class JumpTo(val index: Int) : RemoteCommand
    /** OK 键：打开当前选中频道的独立节目详情弹层（不再直接起播）。 */
    data object Ok : RemoteCommand
    /** 返回键：在首页退出；若将来加二级页面可在此做层级判断。 */
    data object Back : RemoteCommand
}

class MainActivity : ComponentActivity() {

    /** 请求头验证用的回环探针，只在点「换线演练」时启动。 */
    private val probe by lazy { LoopbackProbeServer(this) }

    /** 数字键缓冲：连按「1」「0」「1」跳 101 频道。 */
    private val channelInput = RemoteChannelInput()
    /** 当前频道数，由 MainScreen 回填，用于数字键越界判断。 */
    private var channelCount = 0
    /** 待 Composable 消费的遥控器命令。 */
    private val remoteCommand = mutableStateOf<RemoteCommand?>(null)

    /** 首页顶部的「继续观看」；每次回前台刷新，因为刚播完一条就该变。 */
    private val resumeRecord = mutableStateOf<WatchRecord?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppState.init()

        // 自定义订阅源优先：填过地址就用上次成功拉取的原文还原频道（离线也能起），
        // 否则退回内置演示源。原文为空（首次设置还没拉成功）也退回演示源。
        val liveStore = LiveSourceStore.get(this)
        val customRaw = if (liveStore.hasCustom()) liveStore.raw() else ""
        val channels = if (customRaw.isNotBlank()) {
            PlaylistParser.parse(customRaw).ifEmpty { PlaylistParser.parse(MockData.mockPlaylist()) }
        } else {
            PlaylistParser.parse(MockData.mockPlaylist())
        }
        channelCount = channels.size
        val epg = EpgRepository().apply { load(MockData.mockEpgXml()) }
        Log.i(
            TAG,
            "[CHECK] channels parsed: ${channels.size} source=${if (liveStore.hasCustom()) "自定义:${liveStore.url()}" else "演示"}",
        )
        Log.i(TAG, "[CHECK] channel groups: ${channels.map { it.group }.distinct()}")

        // 杀进程重进：上次看的直播台自动选中。URL 优先匹配，其次按频道名兜底。
        val lastLive = WatchHistoryStore.get(this).latest(WatchKind.LIVE)
        val restored = lastLive?.let { record ->
            channels.firstOrNull { it.primaryUrl == record.url }
                ?: channels.firstOrNull { it.name == record.title }
        }
        Log.i(
            TAG,
            "[CHECK] restore last live channel=${restored?.name ?: "无"} " +
                "from=${lastLive?.title ?: "无记录"}",
        )

        setContent {
            MaterialTheme {
                MainScreen(
                    initialChannels = channels,
                    initialSelectedId = restored?.id,
                    epg = epg,
                    resume = resumeRecord.value,
                    remoteCommand = remoteCommand.value,
                    onRemoteConsumed = { remoteCommand.value = null },
                    onChannelCount = { channelCount = it },
                    onResumePlay = { record ->
                        Log.i(TAG, "[CHECK] resume play kind=${record.kind} title=${record.title} at=${record.positionMs}ms")
                        startActivity(
                            Intent(this@MainActivity, PlayerActivity::class.java).apply {
                                putExtra("name", record.title)
                                putExtra("url", record.url)
                                putExtra("kind", record.kind.name)
                            },
                        )
                    },
                    onOpenVod = {
                        Log.i(TAG, "[CHECK] open vod screen")
                        startActivity(Intent(this@MainActivity, VodActivity::class.java))
                    },
                    onOpenConfig = {
                        Log.i(TAG, "[CHECK] open config screen")
                        startActivity(Intent(this@MainActivity, ConfigActivity::class.java))
                    },
                    onOpenLiveSource = {
                        Log.i(TAG, "[CHECK] open live source screen")
                        startActivity(Intent(this@MainActivity, LiveSourceActivity::class.java))
                    },
                    onPlay = { channel ->
                        Log.i(TAG, "[CHECK] play channel=${channel.name} url=${channel.primaryUrl}")
                        startActivity(Intent(this@MainActivity, PlayerActivity::class.java).apply {
                            putExtra("name", channel.name)
                            putExtra("url", channel.primaryUrl)
                            putExtra("kind", "LIVE")
                            // 换台耗时以「用户点下去」为起点，播放页据此结算 tap→ready
                            putExtra("switchAt", android.os.SystemClock.elapsedRealtime())
                        })
                    },
                    onCatchup = { channel, program ->
                        val catchupUrl = com.example.mediahub.core.live.CatchupResolver.buildUrl(
                            channel.primaryUrl, program, channel.catchup,
                        )
                        if (catchupUrl == null) {
                            Log.i(TAG, "[CHECK] catchup unavailable channel=${channel.name}")
                        } else {
                            Log.i(TAG, "[CHECK] catchup url=$catchupUrl title=${program.title}")
                            startActivity(Intent(this@MainActivity, PlayerActivity::class.java).apply {
                                putExtra("name", "${channel.name} · 回看 · ${program.title}")
                                putExtra("url", catchupUrl)
                                putExtra("isCatchup", true)
                                putExtra("kind", "CATCHUP")
                            })
                        }
                    },
                    onDrill = {
                        probe.start()
                        Log.i(TAG, "[CHECK] open failover drill probe=${probe.guardedUrl}")
                        startActivity(Intent(this@MainActivity, PlayerActivity::class.java).apply {
                            putExtra("name", "换线容错演练")
                            putExtra("candidates", MockData.mockFailoverCandidates(probe.guardedUrl))
                        })
                    },
                )
            }
        }
    }

    /**
     * 遥控器按键采集。方向键交给 Compose 焦点系统处理（不拦截，返回 super），
     * 数字键做频道号缓冲、OK 键打开当前频道的节目详情弹层、返回键退出首页。
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val digit = keyCode - KeyEvent.KEYCODE_0
        if (digit in 0..9) {
            val restarted = channelInput.appendDigit(digit)
            val index = channelInput.resolveIndex(channelCount)
            Log.i(TAG, "[CHECK] remote digit: ${channelInput.peek()} index=$index restarted=$restarted")
            if (index != null) {
                remoteCommand.value = RemoteCommand.JumpTo(index)
                channelInput.clear()
            }
            return true
        }
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                Log.i(TAG, "[CHECK] remote OK -> open channel detail")
                remoteCommand.value = RemoteCommand.Ok
                return true
            }
            KeyEvent.KEYCODE_BACK -> {
                Log.i(TAG, "[CHECK] remote BACK -> exit main")
                remoteCommand.value = RemoteCommand.Back
                // 不拦截：让系统默认行为把 Activity 结束掉，避免自己造退出逻辑
                return super.onKeyDown(keyCode, event)
            }
        }
        // 方向键不拦截，交给 Compose 的 focusable 项移动焦点
        return super.onKeyDown(keyCode, event)
    }

    override fun onResume() {
        super.onResume()
        // 从播放页返回时刷新「继续观看」：刚看过的条目要立刻顶到最上面
        val latest = WatchHistoryStore.get(this).latest()
        resumeRecord.value = latest
        Log.i(
            TAG,
            "[CHECK] resume entry=${latest?.title ?: "无"} ${latest?.progressLabel().orEmpty()}",
        )
    }

    override fun onDestroy() {
        probe.stop()
        super.onDestroy()
    }

    companion object {
        const val TAG = "MediaHub"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    initialChannels: List<Channel>,
    initialSelectedId: String? = null,
    epg: EpgRepository,
    resume: WatchRecord?,
    remoteCommand: RemoteCommand?,
    onRemoteConsumed: () -> Unit,
    onChannelCount: (Int) -> Unit,
    onOpenVod: () -> Unit,
    onOpenConfig: () -> Unit,
    onOpenLiveSource: () -> Unit,
    onResumePlay: (WatchRecord) -> Unit,
    onPlay: (Channel) -> Unit,
    onCatchup: (Channel, com.example.mediahub.core.model.Program) -> Unit,
    onDrill: () -> Unit,
) {
    val formats = listOf("M3U", "TXT", "JSON", "HLS")
    val formatIndex = remember { mutableStateOf(0) }
    val channels = remember { mutableStateOf(initialChannels) }
    val selected = remember {
        mutableStateOf(
            initialChannels.firstOrNull { it.id == initialSelectedId } ?: initialChannels.firstOrNull()
        )
    }
    val timeFormat = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }

    // 遥控器焦点：列表滚动状态 + 每项 FocusRequester，数字键跳频道后把焦点移过去
    val listState = rememberLazyListState()
    val focusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val digitHint = remember { mutableStateOf("") }

    // OK 键节目详情弹层：null 表示关闭，否则是弹出时锁定的频道（避免焦点移动导致内容跳变）
    val detailOpen = remember { mutableStateOf(false) }
    val detailChannel = remember { mutableStateOf<Channel?>(null) }

    fun openDetail(channel: Channel, reason: String) {
        selected.value = channel
        detailChannel.value = channel
        detailOpen.value = true
        Log.i(MainActivity.TAG, "[CHECK] detail open channel=${channel.name} reason=$reason")
    }

    fun closeDetail() {
        if (detailOpen.value) {
            Log.i(MainActivity.TAG, "[CHECK] detail close channel=${detailChannel.value?.name}")
            detailOpen.value = false
        }
    }

    LaunchedEffect(Unit) { onChannelCount(channels.value.size) }

    // 消费 Activity 采集的遥控器命令。方向键不走这里，由 focusable 项自行移动焦点。
    LaunchedEffect(remoteCommand) {
        when (val cmd = remoteCommand) {
            is RemoteCommand.JumpTo -> {
                val target = channels.value.getOrNull(cmd.index)
                if (target != null) {
                    selected.value = target
                    listState.animateScrollToItem(cmd.index)
                    focusRequesters[target.id]?.requestFocus()
                    digitHint.value = "跳到 ${target.name}"
                    Log.i(MainActivity.TAG, "[CHECK] remote jump: index=${cmd.index} channel=${target.name}")
                }
                onRemoteConsumed()
            }
            RemoteCommand.Ok -> {
                selected.value?.let { ch -> openDetail(ch, "ok") }
                onRemoteConsumed()
            }
            RemoteCommand.Back -> onRemoteConsumed()
            null -> Unit
        }
    }

    // EPG 源与日期切换：XMLTV / JSON 两种源，今天/明天/后天三个日期
    val epgFormats = listOf("XMLTV", "JSON")
    val epgIndex = remember { mutableStateOf(0) }
    val dayOffset = remember { mutableStateOf(0) }
    val epgVersion = remember { mutableStateOf(0) }

    fun switchSource() {
        val next = (formatIndex.value + 1) % formats.size
        formatIndex.value = next
        val label = formats[next]
        val text = when (label) {
            "M3U" -> MockData.mockPlaylist()
            "TXT" -> MockData.mockPlaylistTxt()
            "JSON" -> MockData.mockPlaylistJson()
            else -> MockData.mockPlaylistHls()
        }
        val parsed = PlaylistParser.parse(text)
        channels.value = parsed
        selected.value = parsed.firstOrNull()
        Log.i(
            MainActivity.TAG,
            "[CHECK] source switch: $label channels=${parsed.size} groups=${parsed.map { it.group }.distinct()}",
        )
    }

    fun switchEpg() {
        val next = (epgIndex.value + 1) % epgFormats.size
        epgIndex.value = next
        val label = epgFormats[next]
        val text = if (label == "XMLTV") MockData.mockEpgXml() else MockData.mockEpgJson()
        epg.load(text)
        epgVersion.value += 1
        Log.i(
            MainActivity.TAG,
            "[CHECK] epg source switch: $label xmltv/json loaded days=${epg.availableDays()} hasSchedule=${epg.hasSchedule}",
        )
        selected.value?.let { ch ->
            Log.i(
                MainActivity.TAG,
                "[CHECK] epg programs today=${epg.programsFor(ch, 0).size} tomorrow=${epg.programsFor(ch, 1).size} day2=${epg.programsFor(ch, 2).size}",
            )
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    // 竖屏 360dp 宽度下，3 个以上 action 会把标题挤成两行（曾出现「Medi / aHub」）。
                    // 这里锁单行 + 省略号兜底，并把「线路 / 点播」下沉到底部按钮区。
                    Text(
                        text = "MediaHub · 直播",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium,
                    )
                },
                actions = {
                    // 用 TextButton 而不是 Button：Material Button 的内边距更大，会挤压标题
                    TextButton(onClick = ::switchSource) { Text("源 ${formats[formatIndex.value]}") }
                    TextButton(onClick = ::switchEpg) { Text("EPG ${epgFormats[epgIndex.value]}") }
                },
            )
        }
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .padding(16.dp)
                .fillMaxSize()
        ) {
            // 继续观看：杀进程重进也能捡回上次看到哪儿，不用自己翻回那一集
            resume?.let { record ->
                Card(
                    Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .clickable { onResumePlay(record) }
                ) {
                    Row(
                        Modifier.padding(12.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "继续观看：${record.title}",
                                style = MaterialTheme.typography.bodyLarge,
                                color = Color(0xFF1565C0),
                            )
                            Text(
                                recordSubtitle(record),
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.Gray,
                            )
                        }
                        Text(
                            if (record.kind == WatchKind.LIVE) "▶ 播放" else "▶ 续播",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }

            Text("频道列表 (${channels.value.size})", style = MaterialTheme.typography.titleMedium)

            if (digitHint.value.isNotEmpty()) {
                Text("遥控器：${digitHint.value}", style = MaterialTheme.typography.bodySmall, color = Color(0xFF1565C0))
            }
            LazyColumn(Modifier.weight(1f), state = listState) {
                items(channels.value) { channel ->
                    val requester = focusRequesters.getOrPut(channel.id) { FocusRequester() }
                    Card(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .clickable { openDetail(channel, "tap") }
                            .focusRequester(requester)
                            .onFocusChanged { if (it.isFocused) selected.value = channel }
                            .focusable(true)
                    ) {
                        Row(Modifier.padding(14.dp)) {
                            Text(
                                text = "${channel.name}  [${channel.group}]",
                                modifier = Modifier.weight(1f),
                                color = if (channel == selected.value) Color(0xFF1565C0) else Color.Unspecified,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text("▶")
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // 右栏（节目单 + 四个入口）单独占一栏并可滚动。
            // 横屏 1080p 只有 360dp 高，「节目单 160dp + 两行按钮」会把频道列表压成 0 高、
            // 把最后一行「点播」整行挤出屏幕（曾实测点不到）。给它 weight 让位给频道列表，
            // 内部再滚动，任何机型的入口都不会不可达。
            selected.value?.let { channel ->
                Column(
                    Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                ) {
                    val programs = remember(epgVersion.value, channel.name, dayOffset.value) {
                        epg.programsFor(channel, dayOffset.value)
                    }
                    LaunchedEffect(channel.name, dayOffset.value, epgVersion.value) {
                        Log.i(
                            MainActivity.TAG,
                            "[CHECK] programs for ${channel.name} day=${dayOffset.value}: ${programs.size} " +
                                "titles=${programs.map { it.title }}",
                        )
                    }

                    // 标题独占一行并锁单行：右侧三个日期按钮会吃掉约 180dp，
                    // 挤在同一行时「节目单 · CCTV1综合 (5)」会被折成两行。
                    Text(
                        text = "节目单 · ${channel.name} (${programs.size})",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    ) {
                        listOf(0, 1, 2).forEach { offset ->
                            val label = when (offset) {
                                0 -> "今天"
                                1 -> "明天"
                                else -> "后天"
                            }
                            TextButton(
                                onClick = {
                                    dayOffset.value = offset
                                    Log.i(MainActivity.TAG, "[CHECK] epg day switch: $label offset=$offset")
                                },
                                modifier = Modifier.padding(start = 2.dp),
                            ) {
                                Text(
                                    if (dayOffset.value == offset) "●$label" else label,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                        // 排期覆盖信息挪到日期按钮同一行右侧，省掉一整行高度
                        Text(
                            text = "覆盖：" + epg.availableDays().joinToString("/").ifEmpty { "无" },
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.Gray,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Column {
                        if (programs.isEmpty()) {
                            Text("该频道当日暂无节目单", color = Color.Gray)
                        } else {
                            programs.take(8).forEach { program ->
                                val now = System.currentTimeMillis()
                                val isLive = dayOffset.value == 0 && now in program.start until program.end
                                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    Text(
                                        "${timeFormat.format(Date(program.start))}  ${program.title}${if (isLive) "  [直播中]" else ""}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.weight(1f).padding(vertical = 3.dp),
                                    )
                                    if (com.example.mediahub.core.live.CatchupResolver.canCatchup(
                                            channel.primaryUrl, channel.catchup, program.end,
                                        )
                                    ) {
                                        Button(
                                            onClick = { onCatchup(channel, program) },
                                            modifier = Modifier.padding(start = 8.dp),
                                        ) {
                                            Text("回看", style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // 播放与演练并排，避免第二个按钮被挤出屏幕（Column 不可滚动）
                    Row(Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { onPlay(channel) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("播放", style = MaterialTheme.typography.bodyMedium)
                        }
                        Spacer(Modifier.padding(horizontal = 4.dp))
                        OutlinedButton(
                            onClick = onDrill,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("换线演练", style = MaterialTheme.typography.bodyMedium)
                        }
                    }

                    // 二级入口下沉：顶栏只留高频的「源 / EPG」，点播与线路放在底部，
                    // 既保住标题单行，也让遥控器只需在一处上下移动。
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = onOpenVod,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("点播", style = MaterialTheme.typography.bodyMedium)
                        }
                        Spacer(Modifier.padding(horizontal = 4.dp))
                        OutlinedButton(
                            onClick = onOpenConfig,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("线路", style = MaterialTheme.typography.bodyMedium)
                        }
                        Spacer(Modifier.padding(horizontal = 4.dp))
                        OutlinedButton(
                            onClick = onOpenLiveSource,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("直播源", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }

    // OK 键 / 点击频道卡片弹出的独立节目详情层。
    // 内容在打开那一刻锁定（频道 + 日期 + 时刻），不随首页焦点移动而跳变。
    val detailPayload = remember(detailOpen.value, detailChannel.value, dayOffset.value, epgVersion.value) {
        val channel = detailChannel.value
        if (!detailOpen.value || channel == null) {
            null
        } else {
            val programs = epg.programsFor(channel, dayOffset.value)
            val now = System.currentTimeMillis()
            DetailPayload(
                channel = channel,
                programs = programs,
                now = now,
                detail = ProgramDetailBuilder.build(channel, programs, now, dayOffset.value),
            )
        }
    }

    detailPayload?.let { payload ->
        LaunchedEffect(payload) {
            Log.i(
                MainActivity.TAG,
                "[CHECK] detail render channel=${payload.channel.name} day=${payload.detail.dayOffset} " +
                    "lines=${payload.detail.lines.size} live=${payload.detail.liveIndex} " +
                    "catchup=${payload.detail.lines.count { it.canCatchup }}",
            )
        }
        ChannelDetailDialog(
            detail = payload.detail,
            now = payload.now,
            onPlay = {
                Log.i(MainActivity.TAG, "[CHECK] detail play channel=${payload.channel.name}")
                closeDetail()
                onPlay(payload.channel)
            },
            onCatchup = { line ->
                payload.programs.getOrNull(line.index)?.let { program ->
                    Log.i(
                        MainActivity.TAG,
                        "[CHECK] detail catchup channel=${payload.channel.name} title=${program.title}",
                    )
                    closeDetail()
                    onCatchup(payload.channel, program)
                }
            },
            onDismiss = { closeDetail() },
        )
    }
}

/** 详情弹层的一次性快照：频道、当日节目、打开时刻、以及算好的展示模型。 */
private data class DetailPayload(
    val channel: Channel,
    val programs: List<com.example.mediahub.core.model.Program>,
    val now: Long,
    val detail: com.example.mediahub.core.live.ProgramDetail,
)

private fun kindLabel(kind: WatchKind): String = when (kind) {
    WatchKind.LIVE -> "直播"
    WatchKind.VOD -> "点播"
    WatchKind.CATCHUP -> "回看"
}

/**
 * 卡片的第二行。直播只写类型，不拼进度 —— 否则会变成「直播 · 直播」。
 */
private fun recordSubtitle(record: WatchRecord): String =
    if (record.kind == WatchKind.LIVE) kindLabel(record.kind)
    else "${kindLabel(record.kind)} · ${record.progressLabel()}"
