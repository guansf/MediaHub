package com.example.mediahub

import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.mediahub.core.MockData
import com.example.mediahub.core.diagnostics.SoakConfig
import com.example.mediahub.core.live.PlaylistParser

/**
 * 稳定性压测的界面壳。真正的循环在 `SoakRunner`（进程级单例）里跑，
 * 这里只负责渲染与启停按钮 —— 页面被系统销毁重建也不影响压测继续推进。
 *
 * 为什么不做成 adb 脚本：这台 MIUI 拒绝 `adb shell input` 注入（INJECT_EVENTS 无权），
 * 换台无法脚本化；进程内自测还能拿到精确的 PSS 采样点。
 */
class SoakActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val channels = PlaylistParser.parse(MockData.mockPlaylist())
        Log.i(TAG, "[CHECK] soak screen open channels=${channels.size} runnerRunning=${SoakRunner.running}")
        // 长跑用 adb 直接拉起并开跑，避免依赖屏幕坐标（MIUI 的 input 注入时好时坏）。
        val autoStart = intent.getBooleanExtra("autoStart", false) && savedInstanceState == null

        setContent {
            MaterialTheme {
                SoakScreen(
                    config = SoakRunner.config,
                    running = SoakRunner.running,
                    phase = SoakRunner.phase,
                    progress = SoakRunner.progress,
                    pss = SoakRunner.pssText,
                    result = SoakRunner.resultText,
                    onStart = { SoakRunner.start(this, channels) },
                    onQuickCheck = {
                        Log.i(TAG, "[CHECK] soak quick check begin")
                        SoakRunner.start(
                            this,
                            channels,
                            SoakConfig(switchRounds = 5, dwellMillis = 4_000L, holdMinutes = 1),
                        )
                    },
                    onStop = { SoakRunner.stop("手动停止") },
                )
            }
        }
        if (autoStart) {
            Log.i(TAG, "[SOAK] autoStart via intent, hold=${SoakRunner.currentConfig.holdMinutes}min")
            SoakRunner.start(this, channels)
        }
    }

    companion object {
        const val TAG = "MediaHub"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SoakScreen(
    config: SoakConfig,
    running: Boolean,
    phase: String,
    progress: String,
    pss: String,
    result: String,
    onStart: () -> Unit,
    onQuickCheck: () -> Unit,
    onStop: () -> Unit,
) {
    Scaffold(topBar = { TopAppBar(title = { Text("MediaHub · 稳定性压测") }) }) { padding ->
        Column(
            Modifier
                .padding(padding)
                .padding(16.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
        ) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    Text("压测方案", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "① 换台 ${config.switchRounds} 次：每次拉起播放页驻留 ${config.dwellMillis / 1000} 秒后退出\n" +
                            "② 长稳 ${config.holdMinutes} 分钟：同一路循环播放，每 60 秒采样 PSS\n" +
                            "预计总时长 ${config.totalMillis / 60_000L} 分钟",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            Text("阶段：$phase", style = MaterialTheme.typography.bodyLarge)
            if (progress.isNotEmpty()) {
                Text(progress, style = MaterialTheme.typography.bodyMedium, color = Color(0xFF1565C0))
            }
            if (pss.isNotEmpty()) {
                Text("当前 PSS：$pss", style = MaterialTheme.typography.bodyMedium)
            }

            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(onClick = onStart, enabled = !running, modifier = Modifier.weight(1f)) {
                    Text(if (running) "压测进行中" else "开始压测")
                }
                OutlinedButton(onClick = onStop, enabled = running, modifier = Modifier.weight(1f)) {
                    Text("中止")
                }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = onQuickCheck,
                enabled = !running,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("快速自检（5 次换台 + 1 分钟长稳，约 2 分钟）")
            }

            if (result.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        Text("结果", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(6.dp))
                        Text(result, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Text(
                "压测期间请让屏幕保持点亮、不要切换应用；数据同时写入 logcat（[SOAK] 前缀）。",
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray,
            )
        }
    }
}
