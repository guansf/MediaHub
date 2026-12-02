package com.example.mediahub

import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

class ConfigActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            MaterialTheme {
                ConfigScreen(
                    initialActive = AppState.activeLineName(),
                    lines = AppState.lines(),
                    initialSites = AppState.sites(),
                    onSwitch = { index ->
                        val msg = AppState.switchLine(index)
                        Log.i(TAG, "[CHECK] $msg")
                        msg
                    },
                    onOpenVod = {
                        Log.i(TAG, "[CHECK] config open vod after switch line=${AppState.activeLineName()}")
                        startActivity(Intent(this@ConfigActivity, VodActivity::class.java))
                    },
                    onOpenSoak = {
                        Log.i(TAG, "[CHECK] config open soak")
                        startActivity(Intent(this@ConfigActivity, SoakActivity::class.java))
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
    initialActive: String,
    lines: List<Pair<String, String>>,
    initialSites: List<String>,
    onSwitch: (Int) -> String,
    onOpenVod: () -> Unit,
    onOpenSoak: () -> Unit,
) {
    var active by remember { mutableStateOf(initialActive) }
    var sites by remember { mutableStateOf(initialSites) }
    var lastMsg by remember { mutableStateOf("") }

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
                            lastMsg = onSwitch(index)
                            active = name
                            sites = AppState.sites()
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
            Text("当前站点 (${sites.size})", style = MaterialTheme.typography.titleMedium)
            sites.forEach { site ->
                Text("  · $site", style = MaterialTheme.typography.bodyMedium)
            }
            Text("VIP 标识：${AppState.flags().joinToString(", ").ifEmpty { "无" }}", style = MaterialTheme.typography.bodySmall)

            if (lastMsg.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(lastMsg, style = MaterialTheme.typography.bodySmall, color = Color(0xFF2E7D32))
            }

            Spacer(Modifier.height(16.dp))
            Button(onClick = onOpenVod, modifier = Modifier.fillMaxWidth()) {
                Text("查看点播片单（当前线路）")
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onOpenSoak, modifier = Modifier.fillMaxWidth()) {
                Text("稳定性压测（换台 50 次 + 长稳 54 分钟）")
            }
        }
    }
}
