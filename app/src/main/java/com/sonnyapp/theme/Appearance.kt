package com.sonnyapp.theme

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 外观偏好：显示模式 + 强调色，两项**独立保存**。
 *
 * 为什么不用 DataStore：这里只有两个短字符串，读取发生在冷启动第一帧之前，
 * 用 SharedPreferences 同步读一次最省事，也不会出现「先闪一下默认主题」。
 *
 * 状态用 Compose 的 `mutableStateOf` 暴露 —— 读取它的页面（主题根、设置页的
 * 选中态）会在切换时自动重组，不需要广播或手动刷新。
 */
object Appearance {
    private const val FILE = "sonnyapp_ui"
    private const val KEY_MODE = "themeMode"
    private const val KEY_ACCENT = "accentTheme"

    private var prefs: SharedPreferences? = null

    /** 当前显示模式。默认「跟随系统」。 */
    var mode by mutableStateOf(ThemeMode.SYSTEM)
        private set

    /** 当前强调色。默认深色亮橙、浅色钴蓝。 */
    var accent by mutableStateOf(AccentTheme.AUTO)
        private set

    /** 在 Application 启动时调用一次：把上次的选择读回来。 */
    fun attach(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        prefs = p
        // 缺失或无效（旧版本残留）都回到默认值，不抛错
        mode = ThemeMode.fromId(p.getString(KEY_MODE, null))
        accent = AccentTheme.fromId(p.getString(KEY_ACCENT, null))
    }

    fun updateMode(next: ThemeMode) {
        if (mode == next) return
        mode = next
        prefs?.edit()?.putString(KEY_MODE, next.id)?.apply()
    }

    fun updateAccent(next: AccentTheme) {
        if (accent == next) return
        accent = next
        prefs?.edit()?.putString(KEY_ACCENT, next.id)?.apply()
    }

    /** 当前模式是否解析为深色（供无法读 CompositionLocal 的地方使用）。 */
    fun isDark(systemDark: Boolean): Boolean = when (mode) {
        ThemeMode.SYSTEM -> systemDark
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
}
