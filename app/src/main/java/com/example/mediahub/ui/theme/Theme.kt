package com.example.mediahub.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

/**
 * 圆角阶梯：影视仓式卡片用 10dp 左右的中圆角（比深色版的 14dp 收一点），
 * 胶囊/Tab 用满圆角；海报卡片自身 7dp——海报要显得像一张图，而不是一个容器。
 */
val MediaHubShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(10.dp),
    large = RoundedCornerShape(14.dp),
    extraLarge = RoundedCornerShape(20.dp),
)

/**
 * 影视仓式浅色配色方案：
 * 白卡片浮在浅灰底上，靠极淡的边框和轻阴影分层。
 * Material3 默认 lightColorScheme 的 primary 是紫色，这里全部显式指定为橙红系。
 */
private val MediaHubLightScheme = lightColorScheme(
    primary = MediaHubColors.Accent,
    onPrimary = MediaHubColors.OnAccent,
    primaryContainer = MediaHubColors.AccentContainer,
    onPrimaryContainer = MediaHubColors.Accent,

    secondary = MediaHubColors.Secondary,
    onSecondary = MediaHubColors.OnAccent,
    secondaryContainer = MediaHubColors.SurfaceMuted,
    onSecondaryContainer = MediaHubColors.TextPrimary,

    tertiary = MediaHubColors.Secondary,
    onTertiary = MediaHubColors.OnAccent,

    background = MediaHubColors.Background,
    onBackground = MediaHubColors.TextPrimary,

    surface = MediaHubColors.Surface,
    onSurface = MediaHubColors.TextPrimary,
    surfaceVariant = MediaHubColors.SurfaceMuted,
    onSurfaceVariant = MediaHubColors.TextSecondary,
    surfaceContainerLowest = MediaHubColors.Surface,
    surfaceContainerLow = MediaHubColors.Background,
    surfaceContainer = MediaHubColors.Surface,
    surfaceContainerHigh = MediaHubColors.SurfaceMuted,
    surfaceContainerHighest = MediaHubColors.SurfaceMuted,

    error = MediaHubColors.Error,
    onError = MediaHubColors.OnAccent,
    errorContainer = MediaHubColors.ErrorContainer,
    onErrorContainer = MediaHubColors.Error,

    outline = MediaHubColors.OutlineStrong,
    outlineVariant = MediaHubColors.Outline,
)

/** 全 App 唯一主题入口：三个 Activity 都走这里。 */
@Composable
fun MediaHubTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MediaHubLightScheme,
        typography = MediaHubTypography,
        shapes = MediaHubShapes,
        content = content,
    )
}
