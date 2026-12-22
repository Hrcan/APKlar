package com.hrcan.downloader.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val HrcanDarkColors = darkColorScheme(
    primary = Color(0xFF10B981),
    onPrimary = Color(0xFF04261B),
    primaryContainer = Color(0xFF0D3D2E),
    onPrimaryContainer = Color(0xFFA7F3D0),
    secondary = Color(0xFF38BDF8),
    onSecondary = Color(0xFF052436),
    secondaryContainer = Color(0xFF142F42),
    onSecondaryContainer = Color(0xFFBAE6FD),
    background = Color(0xFF0B1117),
    onBackground = Color(0xFFF1F5F9),
    surface = Color(0xFF0B1117),
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = Color(0xFF151E28),
    onSurfaceVariant = Color(0xFF94A3B8),
    surfaceContainer = Color(0xFF131B24),
    surfaceContainerHigh = Color(0xFF1A2430),
    outline = Color(0xFF2B394A),
    error = Color(0xFFF87171),
    onError = Color(0xFF3B0A0A)
)

private val HrcanLightColors = lightColorScheme(
    primary = Color(0xFF059669),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD1FAE5),
    onPrimaryContainer = Color(0xFF064E3B),
    secondary = Color(0xFF0284C7),
    onSecondary = Color.White,
    background = Color(0xFFF8FAFC),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFF8FAFC),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE2E8F0),
    onSurfaceVariant = Color(0xFF475569),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFF1F5F9),
    outline = Color(0xFFCBD5E1)
)

@Composable
fun HrcanTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> HrcanDarkColors
        else -> HrcanLightColors
    }

    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}
