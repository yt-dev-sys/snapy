package com.youssef.snap

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

private fun buildScheme(bg: Long, card: Long, primary: Long, secondary: Long): ColorScheme {
    val background = Color(bg)
    val cardColor = Color(card)
    val accent = Color(primary)
    val accent2 = Color(secondary)
    val darkText = Color(0xFF101010)
    val text = Color(0xFFECECEC)
    val textDim = Color(0xFFB8B8B8)
    return darkColorScheme(
        primary = accent,
        onPrimary = darkText,
        primaryContainer = lerp(cardColor, accent, 0.30f),
        onPrimaryContainer = Color.White,
        secondary = accent2,
        onSecondary = darkText,
        secondaryContainer = lerp(cardColor, accent2, 0.30f),
        onSecondaryContainer = Color.White,
        tertiary = accent2,
        onTertiary = darkText,
        background = background,
        onBackground = text,
        surface = background,
        onSurface = text,
        surfaceVariant = cardColor,
        onSurfaceVariant = textDim,
        surfaceContainerLowest = lerp(background, Color.Black, 0.3f),
        surfaceContainerLow = lerp(background, cardColor, 0.4f),
        surfaceContainer = lerp(background, cardColor, 0.7f),
        surfaceContainerHigh = cardColor,
        surfaceContainerHighest = lerp(cardColor, accent, 0.08f),
        outline = lerp(cardColor, Color.White, 0.35f),
        outlineVariant = lerp(cardColor, Color.White, 0.15f)
    )
}

enum class AppTheme(val label: String, val colors: ColorScheme) {
    ROSE_MAGENTA("Rose magenta", buildScheme(0xFF150A13, 0xFF2B1627, 0xFFFF5CA8, 0xFFE879F9)),
    OCEAN_NAVY("Ocean navy", buildScheme(0xFF0A1428, 0xFF15264A, 0xFF60A5FA, 0xFF93C5FD)),
    EMBER_ORANGE("Ember orange", buildScheme(0xFF140C07, 0xFF2B1B10, 0xFFFF8A3D, 0xFFFBBF24)),
    FOREST_EMERALD("Forest emerald", buildScheme(0xFF07130D, 0xFF11261B, 0xFF34D399, 0xFF86EFAC)),
    AMOLED_VIOLET("AMOLED violet", buildScheme(0xFF000000, 0xFF170F24, 0xFFA78BFA, 0xFFC4B5FD)),
    MIDNIGHT_CYAN("Midnight cyan", buildScheme(0xFF08111A, 0xFF12222F, 0xFF22D3EE, 0xFF5EEAD4));

    companion object {
        val DEFAULT = MIDNIGHT_CYAN
    }
}