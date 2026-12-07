package com.example.mediahub.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.mediahub.R

/**
 * 三个页面共用的视觉组件。
 *
 * 抽出来的理由：首页/点播/设置此前各写一套 Card + Text 组合，颜色与间距互不一致，
 * 三页放在一起像三个 App。改一处即可全局生效。
 */

/** 内容卡片：浅色底上用白卡片 + 淡边框分层，轻阴影浮起。 */
@Composable
fun MediaCard(
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = if (highlighted) {
                MediaHubColors.AccentContainer
            } else {
                MaterialTheme.colorScheme.surface
            },
        ),
        // 浅色主题需要一点阴影让白卡片从浅灰底上浮起来；深色版这里曾经是 0.dp
        elevation = CardDefaults.cardElevation(
            defaultElevation = if (highlighted) 2.dp else 1.dp,
        ),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            if (highlighted) MediaHubColors.Accent.copy(alpha = 0.35f)
            else MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Column(Modifier.padding(14.dp), content = content)
    }
}

/**
 * 分区标题：左侧一条琥珀色竖线 + 标题 + 可选的右侧计数/说明。
 *
 * 竖线是刻意加的视觉锚点：深色页面上纯文字标题和正文区分度不够，
 * 一条 3dp 的色条能让「这是新的一段」在扫视时就被捕捉到。
 */
@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: String? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(3.dp)
                .height(16.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.primary),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (!trailing.isNullOrBlank()) {
            Text(
                text = trailing,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 状态/提示行：按语义上色（失败红、正常次级、成功绿）。 */
@Composable
fun StatusLine(
    text: String,
    modifier: Modifier = Modifier,
    tone: StatusTone = StatusTone.Neutral,
) {
    val color = when (tone) {
        StatusTone.Neutral -> MaterialTheme.colorScheme.onSurfaceVariant
        StatusTone.Accent -> MaterialTheme.colorScheme.primary
        StatusTone.Error -> MaterialTheme.colorScheme.error
        StatusTone.Success -> MediaHubColors.Success
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = color,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

enum class StatusTone { Neutral, Accent, Error, Success }

/**
 * 小标签（分类、分组、线路类型）。
 *
 * 用半透明底 + 同色文字，不用实心填充：实心色块在深色页面上太抢眼，
 * 一行出现四五个就会盖过片名本身。
 */
@Composable
fun Tag(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.secondary,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/** 页面底部的操作条容器：等宽两列，按钮之间留 10dp。 */
@Composable
fun ActionRow(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = { content() },
    )
}

/** 空态：一句说明 + 可选的动作按钮，避免留白让人以为「点了没生效」。 */
@Composable
fun EmptyState(
    text: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (action != null) {
            Spacer(Modifier.height(10.dp))
            action()
        }
    }
}

/** 细分割线：比 Material 默认更淡，避免在深色底上切出生硬的格子感。 */
@Composable
fun HairLine(modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(MaterialTheme.colorScheme.outlineVariant),
    )
}

/** 描边容器：给输入框之外的可点区域用，比 Card 轻一档。 */
@Composable
fun OutlinedBox(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(12.dp),
        content = content,
    )
}

// ─────────────────────────────────────────────────────────────
// 影视仓式布局组件（底部四 Tab 改造新增）
// ─────────────────────────────────────────────────────────────

/** 底部四个一级入口。三个 Activity 共用，点击跳到对应页面。 */
enum class AppTab(val label: String, val iconRes: Int) {
    HOME("首页", R.drawable.ic_tab_home),
    // 这一页是直播电视，菜单名直接叫「电视TV」：
    // 「直播」容易被理解成「正在直播的内容」，和点播页里的直播分类混在一起
    LIVE("电视TV", R.drawable.ic_tab_tv),
    VOD("点播", R.drawable.ic_tab_vod),
    SETTINGS("设置", R.drawable.ic_tab_settings),
}

/**
 * 常驻底部四 Tab：悬浮卡片式。
 *
 * 放在 Scaffold 的 bottomBar 里，由各 Activity 传入当前页与跳转回调。
 * 整条导航是浮在内容上的圆角白卡，选中项图标进橙红实心圆角块、文字转橙红；
 * 面性图标（filled）选中/未选中只换颜色，不换图形。
 *
 * 手势区避让：MI 6 gesture 区从 y≈1800 起，bottomBar 自带 navigationBarsPadding，
 * 原型里四 Tab 是常驻的，真机上必须保证第四项「设置」能点到。
 */
@Composable
fun AppBottomBar(
    current: AppTab,
    onSelect: (AppTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    // 外层透明容器 + 内嵌悬浮卡片：卡片两侧留出背景，才有「浮起来」的效果
    androidx.compose.material3.Surface(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding(),
        color = Color.Transparent,
        shadowElevation = 0.dp,
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(MediaHubColors.Surface)
                .border(1.dp, MediaHubColors.Outline, RoundedCornerShape(20.dp))
                .padding(vertical = 10.dp, horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppTab.entries.forEach { tab ->
                val active = tab == current
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSelect(tab) }
                        .padding(vertical = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    // 选中项图标进橙红实心圆角块；未选中透明底、图标走灰
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (active) MediaHubColors.Accent else Color.Transparent,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(tab.iconRes),
                            contentDescription = null,
                            modifier = Modifier.size(22.dp),
                            tint = if (active) {
                                MediaHubColors.OnAccent
                            } else {
                                MediaHubColors.TextTertiary
                            },
                        )
                    }
                    Spacer(Modifier.height(5.dp))
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                        color = if (active) MediaHubColors.Accent else MediaHubColors.TextSecondary,
                    )
                }
            }
        }
    }
}

/** 横向频道/分类 Tab：选中项橙红 + 下方 2dp 指示条，未选中灰色。 */
@Composable
fun ChannelTabs(
    items: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    androidx.compose.foundation.lazy.LazyRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        itemsIndexed(items) { index, label ->
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .clickable { onSelect(index) }
                    .padding(vertical = 4.dp),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (index == selectedIndex) MediaHubColors.Accent
                    else MediaHubColors.TextSecondary,
                    fontWeight = if (index == selectedIndex) androidx.compose.ui.text.font.FontWeight.Bold
                    else androidx.compose.ui.text.font.FontWeight.Normal,
                )
                Spacer(Modifier.height(3.dp))
                Box(
                    Modifier
                        .width(18.dp)
                        .height(2.dp)
                        .clip(RoundedCornerShape(1.dp))
                        .background(
                            if (index == selectedIndex) MediaHubColors.Accent
                            else androidx.compose.ui.graphics.Color.Transparent,
                        ),
                )
            }
        }
    }
}

/** 顶部搜索条：圆角白底 + 占位提示，右侧可选操作图标。 */
@Composable
fun SearchBar(
    hint: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: @Composable (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(999.dp))
            .background(MediaHubColors.Surface)
            .border(1.dp, MediaHubColors.Outline, RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "⌕",
            style = MaterialTheme.typography.bodyMedium,
            color = MediaHubColors.TextTertiary,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = hint,
            style = MaterialTheme.typography.bodySmall,
            color = MediaHubColors.TextTertiary,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (trailing != null) trailing()
    }
}

/**
 * 海报卡片：影视仓式 3:4 竖图 + 底部渐变遮罩片名。
 *
 * 源站的 pic 字段不一定返回（有的站点只有文字），所以留了 fallback：
 * 没有 URL 时用「片名首字 + 中性底色」占位，不显示空白框——
 * 空框会被当成加载失败，而首字占位用户能看懂这是什么。
 */
@Composable
fun PosterCard(
    title: String,
    pic: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabledBadge: String? = null,
) {
    val fallbackColors = listOf(
        Color(0xFFC9455E), Color(0xFF2B6CA3), Color(0xFFC98A2E),
        Color(0xFF3F9C86), Color(0xFF7A55B5), Color(0xFFB0503C),
    )
    val fallback = fallbackColors[title.hashCode().let { if (it == Int.MIN_VALUE) 0 else it % fallbackColors.size }.let { if (it < 0) -it else it }]
    Box(
        modifier = modifier
            // 固定 3:4：光给宽度的话，高度由图片自身比例决定，横图就矮一截、
            // 底部留白，同一行里一眼就能看出大小不一。
            .aspectRatio(3f / 4f)
            .clip(RoundedCornerShape(7.dp))
            .background(fallback)
            .clickable(onClick = onClick),
    ) {
        if (pic.isNotBlank()) {
            PosterImage(
                url = pic,
                contentDescription = title,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = title.take(1),
                    style = MaterialTheme.typography.headlineMedium,
                    color = Color.White.copy(alpha = 0.82f),
                )
            }
        }
        // 片名压在图片底部：渐变遮罩保证白字在任何海报上都可读
        Box(
            Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(
                    androidx.compose.ui.graphics.Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Color(0xCC000000)),
                    ),
                )
                .padding(top = 16.dp, bottom = 5.dp, start = 5.dp, end = 5.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!enabledBadge.isNullOrBlank()) {
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(MediaHubColors.Accent)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            ) {
                Text(enabledBadge, style = MaterialTheme.typography.labelSmall, color = Color.White)
            }
        }
    }
}

/** 横向海报行：分区标题 + 一行海报（固定高度，超出横向滚动）。 */
@Composable
fun PosterRow(
    title: String,
    items: List<Pair<String, String>>, // title to pic
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
    trailing: String? = null,
) {
    Column(modifier.fillMaxWidth()) {
        SectionHeader(title = title, trailing = trailing)
        Spacer(Modifier.height(8.dp))
        androidx.compose.foundation.lazy.LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(items) { _, (name, pic) ->
                PosterCard(
                    title = name,
                    pic = pic,
                    onClick = { onOpen(name) },
                    modifier = Modifier.width(96.dp),
                )
            }
        }
    }
}
