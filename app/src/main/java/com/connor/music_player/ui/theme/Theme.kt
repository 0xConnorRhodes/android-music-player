package com.connor.music_player.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.connor.music_player.data.AppTheme

// AntennaPod-style palette, shared with the Podcasts app: blue accent on
// a cool light-gray surface (dark: #14171C background).
private val LightColors = lightColorScheme(
    primary = Color(0xFF1573D9),
    onPrimary = Color.White,
    secondary = Color(0xFF3B6A94),
    background = Color(0xFFF5F7FA),
    surface = Color(0xFFF5F7FA),
    surfaceContainerLow = Color(0xFFEFF2F7),
    surfaceContainer = Color(0xFFE9EDF3),
    surfaceContainerHigh = Color(0xFFE3E8EF)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF9CCBFF),
    onPrimary = Color(0xFF00325C),
    secondary = Color(0xFFA9CBE6),
    background = Color(0xFF14171C),
    surface = Color(0xFF14171C),
    surfaceContainerLow = Color(0xFF1B1F26),
    surfaceContainer = Color(0xFF20252D),
    surfaceContainerHigh = Color(0xFF282E37)
)

/** The applied theme for a stored choice; pure so it is testable. */
fun isDarkTheme(theme: AppTheme, systemDark: Boolean): Boolean = when (theme) {
    AppTheme.SYSTEM -> systemDark
    AppTheme.DARK -> true
    AppTheme.LIGHT -> false
}

@Composable
fun MusicPlayerTheme(theme: AppTheme = AppTheme.SYSTEM, content: @Composable () -> Unit) {
    val darkTheme = isDarkTheme(theme, isSystemInDarkTheme())
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val bars = WindowCompat.getInsetsController(window, window.decorView)
            bars.isAppearanceLightStatusBars = !darkTheme
            bars.isAppearanceLightNavigationBars = !darkTheme
        }
    }
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content
    )
}
