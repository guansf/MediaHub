package com.example.mediahub

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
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
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.example.mediahub.ui.theme.AppBottomBar
import com.example.mediahub.ui.theme.AppTab
import com.example.mediahub.ui.theme.MediaHubColors
import com.example.mediahub.ui.theme.MediaHubTheme
import com.example.mediahub.ui.theme.MediaCard
import com.example.mediahub.ui.theme.SectionHeader
import com.example.mediahub.shim.PowDetector
import com.example.mediahub.ui.theme.StatusLine
import com.example.mediahub.ui.theme.StatusTone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 设置页：两套彼此独立的源收到一处。
 *
 * | 段落 | 存哪儿 | 影响什么 |
 * |---|---|---|
 * | 点播配置源 | `VodSourceStore` + `AppConfigCache` | 点播片单、详情、播放 |
 * | 直播订阅源 | `LiveSourceStore` | 电视TV 频道列表 |
 *
 * 「配置内线路」已移除：真实配置下 `urls[]` 为空（界面显示 0 条 / 未加载），
 * 这一段对用户没有任何作用，徒增困惑。
 *
 * adb 入口（中文地址没法用 input text 敲）：`--es vodUrl <地址>`、`--es liveUrl <地址>`。
 */
class SettingsActivity : ComponentActivity() {

    /** 回前台 +1，重读 AppState：在点播页加载过源，这里要跟着变。 */
    private val version = mutableStateOf(0)

    private val vodMsg = mutableStateOf("")
    private val liveMsg = mutableStateOf("")
    /** 哪一段正在忙："vod" / "live"，空串表示都空闲。 */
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
                    onOpenHome = { openTab(HomeActivity::class.java) },
                    onOpenLive = { openTab(MainActivity::class.java) },
                    onOpenVod = { openTab(VodActivity::class.java) },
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
        // 换源前清掉上一次的 PoW 命中，避免旧源的验证页误报成新源
        PowDetector.clear()
        val result = withContext(Dispatchers.IO) {
            runCatching { AppState.loadRealSource(trimmed, this@SettingsActivity) }
        }
        result.onSuccess {
            VodSourceStore.get(this).save(trimmed, name)
            val label = AppState.sourceTitle.ifBlank { trimmed }
            // CSP 爬虫 init 阶段会访问源站；若撞上 PoW 验证页，detector 已记下。
            // 用 peek 只读不消费，把标记留给片单页自己的提示。
            val powHint = if (!AppState.lastConfigFromCache && PowDetector.peekRecent()) {
                "\n该源需浏览器安全验证，片单可能为空，建议更换配置源"
            } else ""
            vodMsg.value = if (AppState.lastConfigFromCache) {
                "已用离线缓存加载：$label（网络不可用，站点列表是上次保存的）"
            } else {
                "已加载：$label$powHint"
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

    companion object {
        const val TAG = "MediaHub"
        // 进设置页原来这里有个 intent() 辅助方法，内部是自己拼 REORDER_TO_FRONT。
        // 三个调用方都改走 TabNav.openTab() 后它没了调用方——留着就是下次再有人
        // 用它进来、又绕过转场取消、切换重新变成「滑入」的入口，所以删掉。
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    version: Int,
    vodMsg: String,
    liveMsg: String,
    busy: String,
    onLoadVod: (url: String, name: String) -> Unit,
    onClearVod: () -> Unit,
    onLoadLive: (url: String) -> Unit,
    onClearLive: () -> Unit,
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

    val sourceTitle = remember(version) { AppState.sourceTitle }
    val configUrl = remember(version) { AppState.realConfigUrl }
    val liveCustom = remember(version) { liveStore.hasCustom() }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            AppBottomBar(current = AppTab.SETTINGS, onSelect = { tab ->
                when (tab) {
                    AppTab.SETTINGS -> Unit
                    AppTab.HOME -> onOpenHome()
                    AppTab.LIVE -> onOpenLive()
                    AppTab.VOD -> onOpenVod()
                }
            })
        },
        topBar = {
            TopAppBar(
                title = {
                    // 源名标签只在设置页显示：首页/电视TV/点播三页顶栏不再重复挂它，
                    // 那三页要的是「自己是什么页面」，而「当前用的是哪份配置」是设置页的信息。
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(
                            "MediaHub · 设置",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Spacer(Modifier.width(8.dp))
                        com.example.mediahub.ui.theme.Tag(
                            sourceTitle.ifBlank {
                                if (configUrl.isBlank()) "内置演示片单" else "未命名配置"
                            },
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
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
        message.contains("浏览器安全验证") -> StatusTone.Accent
        message.startsWith("已") -> StatusTone.Success
        else -> StatusTone.Accent
    },
    )
}
