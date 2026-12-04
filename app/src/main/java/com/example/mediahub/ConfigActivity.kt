package com.example.mediahub

import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

class ConfigActivity : ComponentActivity() {

    /** 页面回到前台时 +1，强制重读 AppState：从点播页加载真实源后 back 回来，线路列表要跟着换。 */
    private val resumeVersion = mutableStateOf(0)

    override fun onResume() {
        super.onResume()
        resumeVersion.value += 1
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 杀进程重进后启动恢复可能还在联网：等它落地再 bump 一次，
        // 线路页才不会先显示演示源三条、随后偷偷变成真实线路。
        lifecycleScope.launch {
            if (AppState.awaitRestore()) {
                Log.i(TAG, "[CHECK] config page awaited vod source restore, mode=${AppState.mode}")
                resumeVersion.value += 1
            }
        }

        setContent {
            MaterialTheme {
                ConfigScreen(
                    version = resumeVersion.value,
                    onSwitch = { index ->
                        // 真实源的线路指向另一份远程配置，switchLine 会联网，必须在 IO 线程。
                        val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching { AppState.switchLine(index) }
                        }
                        result.onSuccess { msg -> Log.i(TAG, "[CHECK] $msg") }
                            .onFailure { e -> Log.e(TAG, "[CHECK] line switch failed: ${e.message}") }
                        result
                    },
                    onOpenVod = {
                        Log.i(TAG, "[CHECK] config open vod after switch line=${AppState.activeLineName()}")
                        startActivity(Intent(this@ConfigActivity, VodActivity::class.java))
                    },
                )
            }
        }
    }

    companion object {
        const val TAG = "MediaHub"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConfigScreen(
    version: Int,
    onSwitch: suspend (Int) -> Result<String>,
    onOpenVod: () -> Unit,
) {
    // 线路数据一律从 AppState 实时读，不再进 Composable 时快照一份。
    // version（回前台）和 lastMsg（切换成功）任一变化都触发重读，
    // 否则从点播页加载真实源 back 回来，列表还停在演示源那三条。
    var lastMsg by remember { mutableStateOf("") }
    var switching by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val active = remember(version, lastMsg) { AppState.activeLineName() }
    val lines = remember(version, lastMsg) { AppState.lines() }
    val sites = remember(version, lastMsg) { AppState.sites() }
    val flags = remember(version, lastMsg) { AppState.flags() }
    val sourceTitle = remember(version, lastMsg) { AppState.sourceTitle }
    val configUrl = remember(version, lastMsg) { AppState.realConfigUrl }

    Scaffold(
        topBar = { TopAppBar(title = { Text("MediaHub · 线路管理") }) }
    ) { padding ->
        Column(Modifier.padding(padding).padding(16.dp).fillMaxSize()) {
            Text("仓库集合 (${lines.size} 条线路)", style = MaterialTheme.typography.titleMedium)
            Text("当前生效：$active", style = MaterialTheme.typography.bodyMedium, color = Color(0xFF1565C0))
            Spacer(Modifier.height(12.dp))

            lines.forEachIndexed { index, (name, url) ->
                Card(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .clickable {
                            if (switching) return@clickable
                            switching = true
                            lastMsg = "切换中：$name…"
                            scope.launch {
                                val result = onSwitch(index)
                                result.onSuccess { msg ->
                                    // lastMsg 变化会触发上面 remember 重读 AppState 的线路/站点/标识。
                                    lastMsg = msg
                                }.onFailure { e ->
                                    // 失败不能改 active：AppState 里 source 也没切，界面必须跟它一致。
                                    lastMsg = "切换失败：${e.message ?: e.javaClass.simpleName}"
                                }
                                switching = false
                            }
                        }
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Row {
                            Text(
                                "$name${if (name == active) "  [当前]" else ""}",
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.weight(1f),
                                color = if (name == active) Color(0xFF1565C0) else Color.Unspecified,
                            )
                            Text("切换 ▶", style = MaterialTheme.typography.bodySmall)
                        }
                        Text(url, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            // 配置源这一层才是用户填的东西，站点是内部实现：
            // 把「🌞光影┃不卡」当源名报出来，用户会以为自己填错了地址。
            Text(
                "配置源：${sourceTitle.ifBlank { if (configUrl.isBlank()) "内置演示源" else "未命名配置" }}",
                style = MaterialTheme.typography.titleMedium,
            )
            if (configUrl.isNotBlank()) {
                Text(configUrl, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            } else {
                sites.forEach { site ->
                    Text("  · $site", style = MaterialTheme.typography.bodyMedium)
                }
            }
            Text("VIP 标识：${flags.joinToString(", ").ifEmpty { "无" }}", style = MaterialTheme.typography.bodySmall)

            if (lastMsg.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    lastMsg,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (lastMsg.contains("切换失败")) Color(0xFFC62828) else Color(0xFF2E7D32),
                )
            }

            Spacer(Modifier.height(16.dp))
            Button(onClick = onOpenVod, modifier = Modifier.fillMaxWidth()) {
                Text("查看点播片单（当前线路）")
            }
        }
    }
}
