package com.sonnyapp.monitor

import kotlin.math.roundToInt
import kotlin.math.sqrt

internal data class FrameStats(
    val receivedFps: Int = 0,
    val decodedFps: Int = 0,
    val drawnFps: Int = 0,
    val cameraFps: Int? = null,
    val decodeMs: Int = 0,
    val kbPerSec: Int = 0,
    val gapMs: Int = 0,
    val pacedFps: Int = 0,
    val droppedFps: Int = 0,
    val drawGapMs: Int = 0,
    val jitterMs: Int = 0,
)

/**
 * Feed reception, decode and display run on different threads. All phone times must
 * use the same monotonic clock. Sony timestamps are a separate unsigned 32-bit clock.
 * Nothing on the hot path allocates or calls back into the renderer.
 */
internal class FrameMeter(private val drawClock: () -> Long = { System.nanoTime() / 1_000_000L }) {
    private var startMs = 0L
    private var lastArrivalMs = -1L
    private var lastSequence = -1
    private var lastCameraMs = -1L
    private var lastDrawMs = -1L
    private var pacedCount = 0
    private var droppedCount = 0
    private var drawIntervals = 0
    private var drawMean = 0.0
    private var drawVarianceSum = 0.0
    private var longestDrawGap = 0L

    private var receivedCount = 0
    private var decodedCount = 0
    private var drawnCount = 0
    private var decodeTotalMs = 0L
    private var byteCount = 0L
    private var longestGapMs = 0L
    private var cameraIntervals = 0
    private var cameraElapsedMs = 0L
    private var reliable = true

    @Synchronized
    fun reset(nowMs: Long) {
        lastArrivalMs = -1L
        lastSequence = -1
        lastCameraMs = -1L
        lastDrawMs = -1L
        startWindow(nowMs)
    }

    private fun startWindow(nowMs: Long) {
        startMs = nowMs
        receivedCount = 0
        decodedCount = 0
        drawnCount = 0
        pacedCount = 0
        droppedCount = 0
        drawIntervals = 0
        drawMean = 0.0
        drawVarianceSum = 0.0
        longestDrawGap = 0L
        decodeTotalMs = 0L
        byteCount = 0L
        longestGapMs = 0L
        cameraIntervals = 0
        cameraElapsedMs = 0L
        reliable = true
    }

    @Synchronized
    fun received(nowMs: Long, sequence: Int, timestampMs: Long, bytes: Int) {
        if (nowMs < startMs) return
        if (lastArrivalMs >= 0L) longestGapMs = maxOf(longestGapMs, nowMs - lastArrivalMs)
        lastArrivalMs = nowMs
        receivedCount++
        byteCount += bytes.coerceAtLeast(0)

        if (sequence !in 0..0xffff || timestampMs !in 0L..0xffffffffL) {
            reliable = false
            lastSequence = -1
            lastCameraMs = -1L
            return
        }
        if (lastSequence >= 0) {
            val step = (sequence - lastSequence) and 0xffff
            val delta = (timestampMs - lastCameraMs) and 0xffffffffL
            // A sequence gap might include metadata, so never interpolate missing images.
            // Reject clock resets, duplicate timestamps and implausible live-view intervals.
            if (step != 1 || delta !in 5L..2000L) {
                reliable = false
            } else {
                cameraIntervals++
                cameraElapsedMs += delta
            }
        }
        lastSequence = sequence
        lastCameraMs = timestampMs
    }

    @Synchronized
    fun decoded(costMs: Long) {
        decodedCount++
        decodeTotalMs += costMs.coerceAtLeast(0L)
    }

    @Synchronized
    fun paced() { pacedCount++ }

    @Synchronized
    fun dropped() { droppedCount++ }

    @Synchronized
    fun drawn() {
        val now = drawClock()
        if (lastDrawMs >= 0L && now >= lastDrawMs) {
            val dt = now - lastDrawMs
            longestDrawGap = maxOf(longestDrawGap, dt)
            drawIntervals++
            val delta = dt - drawMean
            drawMean += delta / drawIntervals
            drawVarianceSum += delta * (dt - drawMean)
        }
        lastDrawMs = now
        drawnCount++
    }

    @Synchronized
    fun sample(nowMs: Long): FrameStats? {
        val elapsed = nowMs - startMs
        if (elapsed < 1000L) return null
        val scale = 1000.0 / elapsed
        val cameraFps = if (reliable && cameraIntervals >= 2) {
            (cameraIntervals * 1000.0 / cameraElapsedMs).roundToInt()
        } else null
        // Include ongoing stalls, including a whole window without a single arrival.
        val gap = if (lastArrivalMs < 0L) 0L else maxOf(longestGapMs, nowMs - lastArrivalMs)
        val stats = FrameStats(
            receivedFps = (receivedCount * scale).roundToInt(),
            decodedFps = (decodedCount * scale).roundToInt(),
            drawnFps = (drawnCount * scale).roundToInt(),
            cameraFps = cameraFps,
            decodeMs = if (decodedCount == 0) 0 else (decodeTotalMs.toDouble() / decodedCount).roundToInt(),
            kbPerSec = (byteCount * scale / 1024.0).roundToInt(),
            gapMs = gap.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            pacedFps = (pacedCount * scale).roundToInt(),
            droppedFps = (droppedCount * scale).roundToInt(),
            drawGapMs = longestDrawGap.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            jitterMs = if (drawIntervals < 2) 0 else
                sqrt((drawVarianceSum / drawIntervals).coerceAtLeast(0.0)).roundToInt(),
        )
        // Keep cross-window arrival and camera deltas until a session reset.
        startWindow(nowMs)
        return stats
    }
}
