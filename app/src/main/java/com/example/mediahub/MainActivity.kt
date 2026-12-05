package com.example.mediahub

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.draw.clip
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
import com.example.mediahub.ui.theme.AppBottomBar
import com.example.mediahub.ui.theme.AppTab
import com.example.mediahub.ui.theme.ChannelTabs
import com.example.mediahub.ui.theme.MediaHubTheme
import com.example.mediahub.ui.theme.SearchBar
import com.example.mediahub.ui.theme.MediaCard
import com.example.mediahub.ui.theme.SectionHeader
import com.example.mediahub.ui.theme.StatusLine
import com.example.mediahub.ui.theme.StatusTone
import com.example.mediahub.ui.theme.Tag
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

    /** 数字键缓冲：连按「1」「0」「1」跳 101 频道。 */
    private val channelInput = RemoteChannelInput()
    /** 当前频道数，由 MainScreen 回填，用于数字键越界判断。 */
    private var channelCount = 0
    /** 待 Composable 消费的遥控器命令。 */
    private val remoteCommand = mutableStateOf<RemoteCommand?>(null)

    /** 首页顶部的「继续观看」；每次回前台刷新，因为刚播完一条就该变。 */
    private val resumeRecord = mutableStateOf<WatchRecord?>(null)

    /**
     * 建频道表时用的直播源地址。
     *
     * 频道列表在 onCreate 里解析好交给 Compose，运行期不会自己重读 ——
     * 设置页换了订阅源回首页，得靠比对这里的值来触发重建。
     */
    private var liveUrlAtCreate = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppState.init()

        // 本地反代尽早起来：catvod 的 spider jar 会把播放地址改写成
        // http://127.0.0.1:<port>/proxy?...，端口由宿主注入。服务没起，播不了。
        AppState.ensureLocalProxy(this)

        // 点播真实源自动恢复：只存了地址，原文由 AppConfigCache 兜底。
        // 异步发起、不阻塞首页；点播页进第一屏片单前会 awaitRestore 等它。
        AppState.startRestore(this)

        // 自定义订阅源优先：填过地址就用上次成功拉取的原文还原频道（离线也能起），
        // 否则退回内置演示源。原文为空（首次设置还没拉成功）也退回演示源。
        val liveStore = LiveSourceStore.get(this)
        liveUrlAtCreate = liveStore.url()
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
            MediaHubTheme {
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
                    onOpenSettings = {
                        Log.i(TAG, "[CHECK] open settings screen")
                        startActivity(SettingsActivity.intent(this@MainActivity))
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
        // 设置页可能刚换过直播订阅源。频道表是 onCreate 里解析好交给 Compose 的，
        // 不重建的话回首页看到的还是旧频道，用户会以为设置没生效。
        val liveNow = LiveSourceStore.get(this).url()
        if (liveNow != liveUrlAtCreate) {
            Log.i(TAG, "[CHECK] live source changed in settings, rebuild channels: $liveUrlAtCreate -> $liveNow")
            liveUrlAtCreate = liveNow
            recreate()
            return
        }
        // 从播放页返回时刷新「继续观看」：刚看过的条目要立刻顶到最上面
        val latest = WatchHistoryStore.get(this).latest()
        resumeRecord.value = latest
        Log.i(
            TAG,
            "[CHECK] resume entry=${latest?.title ?: "无"} ${latest?.progressLabel().orEmpty()}",
        )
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
    onOpenSettings: () -> Unit,
    onResumePlay: (WatchRecord) -> Unit,
    onPlay: (Channel) -> Unit,
    onCatchup: (Channel, com.example.mediahub.core.model.Program) -> Unit,
) {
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

    // EPG 日期：今天/明天/后天。epgVersion 仅作 remember 的重组 key，源固定为内置 XMLTV。
    val dayOffset = remember { mutableStateOf(0) }
    val epgVersion = remember { mutableStateOf(0) }

    Scaffold(
        bottomBar = {
            AppBottomBar(current = AppTab.LIVE, onSelect = { tab ->
                when (tab) {
                    AppTab.LIVE -> Unit
                    AppTab.VOD -> onOpenVod()
                    AppTab.SETTINGS -> onOpenSettings()
                    AppTab.HOME -> Unit  // 首页即当前直播页
                }
            })
        },
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        // 琥珀色小方块作品牌锚点，替代之前没有标识的纯文字标题
                        Box(
                            Modifier
                                .width(8.dp)
                                .height(8.dp)
                                .clip(androidx.compose.foundation.shape.RoundedCornerShape(2.dp))
                                .background(MaterialTheme.colorScheme.primary),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "MediaHub",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.width(8.dp))
                        Tag("直播")
                    }
                },
                colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .padding(horizontal = 16.dp)
                .padding(top = 4.dp)
                .fillMaxSize()
        ) {
            // 影视仓式顶部搜索条 + 频道分组 Tab
            SearchBar(
                hint = "搜索频道 / 节目",
                onClick = { Log.i(MainActivity.TAG, "[CHECK] live search tapped") },
                modifier = Modifier.padding(bottom = 8.dp),
            )
            ChannelTabs(
                items = listOf("全部", "央视", "卫视", "地方", "影视"),
                selectedIndex = 0,
                onSelect = { idx ->
                    val filter = listOf("全部", "央视", "卫视", "地方", "影视")[idx]
                    Log.i(MainActivity.TAG, "[CHECK] live group filter: $filter")
                    // 频道列表按分组过滤
                    val filtered = if (filter == "全部") {
                        initialChannels
                    } else {
                        initialChannels.filter { ch ->
                            when (filter) {
                                "央视" -> ch.name.contains("CCTV", ignoreCase = true)
                                "卫视" -> ch.group.contains("卫视") || ch.name.contains("卫视")
                                "地方" -> ch.group.contains("地方") || ch.group.contains("本地")
                                "影视" -> ch.group.contains("影视") || ch.name.contains("电影")
                                else -> true
                            }
                        }
                    }
                    channels.value = filtered
                    filtered.firstOrNull()?.let { selected.value = it }
                },
                modifier = Modifier.padding(bottom = 8.dp),
            )

            // 继续观看：杀进程重进也能捡回上次看到哪儿，不用自己翻回那一集
            resume?.let { record ->
                MediaCard(
                    modifier = Modifier.padding(bottom = 10.dp),
                    highlighted = true,
                    onClick = { onResumePlay(record) },
                ) {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "继续观看",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                record.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                recordSubtitle(record),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Button(
                            onClick = { onResumePlay(record) },
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                horizontal = 14.dp,
                                vertical = 8.dp,
                            ),
                        ) {
                            Text(
                                if (record.kind == WatchKind.LIVE) "▶ 播放" else "▶ 续播",
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
            }

            SectionHeader(
                title = "频道列表",
                trailing = "${channels.value.size} 个",
                modifier = Modifier.padding(bottom = 6.dp),
            )

            if (digitHint.value.isNotEmpty()) {
                StatusLine(
                    "遥控器：${digitHint.value}",
                    tone = StatusTone.Accent,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
            LazyColumn(Modifier.weight(1f), state = listState) {
                items(channels.value) { channel ->
                    val requester = focusRequesters.getOrPut(channel.id) { FocusRequester() }
                    val isSelected = channel == selected.value
                    Card(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp)
                            .clickable { openDetail(channel, "tap") }
                            .focusRequester(requester)
                            .onFocusChanged { if (it.isFocused) selected.value = channel }
                            .focusable(true),
                        shape = MaterialTheme.shapes.medium,
                        colors = androidx.compose.material3.CardDefaults.cardColors(
                            // 选中态用容器色高亮 + 左侧色条，比整行换字色更不刺眼
                            containerColor = if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer
                            },
                        ),
                        elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 0.dp),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        ) {
                            // 选中指示条：遥控器/触摸下「当前在哪个频道」一眼可见
                            Box(
                                Modifier
                                    .width(3.dp)
                                    .height(20.dp)
                                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(2.dp))
                                    .background(
                                        if (isSelected) MaterialTheme.colorScheme.primary
                                        else androidx.compose.ui.graphics.Color.Transparent,
                                    ),
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = channel.name,
                                modifier = Modifier.weight(1f),
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (channel.group.isNotBlank()) {
                                Tag(channel.group)
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "▶",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // 右栏（节目单 + 四个入口）单独占一栏并可滚动。
            // 横屏 1080p 只有 360dp 高，「节目单 160dp + 两行按钮」会把频道列表压成 0 高、
            // 把最后一行「点播」整行挤出屏幕（曾实测点不到）。给它 weight 让位给频道列表，
            // 内部再滚动，任何机型的入口都不会不可达。
            //
            // 比例从 1:1 改成 5:4：等分时节目单标题正好卡在可视区上沿被切一半
            // （截图里能看到「节目单 · CCTV8」只露出下半截），列表多让一点给它。
            selected.value?.let { channel ->
                Column(
                    Modifier
                        .weight(1.25f)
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
                    SectionHeader(
                        title = "节目单 · ${channel.name}",
                        trailing = "${programs.size} 条",
                        modifier = Modifier.padding(top = 10.dp, bottom = 4.dp),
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
                            val active = dayOffset.value == offset
                            // 选中的日期做成实心胶囊：原来只靠「●」前缀区分，
                            // 深色底上那个小圆点几乎看不见，等于没有选中态。
                            Box(
                                Modifier
                                    .padding(end = 6.dp)
                                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp))
                                    .background(
                                        if (active) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.surfaceContainer,
                                    )
                                    .clickable {
                                        dayOffset.value = offset
                                        Log.i(MainActivity.TAG, "[CHECK] epg day switch: $label offset=$offset")
                                    }
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                            ) {
                                Text(
                                    label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (active) {
                                        MaterialTheme.colorScheme.onPrimary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            }
                        }
                        // 排期覆盖信息挪到日期按钮同一行右侧，省掉一整行高度
                        Text(
                            text = "覆盖 " + epg.availableDays().joinToString("/").ifEmpty { "无" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Column {
                        if (programs.isEmpty()) {
                            StatusLine("该频道当日暂无节目单")
                        } else {
                            programs.take(8).forEach { program ->
                                val now = System.currentTimeMillis()
                                val isLive = dayOffset.value == 0 && now in program.start until program.end
                                Row(
                                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                    modifier = Modifier.padding(vertical = 2.dp),
                                ) {
                                    Text(
                                        timeFormat.format(Date(program.start)),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        program.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (isLive) {
                                            MaterialTheme.colorScheme.onSurface
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (isLive) {
                                        Tag("直播中", color = MaterialTheme.colorScheme.primary)
                                    }
                                    if (com.example.mediahub.core.live.CatchupResolver.canCatchup(
                                            channel.primaryUrl, channel.catchup, program.end,
                                        )
                                    ) {
                                        androidx.compose.material3.OutlinedButton(
                                            onClick = { onCatchup(channel, program) },
                                            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                                horizontal = 10.dp,
                                                vertical = 4.dp,
                                            ),
                                            modifier = Modifier.padding(start = 6.dp),
                                        ) {
                                            Text("回看", style = MaterialTheme.typography.labelMedium)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = { onPlay(channel) },
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 12.dp),
                    ) {
                        Text("▶ 播放 ${channel.name}", style = MaterialTheme.typography.labelLarge)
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
