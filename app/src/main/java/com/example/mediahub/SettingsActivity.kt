package com.example.mediahub

import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.example.mediahub.ui.theme.AppBottomBar
import com.example.mediahub.ui.theme.AppTab
import com.example.mediahub.ui.theme.MediaHubColors
import com.example.mediahub.ui.theme.MediaHubTheme
import com.example.mediahub.ui.theme.MediaCard
import com.example.mediahub.ui.theme.SectionHeader
import com.example.mediahub.ui.theme.StatusLine
import com.example.mediahub.ui.theme.StatusTone
import com.example.mediahub.ui.theme.Tag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 设置页：把原来分散在三个入口的配置收到一处。
 *
 * 之前首页底部是「点播 / 线路 / 直播源」，用户的感受是「点进去其实算同一个配置」——
 * 事实上有两套独立的源，只是入口名字没把边界说清：
 *
 * | 段落 | 存哪儿 | 影响什么 |
 * |---|---|---|
 * | 点播配置源 | `VodSourceStore` + `AppConfigCache` | 点播片单、详情、播放 |
 * | 直播订阅源 | `LiveSourceStore` | 首页频道列表 |
 * | 配置内线路 | 当前配置的 `urls[]` | 换哪个仓库的配置生效 |
 *
 * 所以这一页按「改动影响哪块内容」分段，而不是按页面历史分段。
 *
 * adb 入口（中文地址没法用 input text 敲）：`--es vodUrl <地址>`、`--es liveUrl <地址>`。
 */
class SettingsActivity : ComponentActivity() {

    /** 回前台 +1，重读 AppState：在点播页加载过源、或在别处切过线路，这里要跟着变。 */
    private val version = mutableStateOf(0)

    private val vodMsg = mutableStateOf("")
    private val liveMsg = mutableStateOf("")
    private val lineMsg = mutableStateOf("")
    /** 哪一段正在忙："vod" / "live" / "line"，空串表示都空闲。 */
    private val busy = mutableStateOf("")

    override fun onResume() {
        super.onResume()
        version.value += 1
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            MediaHubTheme {
                SettingsScreen(
                    version = version.value,
                    vodMsg = vodMsg.value,
                    liveMsg = liveMsg.value,
                    lineMsg = lineMsg.value,
                    busy = busy.value,
                    onLoadVod = { url, name -> lifecycleScope.launch { loadVod(url, name) } },
                    onClearVod = {
                        VodSourceStore.get(this).clear()
                        AppState.switchToDemo()
                        vodMsg.value = "已清除点播源，回到内置演示片单"
                        Log.i(TAG, "[CHECK] settings vod source cleared")
                        version.value += 1
                    },
                    onLoadLive = { url -> lifecycleScope.launch { loadLive(url) } },
                    onClearLive = {
                        LiveSourceStore.get(this).clear()
                        liveMsg.value = "已清除直播源，回首页恢复演示频道"
                        Log.i(TAG, "[CHECK] settings live source cleared")
                        version.value += 1
                    },
                    onSwitchLine = { index -> lifecycleScope.launch { switchLine(index) } },
                    onOpenHome = { startActivity(android.content.Intent(this@SettingsActivity, MainActivity::class.java)) },
                    onOpenLive = { startActivity(android.content.Intent(this@SettingsActivity, MainActivity::class.java)) },
                    onOpenVod = { startActivity(android.content.Intent(this@SettingsActivity, VodActivity::class.java)) },
                )
            }
        }

        // adb 入口：等价于在界面上填好地址点按钮
        intent.getStringExtra("vodUrl")?.takeIf { it.isNotBlank() }?.let { url ->
            Log.i(TAG, "[CHECK] settings auto vod url=$url")
            lifecycleScope.launch { loadVod(url, intent.getStringExtra("vodName").orEmpty()) }
        }
        intent.getStringExtra("liveUrl")?.takeIf { it.isNotBlank() }?.let { url ->
            Log.i(TAG, "[CHECK] settings auto live url=$url")
            lifecycleScope.launch { loadLive(url) }
        }
    }

    /**
     * 加载点播配置源。
     *
     * 只有成功才落盘地址：失败也写的话，下次启动会拿这个坏地址自动恢复，
     * 表现成「昨天还能看，今天重进掉回演示片单」，真凶只留在一行日志里。
     */
    private suspend fun loadVod(url: String, name: String) {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) {
            vodMsg.value = "请先填写配置地址"
            return
        }
        busy.value = "vod"
        vodMsg.value = "加载中…"
        val result = withContext(Dispatchers.IO) {
            runCatching { AppState.loadRealSource(trimmed, this@SettingsActivity) }
        }
        result.onSuccess {
            VodSourceStore.get(this).save(trimmed, name)
            val label = AppState.sourceTitle.ifBlank { trimmed }
            vodMsg.value = if (AppState.lastConfigFromCache) {
                "已用离线缓存加载：$label（网络不可用，站点列表是上次保存的）"
            } else {
                "已加载：$label"
            }
            Log.i(TAG, "[CHECK] settings vod loaded title=${AppState.sourceTitle} url=$trimmed")
            version.value += 1
        }.onFailure { e ->
            vodMsg.value = "加载失败：${e.message}"
            Log.e(TAG, "[CHECK] settings vod failed: ${e.message}")
        }
        busy.value = ""
    }

    private suspend fun loadLive(url: String) {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) {
            liveMsg.value = "请先填写订阅地址"
            return
        }
        busy.value = "live"
        liveMsg.value = "加载中…"
        val result = withContext(Dispatchers.IO) { LiveSourceLoader.load(trimmed) }
        when (result) {
            is LiveSourceLoader.Result.Ok -> {
                LiveSourceStore.get(this).save(trimmed, result.raw)
                liveMsg.value = "已应用 ${result.channels.size} 个频道，回首页生效"
                Log.i(TAG, "[CHECK] settings live ok url=$trimmed channels=${result.channels.size}")
                version.value += 1
            }
            is LiveSourceLoader.Result.Fail -> {
                liveMsg.value = "加载失败：${result.message}"
                Log.w(TAG, "[CHECK] settings live fail url=$trimmed reason=${result.message}")
            }
        }
        busy.value = ""
    }

    private suspend fun switchLine(index: Int) {
        busy.value = "line"
        lineMsg.value = "切换中…"
        val result = withContext(Dispatchers.IO) { runCatching { AppState.switchLine(index) } }
        result.onSuccess { msg ->
            lineMsg.value = msg
            Log.i(TAG, "[CHECK] settings line switched: $msg")
            version.value += 1
        }.onFailure { e ->
            lineMsg.value = "切换失败：${e.message ?: e.javaClass.simpleName}"
            Log.e(TAG, "[CHECK] settings line switch failed: ${e.message}")
        }
        busy.value = ""
    }

    companion object {
        const val TAG = "MediaHub"

        fun intent(context: android.content.Context): Intent =
            Intent(context, SettingsActivity::class.java)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    version: Int,
    vodMsg: String,
    liveMsg: String,
    lineMsg: String,
    busy: String,
    onLoadVod: (url: String, name: String) -> Unit,
    onClearVod: () -> Unit,
    onLoadLive: (url: String) -> Unit,
    onClearLive: () -> Unit,
    onSwitchLine: (index: Int) -> Unit,
    onOpenHome: () -> Unit = {},
    onOpenLive: () -> Unit = {},
    onOpenVod: () -> Unit = {},
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val vodStore = remember { VodSourceStore.get(context) }
    val liveStore = remember { LiveSourceStore.get(context) }

    // 输入框只在进页面时取一次当前值；version 变化说明源被换过，要跟着刷新
    var vodUrl by remember(version) { mutableStateOf(vodStore.url()) }
    var vodName by remember(version) { mutableStateOf(vodStore.customName()) }
    var liveUrl by remember(version) { mutableStateOf(liveStore.url()) }

    val lines = remember(version, lineMsg) { AppState.lines() }
    val active = remember(version, lineMsg) { AppState.activeLineName() }
    val sourceTitle = remember(version) { AppState.sourceTitle }
    val configUrl = remember(version) { AppState.realConfigUrl }
    val liveCustom = remember(version) { liveStore.hasCustom() }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            AppBottomBar(current = AppTab.SETTINGS, onSelect = { tab ->
                when (tab) {
                    AppTab.SETTINGS -> Unit
                    AppTab.HOME, AppTab.LIVE -> onOpenHome()
                    AppTab.VOD -> onOpenVod()
                }
            })
        },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "MediaHub · 设置",
                        style = MaterialTheme.typography.titleMedium,
                    )
                },
                colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
    ) { padding ->
        // 用 LazyColumn 而不是 Column + verticalScroll：内容本来就长过一屏，
        // 而且点播页/首页的列表都是这套滚动实现，同一套手势行为更不容易出意外。
        LazyColumn(
            Modifier
                .fillMaxSize()
                .padding(padding)
                // 手势条会盖住最后一段说明，上留一点空间
                .navigationBarsPadding(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // ── 1. 点播配置源 ──
            item {
                SectionCard(
                    title = "点播配置源",
                    hint = "影视仓 / TVBox 的配置地址（订阅）。决定点播页的片单、详情和播放来自哪个站。",
                ) {
                    Text(
                        "当前：${sourceTitle.ifBlank { if (configUrl.isBlank()) "内置演示片单" else "未命名配置" }}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (configUrl.isNotBlank()) {
                        Text(
                            configUrl,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = vodUrl,
                        onValueChange = { vodUrl = it },
                        label = { Text("配置地址") },
                        placeholder = { Text("http://www.饭太硬.net/tv") },
                        singleLine = true,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = vodName,
                        onValueChange = { vodName = it },
                        label = { Text("显示名称（可留空，按地址自动识别）") },
                        placeholder = { Text("例如：饭太硬") },
                        singleLine = true,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = { onLoadVod(vodUrl, vodName) },
                            enabled = busy.isEmpty(),
                            shape = MaterialTheme.shapes.medium,
                        ) {
                            Text(if (busy == "vod") "加载中…" else "加载配置源", style = MaterialTheme.typography.labelLarge)
                        }
                        OutlinedButton(
                            onClick = {
                                onClearVod()
                                vodUrl = ""
                                vodName = ""
                            },
                            enabled = busy.isEmpty(),
                            shape = MaterialTheme.shapes.medium,
                        ) {
                            Text("清除", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                    MessageLine(vodMsg)
                }
            }

            // ── 2. 直播订阅源 ──
            item {
                SectionCard(
                    title = "直播订阅源",
                    hint = "m3u / txt 频道列表（打开是 #EXTM3U 或「频道名,地址」）。决定首页频道表，" +
                        "与上面的点播配置互不影响；填影视仓配置地址也能从 lives 里拆出直播。",
                ) {
                    Text(
                        "当前：${if (liveCustom) "自定义订阅" else "内置演示频道"}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (liveCustom) {
                        Text(
                            liveStore.url(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = liveUrl,
                        onValueChange = { liveUrl = it },
                        label = { Text("订阅地址") },
                        placeholder = { Text("http://example.com/list.m3u") },
                        singleLine = true,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = { onLoadLive(liveUrl) },
                            enabled = busy.isEmpty(),
                            shape = MaterialTheme.shapes.medium,
                        ) {
                            Text(if (busy == "live") "加载中…" else "加载并应用", style = MaterialTheme.typography.labelLarge)
                        }
                        OutlinedButton(
                            onClick = {
                                onClearLive()
                                liveUrl = ""
                            },
                            enabled = busy.isEmpty(),
                            shape = MaterialTheme.shapes.medium,
                        ) {
                            Text("清除", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                    MessageLine(liveMsg)
                }
            }

            // ── 3. 配置内线路 ──
            item {
                SectionCard(
                    title = "配置内线路（${lines.size}）",
                    hint = "同一份配置里的多个仓库（urls[]）。切换后点播片单会换成另一套站点，" +
                        "收藏按站点分开记，换线不会串。",
                ) {
                    Text(
                        "当前生效：$active",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.height(8.dp))
                    lines.forEachIndexed { index, (name, url) ->
                        val isActive = name == active
                        // 当前线路整行高亮：原来只把名字染蓝，行数一多就找不到「现在用的是哪条」
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.small)
                                .background(
                                    if (isActive) {
                                        MaterialTheme.colorScheme.surfaceContainerHigh
                                    } else {
                                        androidx.compose.ui.graphics.Color.Transparent
                                    },
                                )
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (isActive) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    url,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (isActive) {
                                Tag("当前", color = MaterialTheme.colorScheme.primary)
                            } else {
                                TextButton(
                                    onClick = { onSwitchLine(index) },
                                    enabled = busy.isEmpty(),
                                ) {
                                    Text(
                                        if (busy == "line") "…" else "切换",
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                            }
                        }
                    }
                    MessageLine(lineMsg)
                }
            }

            item {
                StatusLine(
                    "两套源彼此独立：改点播源不会动首页频道，改直播源也不会动片单。",
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    hint: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    MediaCard {
        SectionHeader(title = title)
        Spacer(Modifier.height(6.dp))
        Text(
            hint,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        content()
    }
}

@Composable
private fun MessageLine(message: String) {
    if (message.isBlank()) return
    Spacer(Modifier.height(8.dp))
    StatusLine(
        message,
        tone = when {
            message.contains("失败") -> StatusTone.Error
            message.startsWith("已") -> StatusTone.Success
            else -> StatusTone.Accent
        },
    )
}
