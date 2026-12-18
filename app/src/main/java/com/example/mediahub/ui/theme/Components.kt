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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * 三个页面共用的视觉组件。
 *
 * 抽出来的理由：首页/点播/设置此前各写一套 Card + Text 组合，颜色与间距互不一致，
 * 三页放在一起像三个 App。改一处即可全局生效。
 */

/**
 * 间距阶梯：全项目只有这 5 个值（docs/UI_DESIGN.md 第 1 条）。
 *
 * 之前页面里散着 22 种 dp 值（2/3/4/5/6/7/10/13/14/18/20/30/32/34…），
 * 相邻区块的间距全靠手感，这就是「看着乱」但说不出哪里不对的原因。
 * 改 UI 时只从这里取，不写字面量。
 */
object Space {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
}

/**
 * 线性图标：统一 24dp 画布、1.8 描边、圆头圆角。
 *
 * 底栏原来用 Unicode 字形（⌂ ▤ ▦ ◉），不同 ROM 的字体里这些符号的粗细、基线、
 * 甚至是否存在都不一样，是「廉价感」最直接的来源。这里手写 path 而不引
 * material-icons-extended：那个包会给 APK 加 1MB+，而我们只要 6 个图标。
 */
private fun strokeIcon(name: String, block: PathBuilder.() -> Unit): ImageVector =
    ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = block,
        )
    }.build()

object MediaHubIcons {
    val Home = strokeIcon("Home") {
        moveTo(3.5f, 10.5f); lineTo(12f, 3.5f); lineTo(20.5f, 10.5f)
        moveTo(5.5f, 9f); lineTo(5.5f, 20f); lineTo(18.5f, 20f); lineTo(18.5f, 9f)
        moveTo(9.5f, 20f); lineTo(9.5f, 14f); lineTo(14.5f, 14f); lineTo(14.5f, 20f)
    }
    val Tv = strokeIcon("Tv") {
        moveTo(3f, 5f); lineTo(21f, 5f); lineTo(21f, 16f); lineTo(3f, 16f); close()
        moveTo(12f, 16f); lineTo(12f, 20f)
        moveTo(8f, 20f); lineTo(16f, 20f)
    }
    val Grid = strokeIcon("Grid") {
        moveTo(3.5f, 3.5f); lineTo(10.5f, 3.5f); lineTo(10.5f, 10.5f); lineTo(3.5f, 10.5f); close()
        moveTo(13.5f, 3.5f); lineTo(20.5f, 3.5f); lineTo(20.5f, 10.5f); lineTo(13.5f, 10.5f); close()
        moveTo(3.5f, 13.5f); lineTo(10.5f, 13.5f); lineTo(10.5f, 20.5f); lineTo(3.5f, 20.5f); close()
        moveTo(13.5f, 13.5f); lineTo(20.5f, 13.5f); lineTo(20.5f, 20.5f); lineTo(13.5f, 20.5f); close()
    }
    val Sliders = strokeIcon("Sliders") {
        moveTo(4f, 7f); lineTo(20f, 7f)
        moveTo(4f, 17f); lineTo(20f, 17f)
        moveTo(9f, 4.8f); arcTo(2.2f, 2.2f, 0f, true, true, 9f, 9.2f)
        arcTo(2.2f, 2.2f, 0f, true, true, 9f, 4.8f)
        moveTo(15f, 14.8f); arcTo(2.2f, 2.2f, 0f, true, true, 15f, 19.2f)
        arcTo(2.2f, 2.2f, 0f, true, true, 15f, 14.8f)
    }
    val Search = strokeIcon("Search") {
        moveTo(11f, 4.5f); arcTo(6.5f, 6.5f, 0f, true, true, 11f, 17.5f)
        arcTo(6.5f, 6.5f, 0f, true, true, 11f, 4.5f)
        moveTo(16f, 16f); lineTo(20f, 20f)
    }
    val Close = strokeIcon("Close") {
        moveTo(6f, 6f); lineTo(18f, 18f)
        moveTo(18f, 6f); lineTo(6f, 18f)
    }
    val Refresh = strokeIcon("Refresh") {
        moveTo(20f, 12f); arcTo(8f, 8f, 0f, true, true, 4f, 12f)
        arcTo(8f, 8f, 0f, true, true, 20f, 12f)
        moveTo(20f, 12f); lineTo(16f, 8f)
        moveTo(20f, 12f); lineTo(16f, 16f)
    }
    val Star = strokeIcon("Star") {
        moveTo(12f, 3.5f); lineTo(14.7f, 9.1f); lineTo(20.8f, 9.9f)
        lineTo(16.4f, 14.1f); lineTo(17.5f, 20.1f); lineTo(12f, 17.2f)
        lineTo(6.5f, 20.1f); lineTo(7.6f, 14.1f); lineTo(3.2f, 9.9f)
        lineTo(9.3f, 9.1f); close()
    }
    val Play = strokeIcon("Play") {
        moveTo(8f, 5f); lineTo(19f, 12f); lineTo(8f, 19f); close()
    }
}

/** 内容卡片：浅色底上用白卡片 + 淡边框分层。 */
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
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            if (highlighted) MediaHubColors.Accent.copy(alpha = 0.35f)
            else MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Column(Modifier.padding(Space.md), content = content)
    }
}

/**
 * 分区标题：左侧一条竖线 + 标题 + 可选的右侧计数/动作。
 *
 * 竖线保留，但**不再是强调色**：强调色一屏只给 3 处预算（选中项、主按钮、进度），
 * 分区标题每屏都出现，用橙红会把整屏染红。竖线改用正文色，只做「这是新的一段」的锚点。
 *
 * `onTrailingClick` 让「查看全部 ›」这类动作住进标题行右侧，而不是在标题下面
 * 再占一行左对齐的 TextButton —— 那会让每个分区都多出一段无意义的留白。
 */
@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: String? = null,
    onTrailingClick: (() -> Unit)? = null,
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
                .background(MediaHubColors.TextPrimary),
        )
        Spacer(Modifier.width(Space.sm))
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
                color = if (onTrailingClick != null) MediaHubColors.TextSecondary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = if (onTrailingClick != null) {
                    Modifier
                        .clip(RoundedCornerShape(Space.xs))
                        .clickable(onClick = onTrailingClick)
                        .padding(horizontal = Space.xs, vertical = 2.dp)
                } else {
                    Modifier
                },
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
        // 「加载中」这类提示也用中性色：状态行每屏都可能出现，不能占用强调色预算。
        StatusTone.Neutral -> MaterialTheme.colorScheme.onSurfaceVariant
        StatusTone.Accent -> MediaHubColors.TextSecondary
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
 * 海报占位色：按片名散列到固定 6 色。
 *
 * 占位不能是中性灰——灰底白字在浅色页面上几乎看不见，用户会以为「加载失败」。
 * 彩色占位 + 片名首字能让人一眼认出这是哪部片。PosterCard 和首页的续播卡片共用这一套。
 */
fun posterFallbackColor(title: String): Color {
    val palette = listOf(
        Color(0xFFC9455E), Color(0xFF2B6CA3), Color(0xFFC98A2E),
        Color(0xFF3F9C86), Color(0xFF7A55B5), Color(0xFFB0503C),
    )
    val hash = title.hashCode().let { if (it == Int.MIN_VALUE) 0 else it }
    return palette[(hash % palette.size + palette.size) % palette.size]
}

/**
 * 小标签（分类、分组、线路类型）。
 *
 * 默认中性灰：标签常常一行出现四五个，用强调色会直接盖过片名本身。
 * 只有「当前/启用」这种真正的状态才由调用方显式传 Accent。
 * `containerColor` 给压在图片上的标签用：默认的同色 12% 底在照片上会消失。
 */
@Composable
fun Tag(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = MediaHubColors.TextSecondary,
    containerColor: Color = color.copy(alpha = 0.12f),
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(containerColor)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/** 页面底部的操作条容器：等宽两列，按钮之间留 12dp。 */
@Composable
fun ActionRow(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Space.md),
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
            .padding(vertical = Space.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (action != null) {
            Spacer(Modifier.height(Space.md))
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

/**
 * 主按钮：页面唯一的主操作，一屏只应该出现一个。
 *
 * 页面里禁止直接写 Material `Button`——它默认是紫红实心 + 4dp 圆角，和本项目的
 * 胶囊形、橙红强调色都对不上。按钮只从这里出。
 */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    androidx.compose.material3.Button(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
            containerColor = MediaHubColors.Accent,
            contentColor = MediaHubColors.OnAccent,
        ),
        elevation = androidx.compose.material3.ButtonDefaults.buttonElevation(
            defaultElevation = 0.dp,
            pressedElevation = 0.dp,
        ),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            horizontal = Space.lg,
            vertical = Space.sm,
        ),
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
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
enum class AppTab(val label: String, val icon: ImageVector) {
    HOME("首页", MediaHubIcons.Home),
    // 这一页是直播电视，菜单名直接叫「电视TV」：
    // 「直播」容易被理解成「正在直播的内容」，和点播页里的直播分类混在一起
    LIVE("电视TV", MediaHubIcons.Tv),
    VOD("点播", MediaHubIcons.Grid),
    SETTINGS("设置", MediaHubIcons.Sliders),
}

/**
 * 常驻底部四 Tab。
 *
 * 放在 Scaffold 的 bottomBar 里，由各 Activity 传入当前页与跳转回调。
 * 手势区避让：MI 6 gesture 区从 y≈1800 起，bottomBar 自带 navigationBarsPadding，
 * 原型里四 Tab 是常驻的，真机上必须保证第四项「设置」能点到。
 *
 * 底栏用「白底 + 顶部 1dp 描边」而不是 8dp 阴影：浅色页面上大阴影会在内容滚动时
 * 拖出一片脏灰，描边更干净，也让底栏和卡片是同一套分层语言。
 */
@Composable
fun AppBottomBar(
    current: AppTab,
    onSelect: (AppTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    androidx.compose.material3.Surface(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding(),
        color = MediaHubColors.Surface,
        shadowElevation = 0.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, MediaHubColors.Outline),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(vertical = Space.sm),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppTab.entries.forEach { tab ->
                val active = tab == current
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(Space.sm))
                        .clickable { onSelect(tab) }
                        .padding(vertical = Space.xs),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = tab.icon,
                        contentDescription = tab.label,
                        tint = if (active) MediaHubColors.Accent else MediaHubColors.TextTertiary,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(Modifier.height(Space.xs))
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.labelSmall,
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
        horizontalArrangement = Arrangement.spacedBy(Space.lg),
    ) {
        itemsIndexed(items) { index, label ->
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .clip(RoundedCornerShape(Space.xs))
                    .clickable { onSelect(index) }
                    .padding(vertical = Space.xs),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (index == selectedIndex) MediaHubColors.Accent
                    else MediaHubColors.TextSecondary,
                    // 选中用 SemiBold 而不是 Bold：中文 Bold 会糊成一团，
                    // 层级交给「颜色 + 字重」两档就够
                    fontWeight = if (index == selectedIndex) androidx.compose.ui.text.font.FontWeight.SemiBold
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

/**
 * 顶部搜索条（全项目唯一的搜索框）。
 *
 * 首页以前另写了一套 Material `OutlinedTextField` + `Button`：Material 默认描边偏粗、
 * 按钮是实心紫红，和直播页这个胶囊条放在一起像两个 App。现在首页也走这里。
 *
 * `onSubmit` 绑定输入法「搜索」键：搜索是要等网络请求的动作，不能做成逐字触发，
 * 否则每敲一个字就打一次源站请求。
 *
 * 点击热区覆盖整个胶囊：`BasicTextField` 不设 `fillMaxWidth` 时，空输入下它的
 * 可点区域只有光标那一小段，点 hint 文字或左侧放大镜都没反应 —— 表现就是
 * 「搜索框有时候点了没反应」。
 */
@Composable
fun SearchInputBar(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    hint: String = "搜索",
    loading: Boolean = false,
    onSubmit: (() -> Unit)? = null,
) {
    val focusRequester = androidx.compose.runtime.remember { androidx.compose.ui.focus.FocusRequester() }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(999.dp))
            .background(MediaHubColors.Surface)
            .border(1.dp, MediaHubColors.Outline, RoundedCornerShape(999.dp))
            // 整条可点：不管点在图标、留白还是 hint 上，都把焦点交给输入框并拉起键盘
            .clickable(
                interactionSource = androidx.compose.runtime.remember {
                    androidx.compose.foundation.interaction.MutableInteractionSource()
                },
                indication = null,
            ) {
                focusRequester.requestFocus()
                keyboard?.show()
            }
            .padding(horizontal = Space.lg, vertical = Space.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = MediaHubIcons.Search,
            contentDescription = null,
            tint = MediaHubColors.TextTertiary,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(Space.sm))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MediaHubColors.TextTertiary,
                    maxLines = 1,
                )
            }
            androidx.compose.foundation.text.BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    // 先收起键盘：搜索要等几秒，键盘占着下半屏会把转圈和结果都挡住
                    keyboard?.hide()
                    onSubmit?.invoke()
                }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester),
            )
        }
        if (loading) {
            Spacer(Modifier.width(Space.sm))
            // 搜索是在等一次网络往返；没有这个转圈，用户点完「搜索」看到界面
            // 一动不动，只会以为没点上，然后连点好几次把请求叠在一起。
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = MediaHubColors.Accent,
            )
        } else if (value.isNotEmpty()) {
            Spacer(Modifier.width(Space.sm))
            Icon(
                imageVector = MediaHubIcons.Close,
                contentDescription = "清空",
                tint = MediaHubColors.TextTertiary,
                modifier = Modifier
                    .size(18.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .clickable { onValueChange("") },
            )
        }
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
    val fallback = posterFallbackColor(title)
    Box(
        modifier = modifier
            // 固定 3:4：光给宽度的话，高度由图片自身比例决定，横图就矮一截、
            // 底部留白，同一行里一眼就能看出大小不一。
            .aspectRatio(3f / 4f)
            .clip(RoundedCornerShape(7.dp))
            .background(fallback)
            .clickable(onClick = onClick),
    ) {
        // 首字兜底垫在图片下面：没 URL 时它是唯一内容，有 URL 但被防盗链挡掉、
        // 或者还没加载完时，用户看到的也是首字，而不是一块没有信息量的纯色块。
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = title.take(1),
                style = MaterialTheme.typography.headlineMedium,
                color = Color.White.copy(alpha = 0.82f),
            )
        }
        if (pic.isNotBlank()) {
            PosterImage(
                url = pic,
                contentDescription = title,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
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
        Spacer(Modifier.height(Space.md))
        androidx.compose.foundation.lazy.LazyRow(
            horizontalArrangement = Arrangement.spacedBy(Space.md),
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
