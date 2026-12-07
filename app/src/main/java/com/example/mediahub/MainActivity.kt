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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.mediahub.core.MockData
import com.example.mediahub.core.history.WatchKind
import com.example.mediahub.core.history.WatchRecord
import com.example.mediahub.core.live.PlaylistParser
import com.example.mediahub.core.live.RemoteChannelInput
import com.example.mediahub.core.model.Channel
import com.example.mediahub.ui.theme.AppBottomBar
import com.example.mediahub.ui.theme.AppTab
import com.example.mediahub.ui.theme.ChannelTabs
import com.example.mediahub.ui.theme.MediaHubTheme
import com.example.mediahub.ui.theme.MediaCard
import com.example.mediahub.ui.theme.SearchInputBar
import com.example.mediahub.ui.theme.SectionHeader
import com.example.mediahub.ui.theme.StatusLine
import com.example.mediahub.ui.theme.StatusTone
import com.example.mediahub.ui.theme.Tag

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
     * 当前频道表。
     *
     * 以前是 onCreate 里解析完当参数交给 Compose、设置页换源后靠 recreate() 整页重建，
     * 用户看到的是「切个源，整屏闪一下重画」。改成 Activity 持有状态原地替换：
     * 频道列表、滚动位置、选中态都留着，只有数据换了。
     */
    private var channelsState by mutableStateOf<List<Channel>>(emptyList())

    /** 当前选中频道的 id / 名称：换订阅源后据此把选中态和「上次观看」对回来。 */
    private var selectedChannelId = ""
    private var selectedChannelName = ""

    /**
     * 建频道表时用的直播源地址。
     *
     * 频道表只在 onCreate 和 onResume 里解析，不监听 store —— 设置页换了订阅源
     * 回到本页时，靠比对这里的值决定要不要原地换表。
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
        val channels = parseChannels()
        channelsState = channels
        channelCount = channels.size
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
                    channels = channelsState,
                    initialSelectedId = restored?.id,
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
                    onOpenHome = {
                        Log.i(TAG, "[CHECK] open home screen")
                        openTab(HomeActivity::class.java)
                    },
                    onOpenVod = {
                        Log.i(TAG, "[CHECK] open vod screen")
                        openTab(VodActivity::class.java)
                    },
                    onOpenSettings = {
                        Log.i(TAG, "[CHECK] open settings screen")
                        openTab(SettingsActivity::class.java)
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
                    onSelected = { channel ->
                        selectedChannelId = channel.id
                        selectedChannelName = channel.name
                    },
                )
            }
        }
    }

    /**
     * 解析当前订阅源成频道表。
     *
     * 自定义源优先、原文为空退回演示源；解析出空表也退回演示源，
     * 否则换到一个坏源会得到一片空白、看起来像 App 坏了。
     */
    private fun parseChannels(): List<Channel> {
        val store = LiveSourceStore.get(this)
        val raw = if (store.hasCustom()) store.raw() else ""
        return if (raw.isNotBlank()) {
            PlaylistParser.parse(raw).ifEmpty { PlaylistParser.parse(MockData.mockPlaylist()) }
        } else {
            PlaylistParser.parse(MockData.mockPlaylist())
        }
    }

    /**
     * 遥控器按键采集。方向键交给 Compose 焦点系统处理（不拦截，返回 super），
     * 数字键做频道号缓冲、OK 键播放当前频道、返回键退出本页。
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
                Log.i(TAG, "[CHECK] remote OK -> play selected channel")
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
        // 设置页可能刚换过直播订阅源。以前这里 recreate() 整页重建 —— 用户看到的是
        // 「换个源，整屏闪一下」。现在只把频道表换掉，选中态按 id/频道名找回，
        // 找回不到才退回第一个，滚动位置和其余状态都不动。
        val liveNow = LiveSourceStore.get(this).url()
        if (liveNow != liveUrlAtCreate) {
            val previous = channelsState.firstOrNull { it.id == selectedChannelId }
                ?: channelsState.firstOrNull { it.name == selectedChannelName }
            liveUrlAtCreate = liveNow
            val fresh = parseChannels()
            channelsState = fresh
            channelCount = fresh.size
            val keep = fresh.firstOrNull { previous != null && it.id == previous.id }
                ?: fresh.firstOrNull { previous != null && it.name == previous.name }
                ?: fresh.firstOrNull()
            selectedChannelId = keep?.id.orEmpty()
            selectedChannelName = keep?.name.orEmpty()
            Log.i(
                TAG,
                "[CHECK] live source changed in place: $liveNow channels=${fresh.size} keep=${keep?.name ?: "无"}",
            )
        }
        // 从播放页返回时刷新「上次观看」：刚看过的频道要立刻顶上去。
        // 只取直播记录 —— 这里曾经取的是「任意类型的最新一条」，结果在电视页上
        // 显示的是刚看的点播剧集，点「播放」又跳回影视，语义完全错位。
        val latest = WatchHistoryStore.get(this).latest(WatchKind.LIVE)
        resumeRecord.value = latest
        Log.i(
            TAG,
            "[CHECK] live resume entry=${latest?.title ?: "无"} ${latest?.progressLabel().orEmpty()}",
        )
    }

    companion object {
        const val TAG = "MediaHub"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    channels: List<Channel>,
    initialSelectedId: String? = null,
    resume: WatchRecord?,
    remoteCommand: RemoteCommand?,
    onRemoteConsumed: () -> Unit,
    onChannelCount: (Int) -> Unit,
    onSelected: (Channel) -> Unit = {},
    onOpenHome: () -> Unit,
    onOpenVod: () -> Unit,
    onOpenSettings: () -> Unit,
    onResumePlay: (WatchRecord) -> Unit,
    onPlay: (Channel) -> Unit,
) {
    // 分组与关键词都只影响「显示哪些」，原表始终是 Activity 来的完整频道表：
    // 之前过滤后又把结果写回同一个 state，从「央视」切「卫视」就等于在 29 条里再筛一次。
    var groupIndex by remember { mutableStateOf(0) }
    var keyword by remember { mutableStateOf("") }
    val groups = listOf("全部", "央视", "卫视", "地方", "影视")
    val filtered = remember(channels, groupIndex, keyword) {
        val group = groups.getOrElse(groupIndex) { "全部" }
        channels.filter { it.inGroup(group) && it.matches(keyword) }
    }

    val selected = remember {
        mutableStateOf(
            channels.firstOrNull { it.id == initialSelectedId } ?: channels.firstOrNull()
        )
    }

    // 遥控器焦点：列表滚动状态 + 每项 FocusRequester，数字键跳频道后把焦点移过去
    val listState = rememberLazyListState()
    val focusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val digitHint = remember { mutableStateOf("") }

    // 数字键缓冲按「当前显示的条数」判断越界：过滤后按下标跳才落到用户看到的那一条。
    LaunchedEffect(filtered) { onChannelCount(filtered.size) }

    // 换源/换分组/搜索后，选中项可能已经不在新列表里 —— 高亮悬空比不选中更让人困惑。
    LaunchedEffect(filtered) {
        if (filtered.none { it.id == selected.value?.id }) {
            selected.value = filtered.firstOrNull()
        }
    }

    // 选中项回报给 Activity：换订阅源时靠它按 id/名称把选中态找回来。
    LaunchedEffect(selected.value?.id) { selected.value?.let(onSelected) }

    // 消费 Activity 采集的遥控器命令。方向键不走这里，由 focusable 项自行移动焦点。
    LaunchedEffect(remoteCommand) {
        when (val cmd = remoteCommand) {
            is RemoteCommand.JumpTo -> {
                val target = filtered.getOrNull(cmd.index)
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
                // OK 直接播当前频道：原来弹的节目详情层是拿内置演示节目单拼的，
                // 真源绝大多数频道没有 EPG，弹出来只会是一层空壳。
                selected.value?.let { ch -> onPlay(ch) }
                onRemoteConsumed()
            }
            RemoteCommand.Back -> onRemoteConsumed()
            null -> Unit
        }
    }

    Scaffold(
        bottomBar = {
            AppBottomBar(current = AppTab.LIVE, onSelect = { tab ->
                when (tab) {
                    AppTab.HOME -> onOpenHome()
                    AppTab.LIVE -> Unit
                    AppTab.VOD -> onOpenVod()
                    AppTab.SETTINGS -> onOpenSettings()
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
                        Tag("电视TV")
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
            // 原来是静态 SearchBar，点了只打一行日志。直播没有 EPG 可搜，
            // 但频道名/分组本地就有，做成实时过滤比留个假入口有用。
            SearchInputBar(
                value = keyword,
                onValueChange = { keyword = it },
                hint = "搜索频道 / 分组",
                modifier = Modifier.padding(bottom = 8.dp),
            )
            ChannelTabs(
                items = groups,
                selectedIndex = groupIndex,
                onSelect = { idx -> groupIndex = idx },
                modifier = Modifier.padding(bottom = 8.dp),
            )

            // 上次看的频道：这一页是电视直播，历史必须只认直播 ——
            // 之前取的是全类型最新一条，刚看完点播剧回来，这里会显示那部剧集。
            resume?.let { record ->
                MediaCard(
                    modifier = Modifier.padding(bottom = 10.dp),
                    highlighted = true,
                    onClick = { onResumePlay(record) },
                ) {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "上次观看",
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
                trailing = "${filtered.size} 个",
                modifier = Modifier.padding(bottom = 6.dp),
            )

            if (digitHint.value.isNotEmpty()) {
                StatusLine(
                    "遥控器：${digitHint.value}",
                    tone = StatusTone.Accent,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
            if (filtered.isEmpty()) {
                StatusLine(
                    if (keyword.isBlank()) "这个分组下没有频道" else "没有匹配「$keyword」的频道",
                    tone = StatusTone.Accent,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
            LazyColumn(Modifier.weight(1f), state = listState) {
                // 带 key：过滤/换源后按 id 复用行，选中高亮和焦点不会串到隔壁频道上
                items(filtered, key = { it.id }) { channel ->
                    val requester = focusRequesters.getOrPut(channel.id) { FocusRequester() }
                    val isSelected = channel == selected.value
                    Card(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp)
                            // 点即播，同时把选中态挪过去：否则播完返回，
                            // 列表高亮还停在上一个频道，和上方「上次观看」对不上
                            .clickable {
                                selected.value = channel
                                onPlay(channel)
                            }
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
        }
    }
}

private fun kindLabel(kind: WatchKind): String = when (kind) {
    WatchKind.LIVE -> "直播"
    WatchKind.VOD -> "点播"
    WatchKind.CATCHUP -> "回看"
}

/** 分组匹配。源站的分组名五花八门（「央视频道」「央视」「CCTV」都有），名称也要兜一层。 */
private fun Channel.inGroup(groupName: String): Boolean = when (groupName) {
    "央视" -> name.contains("CCTV", ignoreCase = true) || group.contains("央视")
    "卫视" -> group.contains("卫视") || name.contains("卫视")
    "地方" -> group.contains("地方") || group.contains("本地")
    "影视" -> group.contains("影视") || group.contains("电影") || name.contains("电影")
    else -> true
}

/** 频道名或分组名任一命中即算匹配，用户不需要先判断该按哪个字段搜。 */
private fun Channel.matches(keyword: String): Boolean =
    keyword.isBlank() ||
        name.contains(keyword, ignoreCase = true) ||
        group.contains(keyword, ignoreCase = true)

/**
 * 卡片的第二行。直播只写类型，不拼进度 —— 否则会变成「直播 · 直播」。
 */
private fun recordSubtitle(record: WatchRecord): String =
    if (record.kind == WatchKind.LIVE) kindLabel(record.kind)
    else "${kindLabel(record.kind)} · ${record.progressLabel()}"
