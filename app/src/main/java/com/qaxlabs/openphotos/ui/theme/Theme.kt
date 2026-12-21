package com.qaxlabs.openphotos.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

private val DarkColorScheme = darkColorScheme(
    primary = Signal,
    onPrimary = Color(0xFF062E6F),
    primaryContainer = Color(0xFF0842A0),
    onPrimaryContainer = Color(0xFFD3E3FD),
    secondary = Aurora,
    onSecondary = Color(0xFF0A3818),
    secondaryContainer = Color(0xFF0F5223),
    onSecondaryContainer = Color(0xFFC4EED0),
    background = Void,
    onBackground = Ink,
    surface = Void,
    onSurface = Ink,
    surfaceVariant = Panel,
    onSurfaceVariant = Mist,
    surfaceContainer = Panel,
    surfaceContainerHigh = SurfaceContainerHigh,
    error = Ember,
    onError = Color(0xFF601410),
    outline = Color(0xFF444746),
    outlineVariant = Color(0xFF2D2F31),
)

private val LightColorScheme = lightColorScheme(
    primary = SignalLight,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD3E3FD),
    onPrimaryContainer = Color(0xFF041E49),
    secondary = AuroraLight,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFC4EED0),
    onSecondaryContainer = Color(0xFF072711),
    background = Paper,
    onBackground = InkLight,
    surface = Paper,
    onSurface = InkLight,
    surfaceVariant = PanelLight,
    onSurfaceVariant = MistLight,
    surfaceContainer = PanelLight,
    surfaceContainerHigh = SurfaceContainerHighLight,
    error = EmberLight,
    onError = Color.White,
    outline = Color(0xFF747775),
    outlineVariant = Color(0xFFE0E2E0),
)

@Composable
fun OpenPhotosTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            window.statusBarColor = Color.Transparent.toArgb()
            window.navigationBarColor = Color.Transparent.toArgb()
            val insetsController = WindowCompat.getInsetsController(window, view)
            insetsController.isAppearanceLightStatusBars = !darkTheme
            insetsController.isAppearanceLightNavigationBars = !darkTheme
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content,
    )
}
