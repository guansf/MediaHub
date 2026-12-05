package com.example.mediahub.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

/**
 * 圆角阶梯。影视类卡片（海报、片名）用 14dp 的大圆角更「像内容」，
 * 按钮和胶囊用满圆角 —— 与卡片拉开差异，按钮才不会被误认成小卡片。
 */
val MediaHubShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/**
 * 深色影院风配色方案。
 *
 * `surfaceContainer*` 这几档 Material3 的「容器色」是深色模式层级的主力：
 * 卡片、底部栏、弹层各取一档，靠亮度而不是阴影分层。Material3 默认的
 * `darkColorScheme()` 这几档偏紫灰（从默认 primary 紫色派生），所以全部显式指定。
 */
private val MediaHubDarkScheme = darkColorScheme(
    primary = MediaHubColors.Accent,
    onPrimary = MediaHubColors.OnAccent,
    primaryContainer = MediaHubColors.AccentContainer,
    onPrimaryContainer = MediaHubColors.Accent,

    secondary = MediaHubColors.Cyan,
    onSecondary = MediaHubColors.OnAccent,
    secondaryContainer = MediaHubColors.CyanContainer,
    onSecondaryContainer = MediaHubColors.Cyan,

    tertiary = MediaHubColors.Cyan,
    onTertiary = MediaHubColors.OnAccent,

    background = MediaHubColors.Background,
    onBackground = MediaHubColors.TextPrimary,

    surface = MediaHubColors.Surface,
    onSurface = MediaHubColors.TextPrimary,
    surfaceVariant = MediaHubColors.SurfaceElevated,
    onSurfaceVariant = MediaHubColors.TextSecondary,
    surfaceContainerLowest = MediaHubColors.Background,
    surfaceContainerLow = MediaHubColors.Surface,
    surfaceContainer = MediaHubColors.SurfaceElevated,
    surfaceContainerHigh = MediaHubColors.SurfaceHighest,
    surfaceContainerHighest = MediaHubColors.SurfaceHighest,

    error = MediaHubColors.Error,
    onError = MediaHubColors.OnAccent,
    errorContainer = MediaHubColors.ErrorContainer,
    onErrorContainer = MediaHubColors.Error,

    outline = MediaHubColors.OutlineStrong,
    outlineVariant = MediaHubColors.Outline,
)

/**
 * 全 App 唯一的主题入口。
 *
 * 之前三个 Activity 各自 `MaterialTheme { }` 直接用默认紫色浅色方案，
 * 页面看着像没做完的 demo。改成统一走这里，配色/字体/圆角只有一份。
 *
 * 刻意不做「跟随系统深浅色」：浅色版要另配一套等价层级色才不显脏，
 * 而影视 App 夜里使用场景多，先把深色这一套做扎实。
 */
@Composable
fun MediaHubTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MediaHubDarkScheme,
        typography = MediaHubTypography,
        shapes = MediaHubShapes,
        content = content,
    )
}
