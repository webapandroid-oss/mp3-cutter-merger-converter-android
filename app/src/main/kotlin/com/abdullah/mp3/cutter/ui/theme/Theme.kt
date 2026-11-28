package com.abdullah.mp3.cutter.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

private val DarkColorScheme = darkColorScheme(
    primary = StudioCoral,
    onPrimary = Color.White,
    primaryContainer = StudioCoralContainerDark,
    onPrimaryContainer = StudioCoralLight,
    secondary = StudioTeal,
    onSecondary = Color(0xFF042225),
    secondaryContainer = StudioTealContainerDark,
    onSecondaryContainer = StudioTeal,
    tertiary = StudioAmber,
    onTertiary = Color(0xFF281800),
    tertiaryContainer = StudioAmberContainerDark,
    onTertiaryContainer = StudioAmber,
    background = StudioBgDark,
    onBackground = StudioTextPrimaryDark,
    surface = StudioSurfaceDark,
    onSurface = StudioTextPrimaryDark,
    surfaceVariant = StudioSurfaceContainerDark,
    onSurfaceVariant = StudioTextMutedDark,
    surfaceContainerLow = StudioSurfaceDark,
    surfaceContainer = StudioSurfaceContainerDark,
    surfaceContainerHigh = StudioSurfaceHighDark,
    outline = StudioOutlineDark,
    error = StudioErrorDark,
    onError = Color.White
)

private val LightColorScheme = lightColorScheme(
    primary = StudioCoralPrimaryLight,
    onPrimary = Color.White,
    primaryContainer = StudioCoralContainerLight,
    onPrimaryContainer = Color(0xFF3B0D00),
    secondary = StudioTealPrimaryLight,
    onSecondary = Color.White,
    secondaryContainer = StudioTealContainerLight,
    onSecondaryContainer = Color(0xFF002022),
    tertiary = StudioAmberPrimaryLight,
    onTertiary = Color.White,
    tertiaryContainer = StudioAmberContainerLight,
    onTertiaryContainer = Color(0xFF2C1600),
    background = StudioBgLight,
    onBackground = StudioTextPrimaryLight,
    surface = StudioSurfaceLight,
    onSurface = StudioTextPrimaryLight,
    surfaceVariant = StudioSurfaceContainerLight,
    onSurfaceVariant = StudioTextMutedLight,
    surfaceContainerLow = StudioSurfaceLight,
    surfaceContainer = StudioSurfaceContainerLight,
    surfaceContainerHigh = StudioSurfaceHighLight,
    outline = StudioOutlineLight,
    error = StudioErrorLight,
    onError = Color.White
)

val StudioShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(30.dp)
)

@Composable
fun Mp3CutterTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = StudioTypography,
        shapes = StudioShapes,
        content = content
    )
}
