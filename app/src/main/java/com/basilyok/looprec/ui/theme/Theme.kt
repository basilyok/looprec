package com.basilyok.looprec.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val EmeraldMint = Color(0xFF3EE6A8)
private val EmeraldDark = Color(0xFF006C4A)
private val EmeraldContainerDark = Color(0xFF0E3B2B)
private val AmberAccent = Color(0xFFFFB74D)

private val StandardDarkColorScheme = darkColorScheme(
    primary = EmeraldMint,
    onPrimary = Color(0xFF003824),
    primaryContainer = EmeraldContainerDark,
    onPrimaryContainer = Color(0xFFA7F7D3),
    secondary = Color(0xFF8CD5B5),
    onSecondary = Color(0xFF003825),
    secondaryContainer = Color(0xFF1A352A),
    onSecondaryContainer = Color(0xFFC6F0DC),
    tertiary = AmberAccent,
    background = Color(0xFF0E1311),
    onBackground = Color(0xFFE1E8E4),
    surface = Color(0xFF141B18),
    onSurface = Color(0xFFE1E8E4),
    surfaceVariant = Color(0xFF1E2823),
    onSurfaceVariant = Color(0xFFBBC9C1)
)

// Pure #000000 background turns off OLED pixels completely to minimize display power draw
private val OledPureBlackColorScheme = StandardDarkColorScheme.copy(
    background = Color(0xFF000000),
    surface = Color(0xFF080C0A),
    surfaceVariant = Color(0xFF121A16)
)

private val LightColorScheme = lightColorScheme(
    primary = EmeraldDark,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFB3F4D5),
    onPrimaryContainer = Color(0xFF002114),
    secondary = Color(0xFF3B6653),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFBDECD5),
    onSecondaryContainer = Color(0xFF002115),
    tertiary = Color(0xFF855300),
    background = Color(0xFFF6FBF7),
    onBackground = Color(0xFF171D1A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF171D1A),
    surfaceVariant = Color(0xFFDCE5DF),
    onSurfaceVariant = Color(0xFF404944)
)

@Composable
fun LoopRecTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    oledPureBlack: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        darkTheme && oledPureBlack -> OledPureBlackColorScheme
        darkTheme -> StandardDarkColorScheme
        else -> LightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}
