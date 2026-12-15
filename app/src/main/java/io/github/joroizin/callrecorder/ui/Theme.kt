package io.github.joroizin.callrecorder.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.joroizin.callrecorder.R

// The app has one fixed look instead of taking its colours from the wallpaper: navy text, a
// single cobalt accent, and white cards on a cool grey ground. The dark theme keeps the navy.

/** Colours the design needs that Material's colour roles have no name for. */
@Immutable
data class AppColors(
    /** Section labels, values and links: the accent, dark enough for small text. */
    val accentText: Color,
    /** A card or a group of rows. */
    val card: Color,
    /** The open recording inside a card. */
    val cardOpen: Color,
    /** The trough of a segmented choice, and blocks inside a card. */
    val well: Color,
    /** The unplayed part of the player's track. */
    val trackRest: Color,
    /** The "recording now" banner. */
    val live: Color,
    val onLive: Color,
    val onLiveQuiet: Color,
    val liveDot: Color,
    /** The banner's Stop button is [onLive] with this on it. */
    val liveInk: Color,
)

private val LightAppColors = AppColors(
    accentText = Color(0xFF2447C4),
    card = Color(0xFFFFFFFF),
    cardOpen = Color(0xFFEEF2FF),
    well = Color(0xFFEEF1F7),
    trackRest = Color(0xFFC9D4F8),
    live = Color(0xFF16203A),
    onLive = Color(0xFFFFFFFF),
    onLiveQuiet = Color(0xFFC3CCE2),
    liveDot = Color(0xFFFF6B57),
    liveInk = Color(0xFF16203A),
)

private val DarkAppColors = AppColors(
    accentText = Color(0xFFA9BBFF),
    card = Color(0xFF182036),
    cardOpen = Color(0xFF1F2B4D),
    well = Color(0xFF263050),
    trackRest = Color(0xFF3A4878),
    live = Color(0xFF2F5BEA),
    onLive = Color(0xFFFFFFFF),
    onLiveQuiet = Color(0xFFDCE3FF),
    liveDot = Color(0xFFFFB3A6),
    liveInk = Color(0xFF16203A),
)

private val LightScheme = lightColorScheme(
    primary = Color(0xFF2F5BEA),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE4EAFD),
    onPrimaryContainer = Color(0xFF2447C4),
    inversePrimary = Color(0xFFB4C5FF),
    secondary = Color(0xFF55607A),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE4EAFD),
    onSecondaryContainer = Color(0xFF2447C4),
    tertiary = Color(0xFF8A5300),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFE8C7),
    onTertiaryContainer = Color(0xFF5C3700),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFDECE8),
    onErrorContainer = Color(0xFF7A1A12),
    background = Color(0xFFF5F7FB),
    onBackground = Color(0xFF16203A),
    surface = Color(0xFFF5F7FB),
    onSurface = Color(0xFF16203A),
    surfaceVariant = Color(0xFFE6EAF3),
    onSurfaceVariant = Color(0xFF55607A),
    surfaceTint = Color(0xFF2F5BEA),
    inverseSurface = Color(0xFF16203A),
    inverseOnSurface = Color(0xFFF5F7FB),
    outline = Color(0xFF6B7690),
    outlineVariant = Color(0xFFD3D9E6),
    surfaceDim = Color(0xFFDDE2EC),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF0F3F9),
    surfaceContainer = Color(0xFFEEF1F7),
    // Dialogs sit on this one.
    surfaceContainerHigh = Color(0xFFFFFFFF),
    surfaceContainerHighest = Color(0xFFE1E6F0),
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFF9DB2FF),
    onPrimary = Color(0xFF0C1A52),
    primaryContainer = Color(0xFF25336B),
    onPrimaryContainer = Color(0xFFC9D4FF),
    inversePrimary = Color(0xFF2F5BEA),
    secondary = Color(0xFFA8B2CB),
    onSecondary = Color(0xFF10182B),
    secondaryContainer = Color(0xFF25336B),
    onSecondaryContainer = Color(0xFFC9D4FF),
    tertiary = Color(0xFFF0B866),
    onTertiary = Color(0xFF3D2500),
    tertiaryContainer = Color(0xFF5C3700),
    onTertiaryContainer = Color(0xFFFFE8C7),
    error = Color(0xFFFF8A7A),
    onError = Color(0xFF4A0D08),
    errorContainer = Color(0xFF5C1A14),
    onErrorContainer = Color(0xFFFFD9D2),
    background = Color(0xFF0E1422),
    onBackground = Color(0xFFE6EAF5),
    surface = Color(0xFF0E1422),
    onSurface = Color(0xFFE6EAF5),
    surfaceVariant = Color(0xFF263050),
    onSurfaceVariant = Color(0xFFA8B2CB),
    surfaceTint = Color(0xFF9DB2FF),
    inverseSurface = Color(0xFFE6EAF5),
    inverseOnSurface = Color(0xFF16203A),
    outline = Color(0xFF8792AC),
    outlineVariant = Color(0xFF2C3650),
    surfaceDim = Color(0xFF0E1422),
    surfaceBright = Color(0xFF2A3554),
    surfaceContainerLowest = Color(0xFF0A0F1A),
    surfaceContainerLow = Color(0xFF141B2D),
    surfaceContainer = Color(0xFF182036),
    surfaceContainerHigh = Color(0xFF1E2740),
    surfaceContainerHighest = Color(0xFF2A3554),
)

// Figtree is bundled as one variable font file, so the app never needs the network to fetch
// fonts with. Each entry below asks that file for one weight. Licence: third_party/figtree/OFL.txt.
private fun figtree(weight: FontWeight) = Font(
    R.font.figtree,
    weight,
    // Only the weight axis: the file has no italic axis, and asking for one makes Android ignore
    // the whole request and draw the file's default, Light.
    variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)),
)

private val Figtree = FontFamily(
    figtree(FontWeight.Normal),
    figtree(FontWeight.Medium),
    figtree(FontWeight.SemiBold),
    figtree(FontWeight.Bold),
)

private fun style(size: Int, line: Int, weight: FontWeight) = TextStyle(
    fontFamily = Figtree,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = line.sp,
)

private val AppTypography = Typography().let { base ->
    Typography(
        displayLarge = base.displayLarge.copy(fontFamily = Figtree),
        displayMedium = base.displayMedium.copy(fontFamily = Figtree),
        displaySmall = base.displaySmall.copy(fontFamily = Figtree),
        headlineLarge = base.headlineLarge.copy(fontFamily = Figtree, fontWeight = FontWeight.Bold),
        headlineMedium = style(26, 32, FontWeight.Bold).copy(letterSpacing = (-0.26).sp),
        headlineSmall = style(22, 28, FontWeight.Bold),
        titleLarge = style(22, 28, FontWeight.Bold).copy(letterSpacing = (-0.22).sp),
        titleMedium = style(16, 22, FontWeight.SemiBold),
        titleSmall = style(14, 20, FontWeight.SemiBold),
        bodyLarge = style(16, 22, FontWeight.Normal),
        bodyMedium = style(14, 20, FontWeight.Normal),
        bodySmall = style(13, 18, FontWeight.Normal),
        labelLarge = style(14, 20, FontWeight.SemiBold),
        labelMedium = style(13, 18, FontWeight.SemiBold),
        labelSmall = style(12, 16, FontWeight.SemiBold),
    )
}

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

private val LocalAppColors = staticCompositionLocalOf { LightAppColors }

/** The design's own colours, next to [MaterialTheme.colorScheme]. */
val appColors: AppColors
    @Composable get() = LocalAppColors.current

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    CompositionLocalProvider(LocalAppColors provides if (dark) DarkAppColors else LightAppColors) {
        MaterialTheme(
            colorScheme = if (dark) DarkScheme else LightScheme,
            typography = AppTypography,
            shapes = AppShapes,
            content = content,
        )
    }
}
