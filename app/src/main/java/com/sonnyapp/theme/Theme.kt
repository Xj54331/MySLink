package com.sonnyapp.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

/**
 * 应用主题：**明暗模式 + 强调色**两轴独立。
 *
 * 刻意**不用** Material You 动态取色 —— 它会从壁纸取色，界面可能变成彩色，
 * 干扰用户对画面的判断。
 *
 * 系统栏图标的明暗由主题决定：浅色主题用深色图标，深色主题用浅色图标。
 * 每次组合都同步一次，切主题后不会留下看不见的状态栏图标。
 */
@Composable
fun SonnyAppTheme(
    mode: ThemeMode = ThemeMode.SYSTEM,
    accent: AccentTheme = AccentTheme.PINE,
    content: @Composable () -> Unit,
) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val palette = remember(dark, accent) { sonnyPalette(dark, accent) }
    val scheme = remember(palette) { if (dark) darkScheme(palette) else lightScheme(palette) }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
            // 手势导航条 / 三键导航在浅色主题下会自己加一层半透明底，
            // 深色主题里那层底会压出一条灰边。
            @Suppress("DEPRECATION")
            window.isNavigationBarContrastEnforced = false
        }
    }

    CompositionLocalProvider(LocalSonnyPalette provides palette) {
        MaterialTheme(colorScheme = scheme, typography = Typography, content = content)
    }
}

private fun darkScheme(p: SonnyPalette) = darkColorScheme(
    primary = p.accent,
    onPrimary = p.onAccent,
    primaryContainer = p.accentPressed,
    onPrimaryContainer = p.onAccent,
    secondary = p.textMid,
    onSecondary = p.surface,
    tertiary = p.accent,
    onTertiary = p.onAccent,
    background = p.bg,
    onBackground = p.textHi,
    surface = p.surface,
    onSurface = p.textHi,
    surfaceVariant = p.surfaceAlt,
    onSurfaceVariant = p.textMid,
    surfaceContainer = p.surface,
    surfaceContainerHigh = p.surfaceAlt,
    surfaceContainerHighest = p.surfaceAlt,
    outline = p.outline,
    outlineVariant = p.outline,
    error = p.error,
    onError = p.onAccent,
    errorContainer = p.errorSoft,
    onErrorContainer = p.error,
    scrim = p.viewerCanvas,
)

private fun lightScheme(p: SonnyPalette) = lightColorScheme(
    primary = p.accent,
    onPrimary = p.onAccent,
    primaryContainer = p.accentPressed,
    onPrimaryContainer = p.onAccent,
    secondary = p.textMid,
    onSecondary = p.surface,
    tertiary = p.accent,
    onTertiary = p.onAccent,
    background = p.bg,
    onBackground = p.textHi,
    surface = p.surface,
    onSurface = p.textHi,
    surfaceVariant = p.surfaceAlt,
    onSurfaceVariant = p.textMid,
    surfaceContainer = p.surface,
    surfaceContainerHigh = p.surfaceAlt,
    surfaceContainerHighest = p.surfaceAlt,
    outline = p.outline,
    outlineVariant = p.outline,
    error = p.error,
    onError = p.onAccent,
    errorContainer = p.errorSoft,
    onErrorContainer = p.error,
    scrim = p.viewerCanvas,
)
