package com.sonnyapp.monitor

import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import java.net.SocketTimeoutException
import kotlin.math.roundToLong

internal data class TimedFrame<out T>(
    val value: T, val arrivalMs: Long, val sequence: Int, val cameraMs: Long
)

/**
 * Translate camera time to local time with a small, bounded jitter allowance.
 * The target is an upper bound. No timer tick can generate another copy of a frame.
 * A new instance is created on a target change, resume or reconnect.
 */
internal class FramePacer(targetFps: Int) {
    private val tick = 1000.0 / if (targetFps == 15) 15 else 30
    private var lastArrival = -1L
    private var lastSequence = -1
    private var lastStamp = -1L
    private var sourcePhase = 0.0
    private var deadline = 0.0
    private var lastShown = -1L

    fun due(frame: TimedFrame<*>): Long {
        val arrival = frame.arrivalMs
        val dt = (frame.cameraMs - lastStamp) and 0xffffffffL
        val consecutive = ((frame.sequence - lastSequence) and 0xffff) == 1
        val reset = lastArrival < 0L || arrival - lastArrival !in 0L..180L
        // Rebase discontinuous clocks and bound how far Wi-Fi bursts can move playback.
        sourcePhase = if (!reset && consecutive && dt in 8L..180L) {
            (sourcePhase + dt).coerceIn(arrival - LEAD, arrival + LEAD)
        } else arrival.toDouble()
        val natural = sourcePhase + LEAD
        // Fractional deadlines avoid a 33/66 ms truncation drift. Never queue
        // several future ticks, even after camera/network bursts.
        deadline = if (reset) natural else maxOf(natural, deadline + tick)
            .coerceAtMost(arrival + tick + LEAD)
        lastArrival = arrival
        lastSequence = frame.sequence
        lastStamp = frame.cameraMs
        return maxOf(deadline, if (lastShown < 0L) 0.0 else lastShown + tick * 0.8).roundToLong()
    }

    fun presented(nowMs: Long) { lastShown = nowMs }

    companion object {
        private const val LEAD = 14.0
        const val STALE_MS = 110L
        const val FIRST_FRAME_MS = 6500L
    }
}

/**
 * Exactly one frame waiting for its deadline, and at most one newer frame
 * in the conflated input. Keep the newest on a rate-limited slot, without
 * ever draining a backlog in a burst.
 */
internal suspend fun <T> presentFrames(
    input: ReceiveChannel<TimedFrame<T>>,
    targetFps: Int,
    now: () -> Long,
    dropped: () -> Unit,
    present: (T) -> Unit,
) {
    val pacer = FramePacer(targetFps)
    val firstDeadline = now() + FramePacer.FIRST_FRAME_MS
    var first = true
    var lateRun = false
    while (true) {
        // Use one deadline for the whole warm-up, even when an isolated stale
        // frame has been skipped. A closed channel exits without a timeout.
        val result = if (first) {
            withTimeoutOrNull(firstDeadline - now()) { input.receiveCatching() }
                ?: throw SocketTimeoutException("取景首帧等待超时")
        } else input.receiveCatching()
        result.exceptionOrNull()?.let { throw it }
        val frame = result.getOrNull() ?: break
        val due = pacer.due(frame)
        val wait = due - now()
        if (wait > 0) delay(wait)
        currentCoroutineContext().ensureActive()
        val at = now()
        val newest = if (at - frame.arrivalMs >= 30) input.tryReceive().getOrNull() else null
        if (newest != null) dropped()
        val selected = newest ?: frame
        // A single scheduling hiccup can leave an old JPEG waiting. Drop it once.
        // On consistently slow hardware present the freshest available image,
        // even when the decode itself takes longer than the latency budget.
        val late = at - selected.arrivalMs > FramePacer.STALE_MS
        if (late && !lateRun) {
            lateRun = true
            dropped()
            continue
        }
        lateRun = late
        first = false
        pacer.presented(at)
        present(selected.value)
    }
}
