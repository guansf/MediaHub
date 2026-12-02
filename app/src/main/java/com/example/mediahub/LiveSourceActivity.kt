package com.example.mediahub

import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 自定义直播订阅源配置页。
 *
 * 默认的频道列表是写死的假数据（全部指向内置 testclip），只能在离线时验证 UI。
 * 这个页面让用户填自己的 m3u/txt/json 订阅地址，拉取解析后落盘，
 * 回到首页就是真频道。
 *
 * 同时支持 adb 自动化：`am start -n .../.LiveSourceActivity --es url "<订阅地址>"`
 * 直接触发加载，绕开 MIUI 不稳定的 input 注入。全程日志前缀 [LIVESRC]。
 */
class LiveSourceActivity : ComponentActivity() {

    /** 实例级错误状态（不放 companion）：Compose 要能观察到它的变化并重绘提示。 */
    private val loadError = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val store = LiveSourceStore.get(this)
        val initialUrl = store.url()

        // adb 自动加载入口：带 --es url 就立即拉取并回首页
        intent.getStringExtra("url")?.let { autoUrl ->
            if (autoUrl.isNotBlank()) {
                Log.i(TAG, "[LIVESRC] auto load begin url=$autoUrl")
                lifecycleScope.launch {
                    doLoad(autoUrl, store)
                }
            }
        }

        setContent {
            MaterialTheme {
                SourceConfigScreen(
                    initialUrl = initialUrl,
                    error = loadError.value,
                    onLoad = { url -> lifecycleScope.launch { doLoad(url, store) } },
                    onClear = {
                        store.clear()
                        Log.i(TAG, "[LIVESRC] cleared, back to demo source")
                        goHome()
                    },
                    onBack = { finish() },
                )
            }
        }
    }

    private suspend fun doLoad(url: String, store: LiveSourceStore) {
        val result = withContext(Dispatchers.IO) { LiveSourceLoader.load(url) }
        when (result) {
            is LiveSourceLoader.Result.Ok -> {
                store.save(url, result.raw)
                loadError.value = null
                Log.i(
                    TAG,
                    "[LIVESRC] OK url=$url source=${result.sourceName.ifEmpty { "列表直链" }} " +
                        "live=${result.liveUrl} channels=${result.channels.size} " +
                        "groups=${result.channels.map { it.group }.distinct()} first=${result.channels.firstOrNull()?.name}",
                )
                goHome()
            }
            is LiveSourceLoader.Result.Fail -> {
                Log.w(TAG, "[LIVESRC] FAIL url=$url reason=${result.message}")
                loadError.value = result.message
            }
        }
    }

    private fun goHome() {
        startActivity(Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
        })
        finish()
    }

    companion object {
        const val TAG = "MediaHub"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourceConfigScreen(
    initialUrl: String,
    error: String?,
    onLoad: (String) -> Unit,
    onClear: () -> Unit,
    onBack: () -> Unit,
) {
    val url = remember { mutableStateOf(initialUrl) }

    Scaffold(
        topBar = { TopAppBar(title = { Text("MediaHub · 直播源") }) }
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .padding(16.dp)
                .fillMaxSize()
        ) {
            Text("自定义直播订阅", style = MaterialTheme.typography.titleMedium)
            Text(
                "支持两种地址：① 直播列表（m3u / txt，打开是 #EXTM3U 或「频道名,地址」）；" +
                    "② 影视仓 / TVBox 的「配置地址」（会自动从 lives 里拆出直播源）。",
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray,
            )
            Spacer(Modifier.height(12.dp))
            TextField(
                value = url.value,
                onValueChange = { url.value = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("http://example.com/list.m3u") },
                singleLine = true,
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = { onLoad(url.value) },
                modifier = Modifier.fillMaxWidth(),
                enabled = url.value.isNotBlank(),
            ) {
                Text("加载并应用")
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = onClear,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("清除，恢复演示源")
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) {
                Text("返回")
            }
            Spacer(Modifier.height(16.dp))
            error?.let { err ->
                Text("加载失败：$err", color = Color(0xFFC62828))
            }
        }
    }
}
