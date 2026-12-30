package com.sonnyapp.monitor

import java.io.ByteArrayInputStream
import java.net.SocketTimeoutException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FramePacerTest {
    @Test fun twentyFpsCameraAtThirtyRetainsOriginalCadenceWithoutRepeats() = runTest {
        val queue = Channel<TimedFrame<Int>>(Channel.CONFLATED)
        val shown = mutableListOf<Pair<Int, Long>>()
        val job = launch {
            presentFrames(queue, 30, { testScheduler.currentTime }, { fail("unexpected drop") }) {
                shown.add(it to testScheduler.currentTime)
            }
        }
        for (i in 0 until 40) {
            val timestamp = i * 50L
            val arrival = timestamp + listOf(0, 9, -7, 11, -9)[i % 5]
            delay(arrival - testScheduler.currentTime)
            queue.send(TimedFrame(i, arrival, i, timestamp))
        }
        queue.close()
        job.join()
        assertEquals((0 until 40).toList(), shown.map { it.first })
        assertTrue(shown.zipWithNext { a, b -> b.second - a.second }.all { it == 50L })
        assertTrue(shown.last().second < 2000L)
    }

    @Test fun downsamplingUsesFractionalSlotsAndKeepsLatencyBounded() = runTest {
        val queue = Channel<TimedFrame<Int>>(Channel.CONFLATED)
        val shown = mutableListOf<Pair<Int, Long>>()
        var replaced = 0
        val job = launch {
            presentFrames(queue, 15, { testScheduler.currentTime }, { replaced++ }) {
                shown.add(it to testScheduler.currentTime)
            }
        }
        repeat(40) { i ->
            val now = testScheduler.currentTime
            queue.send(TimedFrame(i, now, i, now))
            delay(50)
        }
        queue.close()
        job.join()
        assertTrue(shown.size in 30..31)
        assertTrue(replaced > 0)
        assertEquals(shown.size, shown.distinctBy { it.first }.size)
        assertTrue(shown.zipWithNext { a, b -> b.second - a.second }.all { it in 66L..67L })
        assertTrue(shown.all { (id, time) -> (time - id * 50L) in 0L..67L })
    }

    @Test fun staleFramesAreDiscardedAndOnlyNewFramesResume() = runTest {
        val queue = Channel<TimedFrame<Int>>(Channel.CONFLATED)
        val shown = mutableListOf<Int>()
        var drops = 0
        val job = launch {
            presentFrames(queue, 30, { testScheduler.currentTime }, { drops++ }) { shown.add(it) }
        }
        delay(500)
        queue.send(TimedFrame(1, 0, 1, 0))
        delay(500)
        queue.send(TimedFrame(2, 1000, 2, 33))
        delay(500)
        queue.close()
        job.join()
        assertEquals(1, drops)
        assertEquals(listOf(2), shown)
    }

    @Test fun switchOrFreezeCancelsTheOldDeadline() = runTest {
        val channel = Channel<TimedFrame<Int>>(Channel.CONFLATED)
        val ids = mutableListOf<Int>()
        val job = launch {
            presentFrames(channel, 15, { testScheduler.currentTime }, {}) { ids.add(it) }
        }
        channel.send(TimedFrame(1, 0, 1, 100))
        delay(5)
        job.cancel()
        job.join()
        val next = Channel<TimedFrame<Int>>(Channel.CONFLATED)
        next.send(TimedFrame(2, 5, 2, 110))
        next.close()
        presentFrames(next, 30, { testScheduler.currentTime }, {}) { ids.add(it) }
        assertEquals(listOf(2), ids)
        assertTrue(testScheduler.currentTime < 40)
        channel.cancel()
    }

    @Test fun sustainedSlowDecodeStillShowsFreshestAvailableImages() = runTest {
        val queue = Channel<TimedFrame<Int>>(Channel.CONFLATED)
        val shown = mutableListOf<Int>()
        var drops = 0
        val job = launch {
            presentFrames(queue, 30, { testScheduler.currentTime }, { drops++ }) { shown.add(it) }
        }
        for (i in 0..5) {
            delay(180)
            // Every single JPEG exceeds the 110 ms latency budget.
            queue.send(TimedFrame(i, testScheduler.currentTime - 155, i, i * 180L))
        }
        queue.close()
        job.join()
        assertEquals(listOf(1, 2, 3, 4, 5), shown)
        assertEquals(1, drops)
    }

    @Test fun lateWakeupSelectsNewestInsteadOfReplayingABurst() = runTest {
        val queue = Channel<TimedFrame<Int>>(Channel.CONFLATED)
        val shown = mutableListOf<Int>()
        var elapsed = 0L
        val job = launch { presentFrames(queue, 15, { elapsed }, {}) { shown.add(it) } }
        queue.send(TimedFrame(1, 0, 1, 0))
        delay(4)
        elapsed = 240L
        queue.send(TimedFrame(2, 120, 2, 120))
        queue.send(TimedFrame(3, 200, 3, 200))
        queue.close()
        job.join()
        assertEquals(listOf(3), shown)
    }

    @Test fun firstFrameDeadlineIncludesAnIsolatedExpiredFrame() = runTest {
        val queue = Channel<TimedFrame<Int>>(Channel.CONFLATED)
        launch {
            delay(500)
            queue.send(TimedFrame(1, 0, 1, 100))
        }
        val failure = runCatching {
            presentFrames(queue, 30, { testScheduler.currentTime }, {}) { fail("stale frame") }
        }.exceptionOrNull()
        assertTrue(failure is SocketTimeoutException)
        assertEquals(FramePacer.FIRST_FRAME_MS, testScheduler.currentTime)
        queue.cancel()
    }

    @Test fun noUsableFrameCannotWaitForever() = runTest {
        val queue = Channel<TimedFrame<Int>>(Channel.CONFLATED)
        val failure = runCatching {
            presentFrames(queue, 15, { testScheduler.currentTime }, {}) { fail("unexpected frame") }
        }.exceptionOrNull()
        assertTrue(failure is SocketTimeoutException)
        assertEquals(FramePacer.FIRST_FRAME_MS, testScheduler.currentTime)
        queue.cancel()
    }

    @Test fun diagnosticsSeparateIntentionalDropsFromSlowDrawing() {
        var now = 0L
        val meter = FrameMeter { now }
        meter.reset(0)
        for (time in listOf(0L, 40L, 100L, 140L, 200L)) {
            now = time
            meter.paced()
            meter.drawn()
        }
        meter.dropped()
        val stats = requireNotNull(meter.sample(1000))
        assertEquals(60, stats.drawGapMs)
        assertEquals(10, stats.jitterMs)
        assertEquals(5, stats.pacedFps)
        assertEquals(1, stats.droppedFps)
        val capped = FrameStats(30, 30, 15, pacedFps = 15)
        assertFalse(capped.explanation(15).contains("跟不上"))
        assertTrue(capped.explanation(15).contains("目标"))
    }

    @Test fun jpegReturnsBeforeLateTailAndPaddingAndSkipsThumbnail() {
        val jpeg = byteArrayOf(-1,-40, -1,-31,0,6, -1,-40,-1,-39, -1,-38,0,2, 7,-1,0,8,-1,-39)
        fun packet(id: Int): ByteArray {
            val header = ByteArray(136)
            header[0] = -1
            header[1] = 1
            header[3] = id.toByte()
            byteArrayOf(0x24,0x35,0x68,0x79).copyInto(header, 8)
            header[14] = (jpeg.size + 10).toByte()
            header[15] = 4
            return header + jpeg + ByteArray(14)
        }
        val data = packet(1) + packet(2)
        val stream = object : ByteArrayInputStream(data) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(1, len))
        }
        val frames = LiveFrames(stream)
        assertArrayEquals(jpeg, frames.next())
        assertEquals(14 + packet(2).size, stream.available())
        assertArrayEquals(jpeg, frames.next())
        assertEquals(2, frames.sequence)
        assertEquals(14, stream.available())
    }
}
