package com.pictag.app.ui.theme

import android.graphics.Typeface
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Google Antigravity Dark ("Atelier Obsidian"): deep cosmic slate + vibrant Google-spectral accents.
private val DarkColors = darkColorScheme(
    primary = Color(0xFF82B8FF),
    onPrimary = Color(0xFF032352),
    primaryContainer = Color(0xFF173569),
    onPrimaryContainer = Color(0xFFE3EEFF),
    secondary = Color(0xFFC2A8FF),
    onSecondary = Color(0xFF26135C),
    secondaryContainer = Color(0xFF2C2254),
    onSecondaryContainer = Color(0xFFEEE6FF),
    tertiary = Color(0xFF4CE8F5),
    onTertiary = Color(0xFF00363B),
    tertiaryContainer = Color(0xFF0D3E47),
    onTertiaryContainer = Color(0xFFC6FAFF),
    background = Color(0xFF090B11),
    onBackground = Color(0xFFF5F7FC),
    surface = Color(0xFF0E121B),
    onSurface = Color(0xFFF5F7FC),
    surfaceDim = Color(0xFF05070C),
    surfaceBright = Color(0xFF262F45),
    surfaceContainerLowest = Color(0xFF06080D),
    surfaceContainerLow = Color(0xFF131825),
    surfaceContainer = Color(0xFF1A2133),
    surfaceContainerHigh = Color(0xFF222B42),
    surfaceContainerHighest = Color(0xFF2B3550),
    surfaceVariant = Color(0xFF202942),
    onSurfaceVariant = Color(0xFFA5B1CA),
    outline = Color(0xFF5F6D8A),
    outlineVariant = Color(0xFF27314A),
    inverseSurface = Color(0xFFF5F7FC),
    inverseOnSurface = Color(0xFF0D1119),
    inversePrimary = Color(0xFF2962FF),
    surfaceTint = Color(0xFF82B8FF),
    error = Color(0xFFFF8594),
    onError = Color(0xFF5C0D17),
    errorContainer = Color(0xFF5A1621),
    onErrorContainer = Color(0xFFFFDADE),
    scrim = Color(0xFF000000),
)

// Google Antigravity Light ("Gallery Daylight"): crisp gallery-white canvas + luminous floating cards.
private val LightColors = lightColorScheme(
    primary = Color(0xFF2962FF),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCE7FF),
    onPrimaryContainer = Color(0xFF072366),
    secondary = Color(0xFF6744E8),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFECE6FF),
    onSecondaryContainer = Color(0xFF210D69),
    tertiary = Color(0xFF007D8F),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFCFF6FC),
    onTertiaryContainer = Color(0xFF002A31),
    background = Color(0xFFF7F6F2),
    onBackground = Color(0xFF0D111A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0D111A),
    surfaceDim = Color(0xFFE7E4DC),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFEFECE6),
    surfaceContainerHigh = Color(0xFFE6E2D9),
    surfaceContainerHighest = Color(0xFFDCD7CC),
    surfaceVariant = Color(0xFFEFECE6),
    onSurfaceVariant = Color(0xFF515A6E),
    outline = Color(0xFF8490A8),
    outlineVariant = Color(0xFFDDD8CE),
    inverseSurface = Color(0xFF0F131D),
    inverseOnSurface = Color(0xFFF7F9FD),
    inversePrimary = Color(0xFF82B8FF),
    surfaceTint = Color(0xFF2962FF),
    error = Color(0xFFD92938),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFE3E6),
    onErrorContainer = Color(0xFF4D0A11),
    scrim = Color(0xFF000000),
)

@Immutable
data class PicTagAccents(
    val line: Color,
    val lineAlt: Color,
    val glow: Color,
    val glass: Color,
    val favorite: Color,
    val divider: Color,
    val ctaContainer: Color,
    val ctaContent: Color,
    val particleBlue: Color,
    val particleViolet: Color,
    val particleCoral: Color,
    val particleCyan: Color,
    val particleAmber: Color,
)

private val LightAccents = PicTagAccents(
    line = Color(0xFF2962FF),
    lineAlt = Color(0xFF7C4DFF),
    glow = Color(0xFFDCE7FF),
    glass = Color(0xF0FFFFFF),
    favorite = Color(0xFFF43F5E),
    divider = Color(0xFFE0DCD3),
    ctaContainer = Color(0xFF0E121B),
    ctaContent = Color(0xFFFFFFFF),
    particleBlue = Color(0xFF3B82F6),
    particleViolet = Color(0xFF8B5CF6),
    particleCoral = Color(0xFFEF4444),
    particleCyan = Color(0xFF06B6D4),
    particleAmber = Color(0xFFF59E0B),
)

private val DarkAccents = PicTagAccents(
    line = Color(0xFF82B8FF),
    lineAlt = Color(0xFFB794FF),
    glow = Color(0xFF173568),
    glass = Color(0xEE111623),
    favorite = Color(0xFFFF6688),
    divider = Color(0xFF27314A),
    ctaContainer = Color(0xFFF5F8FF),
    ctaContent = Color(0xFF0A0D15),
    particleBlue = Color(0xFF60A5FA),
    particleViolet = Color(0xFFA78BFA),
    particleCoral = Color(0xFFFB7185),
    particleCyan = Color(0xFF22D3EE),
    particleAmber = Color(0xFFFBBF24),
)

val LocalPicTagAccents = compositionLocalOf { DarkAccents }

/**
 * Multi-Voice Artistic Typography Pairing:
 * 1. `DisplaySans`: Heavy geometric display face for sculptural headlines & hero numerals
 * 2. `EditorialSerif`: Literary serif (with italic voice) for curated gallery subtitles & epigraphs
 * 3. `PrecisionMono`: Tabular zero-slashed monospace for counters, kickers (`01 //`), byte sizes, and hashes
 * 4. `CondensedSans`: Crisp high-density capsule labels for tags & segmented pills
 */
object PicTagType {
    val DisplaySans: FontFamily = runCatching {
        FontFamily(Typeface.create("sans-serif-black", Typeface.NORMAL))
    }.getOrDefault(FontFamily.SansSerif)

    val MediumSans: FontFamily = runCatching {
        FontFamily(Typeface.create("sans-serif-medium", Typeface.NORMAL))
    }.getOrDefault(FontFamily.SansSerif)

    val CondensedSans: FontFamily = runCatching {
        FontFamily(Typeface.create("sans-serif-condensed", Typeface.NORMAL))
    }.getOrDefault(FontFamily.SansSerif)

    val EditorialSerif: FontFamily = FontFamily.Serif
    val PrecisionMono: FontFamily = FontFamily.Monospace

    val monoKicker = TextStyle(
        fontFamily = PrecisionMono,
        fontWeight = FontWeight.Bold,
        fontSize = 10.sp,
        lineHeight = 14.sp,
        letterSpacing = 1.4.sp,
        fontFeatureSettings = "tnum, zero",
    )

    val monoNumber = TextStyle(
        fontFamily = PrecisionMono,
        fontWeight = FontWeight.Bold,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.2.sp,
        fontFeatureSettings = "tnum, zero",
    )

    val editorialSubtitle = TextStyle(
        fontFamily = EditorialSerif,
        fontStyle = FontStyle.Italic,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.2.sp,
    )

    val condensedPill = TextStyle(
        fontFamily = CondensedSans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.25.sp,
    )
}

@Composable
fun spectralTextBrush(): Brush {
    val a = LocalPicTagAccents.current
    return Brush.linearGradient(
        listOf(a.particleBlue, a.particleViolet, a.particleCyan),
    )
}

private const val THEME_SWITCH_MS = 240

private fun lerpScheme(light: ColorScheme, dark: ColorScheme, t: Float): ColorScheme {
    if (t <= 0f) return light
    if (t >= 1f) return dark
    fun c(a: Color, b: Color) = lerp(a, b, t)
    return dark.copy(
        primary = c(light.primary, dark.primary),
        onPrimary = c(light.onPrimary, dark.onPrimary),
        primaryContainer = c(light.primaryContainer, dark.primaryContainer),
        onPrimaryContainer = c(light.onPrimaryContainer, dark.onPrimaryContainer),
        inversePrimary = c(light.inversePrimary, dark.inversePrimary),
        secondary = c(light.secondary, dark.secondary),
        onSecondary = c(light.onSecondary, dark.onSecondary),
        secondaryContainer = c(light.secondaryContainer, dark.secondaryContainer),
        onSecondaryContainer = c(light.onSecondaryContainer, dark.onSecondaryContainer),
        tertiary = c(light.tertiary, dark.tertiary),
        onTertiary = c(light.onTertiary, dark.onTertiary),
        tertiaryContainer = c(light.tertiaryContainer, dark.tertiaryContainer),
        onTertiaryContainer = c(light.onTertiaryContainer, dark.onTertiaryContainer),
        background = c(light.background, dark.background),
        onBackground = c(light.onBackground, dark.onBackground),
        surface = c(light.surface, dark.surface),
        onSurface = c(light.onSurface, dark.onSurface),
        surfaceVariant = c(light.surfaceVariant, dark.surfaceVariant),
        onSurfaceVariant = c(light.onSurfaceVariant, dark.onSurfaceVariant),
        surfaceTint = c(light.surfaceTint, dark.surfaceTint),
        inverseSurface = c(light.inverseSurface, dark.inverseSurface),
        inverseOnSurface = c(light.inverseOnSurface, dark.inverseOnSurface),
        error = c(light.error, dark.error),
        onError = c(light.onError, dark.onError),
        errorContainer = c(light.errorContainer, dark.errorContainer),
        onErrorContainer = c(light.onErrorContainer, dark.onErrorContainer),
        outline = c(light.outline, dark.outline),
        outlineVariant = c(light.outlineVariant, dark.outlineVariant),
        scrim = c(light.scrim, dark.scrim),
        surfaceBright = c(light.surfaceBright, dark.surfaceBright),
        surfaceDim = c(light.surfaceDim, dark.surfaceDim),
        surfaceContainer = c(light.surfaceContainer, dark.surfaceContainer),
        surfaceContainerHigh = c(light.surfaceContainerHigh, dark.surfaceContainerHigh),
        surfaceContainerHighest = c(light.surfaceContainerHighest, dark.surfaceContainerHighest),
        surfaceContainerLow = c(light.surfaceContainerLow, dark.surfaceContainerLow),
        surfaceContainerLowest = c(light.surfaceContainerLowest, dark.surfaceContainerLowest),
    )
}

private fun textStyle(
    family: FontFamily,
    size: Int,
    height: Int,
    weight: FontWeight = FontWeight.Normal,
    letterSpacingSp: Float = 0f,
) = TextStyle(
    fontFamily = family,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = height.sp,
    letterSpacing = letterSpacingSp.sp,
)

private val AppTypography = Typography(
    displayLarge = textStyle(PicTagType.DisplaySans, 46, 54, FontWeight.Black, -1.2f),
    displayMedium = textStyle(PicTagType.DisplaySans, 38, 46, FontWeight.ExtraBold, -0.9f),
    displaySmall = textStyle(PicTagType.DisplaySans, 31, 37, FontWeight.ExtraBold, -0.7f),
    headlineLarge = textStyle(PicTagType.DisplaySans, 28, 34, FontWeight.Bold, -0.6f),
    headlineMedium = textStyle(PicTagType.MediumSans, 24, 30, FontWeight.Bold, -0.45f),
    headlineSmall = textStyle(PicTagType.MediumSans, 21, 27, FontWeight.Bold, -0.3f),
    titleLarge = textStyle(PicTagType.MediumSans, 19, 25, FontWeight.Bold, -0.2f),
    titleMedium = textStyle(PicTagType.MediumSans, 16, 22, FontWeight.SemiBold, -0.05f),
    titleSmall = textStyle(PicTagType.MediumSans, 14, 20, FontWeight.SemiBold, 0f),
    bodyLarge = textStyle(FontFamily.SansSerif, 15, 23, FontWeight.Normal, 0.05f),
    bodyMedium = textStyle(FontFamily.SansSerif, 14, 20, FontWeight.Normal, 0.1f),
    bodySmall = textStyle(FontFamily.SansSerif, 12, 17, FontWeight.Normal, 0.15f),
    labelLarge = textStyle(PicTagType.MediumSans, 13, 18, FontWeight.SemiBold, 0.15f),
    labelMedium = textStyle(PicTagType.CondensedSans, 12, 16, FontWeight.Medium, 0.25f),
    labelSmall = textStyle(PicTagType.PrecisionMono, 11, 14, FontWeight.SemiBold, 0.3f),
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(PicTagTokens.radiusXs),
    small = RoundedCornerShape(PicTagTokens.radiusSmall),
    medium = RoundedCornerShape(PicTagTokens.radiusMedium),
    large = RoundedCornerShape(PicTagTokens.radiusLarge),
    extraLarge = RoundedCornerShape(32.dp),
)

@Composable
fun PicTagTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    val t by animateFloatAsState(
        targetValue = if (darkTheme) 1f else 0f,
        animationSpec = tween(THEME_SWITCH_MS, easing = FastOutSlowInEasing),
        label = "themeBlend",
    )
    val colorScheme = lerpScheme(LightColors, DarkColors, t)
    val accents = PicTagAccents(
        line = lerp(LightAccents.line, DarkAccents.line, t),
        lineAlt = lerp(LightAccents.lineAlt, DarkAccents.lineAlt, t),
        glow = lerp(LightAccents.glow, DarkAccents.glow, t),
        glass = lerp(LightAccents.glass, DarkAccents.glass, t),
        favorite = lerp(LightAccents.favorite, DarkAccents.favorite, t),
        divider = lerp(LightAccents.divider, DarkAccents.divider, t),
        ctaContainer = lerp(LightAccents.ctaContainer, DarkAccents.ctaContainer, t),
        ctaContent = lerp(LightAccents.ctaContent, DarkAccents.ctaContent, t),
        particleBlue = lerp(LightAccents.particleBlue, DarkAccents.particleBlue, t),
        particleViolet = lerp(LightAccents.particleViolet, DarkAccents.particleViolet, t),
        particleCoral = lerp(LightAccents.particleCoral, DarkAccents.particleCoral, t),
        particleCyan = lerp(LightAccents.particleCyan, DarkAccents.particleCyan, t),
        particleAmber = lerp(LightAccents.particleAmber, DarkAccents.particleAmber, t),
    )
    CompositionLocalProvider(LocalPicTagAccents provides accents) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AppTypography,
            shapes = AppShapes,
            content = content,
        )
    }
}
