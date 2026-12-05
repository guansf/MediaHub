package com.example.mediahub.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * 深色影院风配色。
 *
 * 底色压在近黑（不是纯黑）：纯黑 #000 上放卡片，卡片边界只能靠亮度差，久了眼睛累；
 * 留一点蓝灰底，卡片就能用「更亮一级」的表面色区分层级。
 *
 * 强调色用琥珀橙：影视 App 的「播放 / 正在看」天然适合暖色，和冷灰底对比度高，
 * 夜里不刺眼。青色只留给次级信息（分类、标签），不与主操作抢。
 */
object MediaHubColors {
    // ── 表面层级：越靠上层越亮，用亮度差代替阴影 ──
    val Background = Color(0xFF0D0F14)
    val Surface = Color(0xFF151821)
    val SurfaceElevated = Color(0xFF1C202B)
    val SurfaceHighest = Color(0xFF252A37)
    val Outline = Color(0xFF2C3242)
    val OutlineStrong = Color(0xFF3A4256)

    // ── 文字 ──
    val TextPrimary = Color(0xFFECEFF4)
    val TextSecondary = Color(0xFFA3ACBD)
    val TextTertiary = Color(0xFF6C7589)

    // ── 强调色（主操作 / 正在播放 / 选中）──
    val Accent = Color(0xFFFFA726)
    val AccentPressed = Color(0xFFF08C00)
    val AccentContainer = Color(0xFF3A2A12)
    val OnAccent = Color(0xFF1A1206)

    // ── 次级色（分类、标签、辅助信息）──
    val Cyan = Color(0xFF4DD0E1)
    val CyanContainer = Color(0xFF12323A)

    // ── 语义色 ──
    val Error = Color(0xFFFF6B6B)
    val ErrorContainer = Color(0xFF3A1719)
    val Success = Color(0xFF66BB6A)
    val SuccessContainer = Color(0xFF16301C)
}
