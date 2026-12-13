package com.guenmaru.monolithagent.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.guenmaru.monolithagent.data.AppThemeMode

@Immutable
data class MonolithPalette(
    val bg: Color,
    val surface: Color,
    val card: Color,
    val userBubble: Color,
    val border: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val accentPrimary: Color,
    val accentSecondary: Color,
    val accentWarn: Color,
    val accentDanger: Color,
    val chipSelectedBg: Color,
    val voiceBarBg: Color,
    val buttonSurface: Color
)

val TerminalBlackPalette = MonolithPalette(
    bg = Color(0xFF000000),
    surface = Color(0xFF0A0B0D),
    card = Color(0xFF111317),
    userBubble = Color(0xFF14181F),
    border = Color(0xFF22262E),
    textPrimary = Color(0xFFF3F4F6),
    textSecondary = Color(0xFF8B949E),
    accentPrimary = Color(0xFF58A6FF),
    accentSecondary = Color(0xFF3FB950),
    accentWarn = Color(0xFFD29922),
    accentDanger = Color(0xFFF85149),
    chipSelectedBg = Color(0xFF161B22),
    voiceBarBg = Color(0xFF081A10),
    buttonSurface = Color(0xFF161B22)
)

val ObsidianNavyPalette = MonolithPalette(
    bg = Color(0xFF0B0E14),
    surface = Color(0xFF141A24),
    card = Color(0xFF101928),
    userBubble = Color(0xFF1A2940),
    border = Color(0xFF283244),
    textPrimary = Color(0xFFF1F5F9),
    textSecondary = Color(0xFF94A3B8),
    accentPrimary = Color(0xFF38BDF8),
    accentSecondary = Color(0xFF2DD4BF),
    accentWarn = Color(0xFFFBBF24),
    accentDanger = Color(0xFFF87171),
    chipSelectedBg = Color(0xFF1A2940),
    voiceBarBg = Color(0xFF0F242A),
    buttonSurface = Color(0xFF1E293B)
)

fun paletteFor(mode: AppThemeMode): MonolithPalette = when (mode) {
    AppThemeMode.TERMINAL_BLACK -> TerminalBlackPalette
    AppThemeMode.OBSIDIAN_NAVY -> ObsidianNavyPalette
}

val LocalMonolithColors = staticCompositionLocalOf { TerminalBlackPalette }
