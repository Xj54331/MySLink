package com.sonnyapp.monitor

/** Only request a size advertised by the current session. Unknown camera modes keep their default. */
internal enum class LiveMode(val label: String) {
    SMOOTH("流畅优先"), DEFAULT("相机默认"), DETAIL("清晰优先");

    fun request(available: Collection<String>): String? {
        val supported = listOf("S", "M", "L").filter { it in available }
        return when (this) {
            SMOOTH -> supported.firstOrNull { it != "L" }
            DETAIL -> supported.lastOrNull { it == "L" }
            DEFAULT -> null
        }
    }

    fun sampleSize(width: Int, height: Int): Int {
        val pixels = width.toLong() * height
        if (width !in 1..4096 || height !in 1..4096 || pixels > 4_194_304L) return 0
        val limit = when (this) {
            SMOOTH -> 640_000
            DEFAULT -> 1_048_576
            DETAIL -> 2_097_152
        }
        var factor = 1
        while (pixels / (factor * factor) > limit) factor *= 2
        return factor
    }

    val graphPeriodMs: Long get() = if (this == SMOOTH) 110L else 66L
}

internal fun FrameStats.explanation(targetFps: Int = 30): String = when {
    receivedFps == 0 -> "暂时没收到画面，请检查相机和 Wi-Fi。"
    gapMs > 320 -> "接收间隔不稳定，试试靠近相机，避开 Wi-Fi 干扰。"
    decodedFps + 3 < minOf(receivedFps, targetFps) -> "解码跟不上接收速度，建议选择流畅优先。"
    drawnFps + 3 < minOf(decodedFps, targetFps, pacedFps.takeIf { it > 0 } ?: targetFps) ->
        "绘制跟不上送显速度，可先关闭峰值、LUT 或示波器。"
    receivedFps + 2 < targetFps -> "收到的原始画面较少，按实际帧率显示，不会补帧。"
    drawnFps + 3 < targetFps -> "送显节奏不稳定，已跳过积压的画面。"
    receivedFps > targetFps + 2 -> "按目标 $targetFps 帧/秒显示，多余画面已跳过。"
    else -> "接收、解码与绘制速度接近。"
}
