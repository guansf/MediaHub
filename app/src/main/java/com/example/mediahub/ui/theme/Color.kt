package com.example.mediahub.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * 影视仓式浅色配色。
 *
 * 上一版是深色影院风（近黑 + 琥珀），用户看过原型后改为对标影视仓：
 * 浅灰底 + 橙红强调（#FF5C38）。浅色方案里层级靠「白卡片 + 淡边框 + 轻阴影」，
 * 不靠亮度差——深色那套 surfaceContainer 阶梯在浅色下会糊成一片。
 *
 * 橙红只给三类元素：选中 Tab、主按钮、当前状态。片名和正文保持深色，
 * 避免整屏泛红；海报本身色彩丰富，周围的 UI 必须克制。
 */
object MediaHubColors {
    // ── 背景与表面 ──
    val Background = Color(0xFFF5F6F8)
    val Surface = Color(0xFFFFFFFF)
    val SurfaceElevated = Color(0xFFFFFFFF)
    val SurfaceMuted = Color(0xFFF0F2F6)
    val Outline = Color(0xFFE8EBF0)
    val OutlineStrong = Color(0xFFD8DDE6)

    // ── 文字 ──
    val TextPrimary = Color(0xFF1B1F2A)
    val TextSecondary = Color(0xFF6B7488)
    val TextTertiary = Color(0xFF9AA3B4)

    // ── 强调色（橙红）：选中 / 主操作 / 当前 ──
    val Accent = Color(0xFFFF5C38)
    val AccentPressed = Color(0xFFE64A29)
    val AccentContainer = Color(0xFFFFEDE8)
    val OnAccent = Color(0xFFFFFFFF)

    /**
     * 次级色：中性灰蓝。
     *
     * 以前 secondary/tertiary 和 primary 一样都是橙红，结果所有 Material 组件
     * （Tag、分割线、图标、Checkbox…）默认都泛红，一屏里强调色能有七八处。
     * 次级色必须是中性的，强调色才有「强调」的意义。
     */
    val Secondary = Color(0xFF5B6B8C)

    // ── 播放器（详情页内的深色区域，独立于全局浅色主题）──
    val PlayerBackground = Color(0xFF1B1533)
    val PlayerText = Color(0xFFEAE6F5)

    // ── 语义色 ──
    val Error = Color(0xFFD93025)
    val ErrorContainer = Color(0xFFFDECEA)
    val Success = Color(0xFF2E9E6B)
    val SuccessContainer = Color(0xFFE8F6EF)
}
