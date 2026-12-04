package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val TabFaceDarkColorScheme =
    darkColorScheme(
        primary = TabFaceBlue,
        onPrimary = Color.White,
        primaryContainer = Color(0xFF133A73),
        onPrimaryContainer = TabFaceTextPrimary,
        secondary = TabFaceBlueLight,
        onSecondary = Color(0xFF0A192F),
        background = TabFaceBg,
        onBackground = TabFaceTextPrimary,
        surface = TabFaceSurface,
        onSurface = TabFaceTextPrimary,
        surfaceVariant = TabFaceSurfaceVariant,
        onSurfaceVariant = TabFaceTextSecondary,
        outline = TabFaceOutline,
        error = TabFaceError,
        onError = Color(0xFF2B0A0A),
    )

@Composable
fun MyApplicationTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = TabFaceDarkColorScheme,
        typography = Typography,
        content = content,
    )
}
