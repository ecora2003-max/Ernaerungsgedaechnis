package de.ernaehrung.demo.ui.c09.design

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Cream = Color(0xFFFAF7EF)
private val Porcelain = Color(0xFFFFFDF7)
private val Forest = Color(0xFF265344)
private val Sage = Color(0xFFDFEBDE)
private val Ink = Color(0xFF202921)
private val MutedInk = Color(0xFF49574C)
private val Sand = Color(0xFFF9E6C7)
private val Umber = Color(0xFF5C3C14)
private val Clay = Color(0xFFF9DED8)
private val Brick = Color(0xFF792A25)

private val NutritionColorScheme = lightColorScheme(
    primary = Forest,
    onPrimary = Color.White,
    primaryContainer = Sage,
    onPrimaryContainer = Color(0xFF193C30),
    secondary = Color(0xFF4D634F),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE7EEDC),
    onSecondaryContainer = Color(0xFF2C402D),
    tertiary = Color(0xFF785629),
    onTertiary = Color.White,
    tertiaryContainer = Sand,
    onTertiaryContainer = Umber,
    background = Cream,
    onBackground = Ink,
    surface = Porcelain,
    onSurface = Ink,
    surfaceVariant = Color(0xFFE8ECE3),
    onSurfaceVariant = MutedInk,
    surfaceTint = Forest,
    inverseSurface = Color(0xFF28382E),
    inverseOnSurface = Color(0xFFF0F5EA),
    inversePrimary = Color(0xFFA8D4BB),
    error = Color(0xFF923B34),
    onError = Color.White,
    errorContainer = Clay,
    onErrorContainer = Brick,
    outline = Color(0xFF6D7B6F),
    outlineVariant = Color(0xFFCFD8CC),
    scrim = Color(0xFF141B16),
    surfaceBright = Porcelain,
    surfaceDim = Color(0xFFE5E7DA),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF7F5EB),
    surfaceContainer = Color(0xFFF1F1E6),
    surfaceContainerHigh = Color(0xFFEBEDE2),
    surfaceContainerHighest = Color(0xFFE2E8DD),
)

private fun textStyle(
    size: TextUnit,
    lineHeight: TextUnit,
    weight: FontWeight,
    letterSpacing: TextUnit = 0.sp,
): TextStyle = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontSize = size,
    lineHeight = lineHeight,
    fontWeight = weight,
    letterSpacing = letterSpacing,
)

private val NutritionTypography = Typography(
    displayLarge = textStyle(48.sp, 54.sp, FontWeight.Bold, (-1.2).sp),
    displayMedium = textStyle(42.sp, 48.sp, FontWeight.Bold, (-1).sp),
    displaySmall = textStyle(36.sp, 42.sp, FontWeight.Bold, (-0.8).sp),
    headlineLarge = textStyle(32.sp, 38.sp, FontWeight.Bold, (-0.6).sp),
    headlineMedium = textStyle(26.sp, 32.sp, FontWeight.SemiBold, (-0.35).sp),
    headlineSmall = textStyle(22.sp, 28.sp, FontWeight.SemiBold, (-0.2).sp),
    titleLarge = textStyle(20.sp, 26.sp, FontWeight.SemiBold),
    titleMedium = textStyle(16.sp, 22.sp, FontWeight.SemiBold),
    titleSmall = textStyle(14.sp, 20.sp, FontWeight.SemiBold),
    bodyLarge = textStyle(16.sp, 24.sp, FontWeight.Normal),
    bodyMedium = textStyle(14.sp, 21.sp, FontWeight.Normal),
    bodySmall = textStyle(13.sp, 18.sp, FontWeight.Normal),
    labelLarge = textStyle(14.sp, 20.sp, FontWeight.SemiBold, 0.1.sp),
    labelMedium = textStyle(13.sp, 18.sp, FontWeight.SemiBold, 0.1.sp),
    labelSmall = textStyle(12.sp, 16.sp, FontWeight.SemiBold, 0.1.sp),
)

private val NutritionShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
internal fun C09Theme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = NutritionColorScheme,
        typography = NutritionTypography,
        shapes = NutritionShapes,
        content = content,
    )
}

enum class CardTone { Default, Highlight, Subtle, Warning }

enum class StatusTone { Neutral, Positive, Attention, Critical }

@androidx.compose.runtime.Immutable
internal data class ToneColors(val container: Color, val content: Color)

@Composable
internal fun StatusTone.colors(): ToneColors {
    val palette = MaterialTheme.colorScheme
    return when (this) {
        StatusTone.Neutral -> ToneColors(palette.surfaceVariant, palette.onSurfaceVariant)
        StatusTone.Positive -> ToneColors(palette.primaryContainer, palette.onPrimaryContainer)
        StatusTone.Attention -> ToneColors(palette.tertiaryContainer, palette.onTertiaryContainer)
        StatusTone.Critical -> ToneColors(palette.errorContainer, palette.onErrorContainer)
    }
}

@Composable
internal fun CardTone.colors(): ToneColors {
    val palette = MaterialTheme.colorScheme
    return when (this) {
        CardTone.Default -> ToneColors(palette.surface, palette.onSurface)
        CardTone.Highlight -> ToneColors(palette.primaryContainer, palette.onPrimaryContainer)
        CardTone.Subtle -> ToneColors(palette.surfaceContainer, palette.onSurface)
        CardTone.Warning -> ToneColors(palette.tertiaryContainer, palette.onTertiaryContainer)
    }
}
