package com.sonnyapp.monitor

import android.content.SharedPreferences

internal val peakColors = listOf(0, rgb(255, 53, 53), rgb(72, 255, 69), rgb(65, 199, 255), rgb(255, 240, 80))
internal val zebraLimits = listOf(0, 70, 80, 90, 95, 100)
internal val gridLines = listOf(0, 3, 4, 6)
internal val scopeTitles = listOf("关", "直方图", "波形", "RGB 分量", "矢量图", "RGB 直方图")

internal data class MonitorOptions(
    val assist: Assist = Assist(),
    val layout: MonitorLayout = MonitorLayout(),
    val keep: Set<Keep> = defaultKeep,
    val grid: Int = 0,
    val aspect: Int = 0,
    val safe: Int = 0,
    val center: Boolean = false,
    val stretch: Int = 0,
    val flip: Int = 0,
    val mask: Int = 65,
    val probe: Boolean = false,
    val telemetry: Boolean = true,
    val mix: Int = 40,
    val liveMode: LiveMode = LiveMode.SMOOTH,
    val targetFps: Int = 30,
) {
    fun save(prefs: SharedPreferences) {
        prefs.edit().apply {
            putInt("peak", assist.peak)
            putInt("threshold", assist.threshold)
            putInt("zebra", assist.zebra)
            putInt("mode", assist.mode)
            putInt("scope", assist.scope)
            putInt("strength", assist.strength)
            putInt("grid", grid)
            putInt("aspect", aspect)
            putInt("safe", safe)
            putBoolean("center", center)
            putInt("stretch", stretch)
            putInt("flip", flip)
            putInt("mask", mask)
            putBoolean("probe", probe)
            putBoolean("telemetry", telemetry)
            putInt("mix", mix)
            putInt("targetFps", targetFps)
            putString("liveMode", liveMode.name)
            putStringSet("keep", keep.map { it.name }.toSet())
            putInt("corner", layout.corner)
            putFloat("left", layout.x)
            putFloat("top", layout.y)
            putString("size", layout.size.name)
            putInt("opacity", layout.opacity)
            putBoolean("toolsLeft", layout.toolsLeft)
        }.apply()
    }

    companion object {
        fun load(prefs: SharedPreferences): MonitorOptions = with(prefs) {
            val enabled = getStringSet("keep", null)
            MonitorOptions(
                assist = Assist(
                    peak = getInt("peak", 0).takeIf { it in peakColors } ?: 0,
                    threshold = getInt("threshold", 45).coerceIn(10, 100),
                    zebra = getInt("zebra", 0).takeIf { it in zebraLimits } ?: 0,
                    mode = getInt("mode", 0).coerceIn(0, 3),
                    scope = getInt("scope", 0).coerceIn(scopeTitles.indices),
                    strength = getInt("strength", 100).coerceIn(0, 100)
                ),
                layout = MonitorLayout.restore(getInt("corner", 0), getFloat("left", 1f), getFloat("top", 1f),
                    getString("size", null), getInt("opacity", 100), getBoolean("toolsLeft", false)),
                keep = if (enabled == null) defaultKeep else Keep.entries.filter { it.name in enabled }.toSet(),
                grid = getInt("grid", 0).takeIf { it in gridLines } ?: 0,
                aspect = getInt("aspect", 0).coerceIn(ratios.indices),
                safe = getInt("safe", 0).coerceIn(0, 100),
                center = getBoolean("center", false),
                stretch = getInt("stretch", 0).coerceIn(stretches.indices),
                flip = getInt("flip", 0).coerceIn(0, 3),
                mask = getInt("mask", 65).coerceIn(0, 100),
                probe = getBoolean("probe", false),
                telemetry = getBoolean("telemetry", true),
                mix = getInt("mix", 40).coerceIn(0, 100),
                targetFps = if (prefs.getInt("targetFps", 30) == 15) 15 else 30,
                liveMode = LiveMode.entries.find { it.name == getString("liveMode", null) } ?: LiveMode.SMOOTH,
            )
        }
    }
}
