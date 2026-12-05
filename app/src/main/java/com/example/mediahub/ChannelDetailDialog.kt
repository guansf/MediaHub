package com.example.mediahub

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.example.mediahub.core.live.DetailLine
import com.example.mediahub.core.live.ProgramDetail
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * OK 键弹出的独立节目详情层。
 *
 * 只用 Material3 主题色，不写死黑白，跟随系统深浅色。
 * 打开时焦点直接落在「播放直播」上：遥控器按 OK 即播，按方向键再选具体节目。
 */
@Composable
fun ChannelDetailDialog(
    detail: ProgramDetail,
    now: Long,
    onPlay: () -> Unit,
    onCatchup: (DetailLine) -> Unit,
    onDismiss: () -> Unit,
) {
    val clock = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val playFocus = remember { FocusRequester() }

    LaunchedEffect(detail.channelId) { playFocus.requestFocus() }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = MaterialTheme.shapes.large,
            tonalElevation = 6.dp,
            modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
        ) {
            Column(Modifier.padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = detail.channelName,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = detail.group + " · " + dayLabel(detail.dayOffset),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }

                Spacer(Modifier.height(10.dp))

                Text(
                    text = detail.headline(),
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (detail.liveLine != null) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )

                // 正在播出时给一条进度，遥控器上一眼能看出播到哪儿了
                detail.progress(now)?.let { ratio ->
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { ratio },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    detail.liveLine?.let { live ->
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = clock.format(Date(live.start)) + " - " + clock.format(Date(live.end)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                HorizontalDivider()
                Spacer(Modifier.height(8.dp))

                if (detail.isEmpty) {
                    Text(
                        text = "该频道当日暂无节目单",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                } else {
                    LazyColumn(Modifier.heightIn(max = 300.dp)) {
                        items(detail.lines, key = { it.index }) { line ->
                            ProgramDetailRow(
                                line = line,
                                clock = clock,
                                onCatchup = { onCatchup(line) },
                            )
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onPlay,
                        modifier = Modifier.weight(1f).focusRequester(playFocus),
                    ) {
                        Text("播放直播")
                    }
                    TextButton(onClick = onDismiss) { Text("返回") }
                }
            }
        }
    }
}

@Composable
private fun ProgramDetailRow(
    line: DetailLine,
    clock: SimpleDateFormat,
    onCatchup: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = clock.format(Date(line.start)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = line.title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (line.isLive) FontWeight.Bold else FontWeight.Normal,
            color = if (line.isLive) MaterialTheme.colorScheme.primary else Color.Unspecified,
            modifier = Modifier.weight(1f),
        )
        if (line.isLive) {
            Text(
                text = "直播中",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
        if (line.canCatchup) {
            TextButton(onClick = onCatchup, modifier = Modifier.padding(start = 6.dp)) {
                Text("回看", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

private fun dayLabel(dayOffset: Int): String = when (dayOffset) {
    0 -> "今天"
    1 -> "明天"
    else -> "后天"
}
