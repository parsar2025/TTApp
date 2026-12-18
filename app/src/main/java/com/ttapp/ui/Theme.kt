package com.ttapp.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

enum class TTThemeId(
    val id: String,
    val label: String,
    val previewColor: Color,
    val notifAccentColor: Int,
    val notifChipBgColor: Int
) {
    CYAN(
        id = "CYAN",
        label = "Cyan",
        previewColor = Color(0xFF00D4E3),
        notifAccentColor = 0xFF22E4F2.toInt(),
        notifChipBgColor = 0xFF0E5A64.toInt()
    ),
    OCEAN(
        id = "OCEAN",
        label = "Ocean",
        previewColor = Color(0xFF339DFF),
        notifAccentColor = 0xFF54AEFF.toInt(),
        notifChipBgColor = 0xFF134B80.toInt()
    ),
    AMBER(
        id = "AMBER",
        label = "Amber",
        previewColor = Color(0xFFFF9B2E),
        notifAccentColor = 0xFFFFAF4D.toInt(),
        notifChipBgColor = 0xFF7D430B.toInt()
    ),
    VIOLET(
        id = "VIOLET",
        label = "Violet",
        previewColor = Color(0xFFA77BFF),
        notifAccentColor = 0xFFB892FF.toInt(),
        notifChipBgColor = 0xFF4B2B85.toInt()
    );

    companion object {
        fun fromId(raw: String?): TTThemeId =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) } ?: CYAN
    }
}

@Immutable
data class TTPalette(
    val background: Color,
    val surface: Color,
    val surfaceRaised: Color,
    val accent: Color,
    val deepAccent: Color,
    val accentSurface: Color,
    val onSurface: Color,
    val muted: Color,
    val border: Color,
    val paused: Color
) {
    val softWhite: Color get() = onSurface
    val subtleBorder: Color get() = border
}

object TTColors {
    val palette: TTPalette
        @Composable
        @ReadOnlyComposable
        get() = LocalTTPalette.current
}

private val CyanPalette = TTPalette(
    background = Color(0xFF0E1316),
    surface = Color(0xFF172025),
    surfaceRaised = Color(0xFF202C32),
    accent = Color(0xFF00D4E3),
    deepAccent = Color(0xFF0E4B54),
    accentSurface = Color(0xFF13333A),
    onSurface = Color(0xFFEAF2F4),
    muted = Color(0xFF93A5AE),
    border = Color(0xFF2B3A42),
    paused = Color(0xFFFFC266)
)

private val OceanPalette = TTPalette(
    background = Color(0xFF0B121B),
    surface = Color(0xFF131E2C),
    surfaceRaised = Color(0xFF1B2B3E),
    accent = Color(0xFF38A0FF),
    deepAccent = Color(0xFF113E6B),
    accentSurface = Color(0xFF132C47),
    onSurface = Color(0xFFEBF3FA),
    muted = Color(0xFF8FA7BF),
    border = Color(0xFF243950),
    paused = Color(0xFFFFC46B)
)

private val AmberPalette = TTPalette(
    background = Color(0xFF14110E),
    surface = Color(0xFF1F1A15),
    surfaceRaised = Color(0xFF2B241D),
    accent = Color(0xFFFF9B2E),
    deepAccent = Color(0xFF66390A),
    accentSurface = Color(0xFF342211),
    onSurface = Color(0xFFF7F0E8),
    muted = Color(0xFFB3A293),
    border = Color(0xFF3E3328),
    paused = Color(0xFFFFD166)
)

private val VioletPalette = TTPalette(
    background = Color(0xFF110F18),
    surface = Color(0xFF1B1726),
    surfaceRaised = Color(0xFF252035),
    accent = Color(0xFFA77BFF),
    deepAccent = Color(0xFF422773),
    accentSurface = Color(0xFF291D42),
    onSurface = Color(0xFFF2EEFA),
    muted = Color(0xFFA59BB8),
    border = Color(0xFF362E4C),
    paused = Color(0xFFFFC46B)
)

fun paletteFor(themeId: TTThemeId): TTPalette = when (themeId) {
    TTThemeId.CYAN -> CyanPalette
    TTThemeId.OCEAN -> OceanPalette
    TTThemeId.AMBER -> AmberPalette
    TTThemeId.VIOLET -> VioletPalette
}

val LocalTTPalette = staticCompositionLocalOf { CyanPalette }

// Theme-reactive composable color accessors so every screen updates smoothly on theme switch.
val Carbon: Color @Composable @ReadOnlyComposable get() = LocalTTPalette.current.background
val Graphite: Color @Composable @ReadOnlyComposable get() = LocalTTPalette.current.surface
val Raised: Color @Composable @ReadOnlyComposable get() = LocalTTPalette.current.surfaceRaised
val Cyan: Color @Composable @ReadOnlyComposable get() = LocalTTPalette.current.accent
val DeepTeal: Color @Composable @ReadOnlyComposable get() = LocalTTPalette.current.deepAccent
val TealSurface: Color @Composable @ReadOnlyComposable get() = LocalTTPalette.current.accentSurface
val SoftWhite: Color @Composable @ReadOnlyComposable get() = LocalTTPalette.current.onSurface
val Muted: Color @Composable @ReadOnlyComposable get() = LocalTTPalette.current.muted
val SubtleBorder: Color @Composable @ReadOnlyComposable get() = LocalTTPalette.current.border
val Amber: Color @Composable @ReadOnlyComposable get() = LocalTTPalette.current.paused

@Composable
fun TTTheme(
    themeId: TTThemeId = TTThemeId.CYAN,
    content: @Composable () -> Unit
) {
    val target = paletteFor(themeId)
    val animSpec = tween<Color>(durationMillis = 280)

    val bg by animateColorAsState(target.background, animSpec, label = "bg")
    val surface by animateColorAsState(target.surface, animSpec, label = "surface")
    val raised by animateColorAsState(target.surfaceRaised, animSpec, label = "raised")
    val accent by animateColorAsState(target.accent, animSpec, label = "accent")
    val deepAccent by animateColorAsState(target.deepAccent, animSpec, label = "deepAccent")
    val accentSurface by animateColorAsState(target.accentSurface, animSpec, label = "accentSurface")
    val onSurface by animateColorAsState(target.onSurface, animSpec, label = "onSurface")
    val muted by animateColorAsState(target.muted, animSpec, label = "muted")
    val border by animateColorAsState(target.border, animSpec, label = "border")
    val paused by animateColorAsState(target.paused, animSpec, label = "paused")

    val animatedPalette = TTPalette(
        background = bg,
        surface = surface,
        surfaceRaised = raised,
        accent = accent,
        deepAccent = deepAccent,
        accentSurface = accentSurface,
        onSurface = onSurface,
        muted = muted,
        border = border,
        paused = paused
    )

    val scheme = darkColorScheme(
        primary = accent,
        onPrimary = bg,
        primaryContainer = deepAccent,
        onPrimaryContainer = onSurface,
        secondary = accent,
        onSecondary = bg,
        secondaryContainer = accentSurface,
        onSecondaryContainer = accent,
        tertiary = paused,
        onTertiary = bg,
        background = bg,
        onBackground = onSurface,
        surface = surface,
        onSurface = onSurface,
        surfaceVariant = raised,
        onSurfaceVariant = muted,
        surfaceContainerLowest = bg,
        surfaceContainerLow = bg,
        surfaceContainer = surface,
        surfaceContainerHigh = raised,
        surfaceContainerHighest = raised,
        outline = border,
        outlineVariant = border,
        error = Color(0xFFFF7A85),
        onError = bg
    )

    CompositionLocalProvider(LocalTTPalette provides animatedPalette) {
        MaterialTheme(colorScheme = scheme, typography = Typography(), content = content)
    }
}
