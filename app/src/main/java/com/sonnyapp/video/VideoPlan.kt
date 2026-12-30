package com.sonnyapp.video

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToLong

internal data class VideoFormat(
    val width: Int, val height: Int, val mbps: Double, val proxy: Boolean = false,
) {
    val valid get() = width in 144..4096 && height in 144..4096 &&
        width % 2 == 0 && height % 2 == 0 && width * height <= 4096 * 2160 && mbps in 0.5..150.0
    val bitsPerSecond get() = (mbps * 1_000_000).toInt()

    companion object {
        fun presets(portrait: Boolean) = listOf(
            VideoFormat(1024, 576, 2.0, true), VideoFormat(1280, 720, 3.0, true),
            VideoFormat(1280, 720, 4.0), VideoFormat(1920, 1080, 10.0),
            VideoFormat(2560, 1440, 20.0), VideoFormat(3840, 2160, 45.0),
        ).map { if (portrait) it.copy(width = it.height, height = it.width) else it }
    }
}

internal fun seconds(ms: Long) = "${ms / 1000}.${(ms % 1000).toString().padStart(3, '0')}"

internal fun clock(ms: Long) = "${ms / 60_000}:${(ms / 1000 % 60).toString().padStart(2, '0')}"

// Editing invalid text must disable export, never silently change a trim into a full export.
private val timePattern = Regex("[0-9]+([.,][0-9]{0,3})?")
private fun millis(text: String): Long? {
    if (!timePattern.matches(text)) return null
    val parts = text.replace(',', '.').split('.')
    return (parts.first() + parts.getOrNull(1).orEmpty().padEnd(3, '0')).toLongOrNull()
}

internal data class VideoRange(
    val durationMs: Long, val start: String = "0.000", val end: String = seconds(durationMs),
) {
    val startMs = millis(start)
    val endMs = millis(end)
    val valid = startMs != null && endMs != null && startMs < endMs && endMs <= durationMs
    val full = startMs == 0L && endMs == durationMs

    fun drag(range: ClosedFloatingPointRange<Float>): VideoRange {
        if (!valid) return this
        val a = checkNotNull(startMs)
        val b = checkNotNull(endMs)
        // Change only the moving handle. Float loses millisecond precision on long recordings.
        val leftDelta = abs(range.start - a.toFloat())
        val rightDelta = abs(range.endInclusive - b.toFloat())
        if (leftDelta == 0f && rightDelta == 0f) return this
        return if (leftDelta > rightDelta) {
            copy(start = seconds(range.start.roundToLong().coerceIn(0L, b - 1)))
        } else {
            val target = if (range.endInclusive == durationMs.toFloat()) durationMs else range.endInclusive.roundToLong()
            copy(end = seconds(target.coerceIn(a + 1, durationMs)))
        }
    }
}

internal fun baseName(title: String) = title.substringBeforeLast('.').replace(Regex("""[^\p{L}\p{N} _.-]"""), "_")
    .trim(' ', '.').take(40).ifEmpty { "SonnyLink" }

internal data class VideoPlan(val format: VideoFormat, val range: VideoRange, val audio: Boolean) {
    init {
        require(format.valid && range.valid) { "请检查输出格式和剪裁范围" }
    }
    val startMs = checkNotNull(range.startMs)
    val endMs = checkNotNull(range.endMs)
    val length = endMs - startMs
    val outputBytes = ceil(length / 8000.0 * (format.bitsPerSecond + if (audio) 192_000 else 0)).toLong()
    // Both the cache file and MediaStore copy exist until the final publish.
    val requiredBytes = ceil(outputBytes * 2.2 + 32L * 1024 * 1024).toLong()

    fun checkDuration(actualMs: Long) {
        val tolerance = (length / 20).coerceIn(100L, 300L)
        check(actualMs > 0L && abs(actualMs - length) <= tolerance) {
            "导出时长异常，预计 ${length}ms，实际 ${actualMs}ms"
        }
    }

    fun outputName(title: String, stamp: Long): String {
        val label = if (format.proxy) "proxy" else "edit"
        val clip = if (range.full) "" else "_$startMs-${endMs}ms"
        return "${baseName(title)}_$label${clip}_${format.width}x${format.height}_$stamp.mp4"
    }
}
