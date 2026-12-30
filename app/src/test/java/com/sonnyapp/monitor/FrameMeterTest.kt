package com.sonnyapp.monitor

import java.io.EOFException
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Test

class FrameMeterTest {
    @Test fun stageRatesUseTheActualWindowAndRoundRatherThanTruncate() {
        val meter = FrameMeter { 0L }
        meter.reset(100)
        repeat(20) { i ->
            meter.received(100L + i * 50, i, 1234L + i * 50, 1024)
            if (i < 17) meter.decoded(if (i < 9) 4 else 3)
            if (i < 15) meter.drawn()
        }
        assertNull(meter.sample(1099))
        assertEquals(FrameStats(17, 14, 13, 20, 4, 17, 250), meter.sample(1300))
        assertNull(meter.sample(1301))
        assertEquals(FrameStats(gapMs = 1250), meter.sample(2300))
        meter.reset(2500)
        assertEquals(FrameStats(), meter.sample(3500))
    }

    @Test fun cameraClockIsIndependentOfBurstyArrivalTimesAndWrapsUnsigned() {
        val meter = FrameMeter()
        meter.reset(0)
        meter.received(20, 65534, 0xffffffceL, 500)
        meter.received(980, 65535, 0, 500)
        meter.received(985, 0, 50, 500)
        meter.received(990, 1, 100, 500)
        assertEquals(FrameStats(4, 0, 0, 20, 0, 2, 960), meter.sample(1000))
        meter.received(1030, 2, 150, 500)
        meter.received(1080, 3, 200, 500)
        assertEquals(20, meter.sample(2000)?.cameraFps)
    }

    @Test fun discontinuousSequencesOrBadCameraClocksAreNeverReportedAsFps() {
        for ((seq, ts) in listOf(4 to 200L, 2 to 200L, 3 to 150L, 3 to 1L, 3 to 10000L, 3 to -1L)) {
            val meter = FrameMeter()
            meter.reset(0)
            meter.received(0, 0, 50, 500)
            meter.received(50, 1, 100, 500)
            meter.received(100, 2, 150, 500)
            meter.received(150, seq, ts, 500)
            val sample = requireNotNull(meter.sample(1000))
            assertNull(sample.cameraFps)
            assertEquals(4, sample.receivedFps)
        }
    }

    @Test fun resetDropsOldCountersAndDoesNotMixCameras() {
        val meter = FrameMeter()
        meter.reset(0)
        meter.received(50, 1, 11, 2048)
        meter.decoded(88)
        meter.drawn()
        meter.reset(900)
        meter.received(100, 2, 61, 2048)
        meter.received(1000, 2, 61, 1024)
        meter.received(1050, 3, 111, 1024)
        assertNull(meter.sample(1500))
        assertEquals(FrameStats(2, 0, 0, null, 0, 2, 850), meter.sample(1900))
    }

    @Test fun racingCallbacksDoNotLoseCounts() {
        val meter = FrameMeter { 0L }
        meter.reset(0)
        val gate = CountDownLatch(1)
        val workers = List(4) {
            thread {
                gate.await()
                repeat(500) {
                    meter.decoded(3)
                    meter.drawn()
                }
            }
        }
        gate.countDown()
        workers.forEach { it.join() }
        assertEquals(FrameStats(decodedFps = 2000, drawnFps = 2000, decodeMs = 3), meter.sample(1000))
    }

    @Test fun packetHeaderExposesOnlyLastValidJpegAndUnsignedFields() {
        fun packet(type: Int, seq: Int, stamp: Long): ByteArray {
            val header = ByteArray(136)
            header[0] = -1
            header[1] = type.toByte()
            header[2] = (seq ushr 8).toByte()
            header[3] = seq.toByte()
            repeat(4) { header[4 + it] = (stamp ushr (24 - it * 8)).toByte() }
            byteArrayOf(0x24, 0x35, 0x68, 0x79).copyInto(header, 8)
            header[14] = 4
            return header + byteArrayOf(-1, -40, -1, -39)
        }
        val stream = packet(2, 11, 5) + packet(1, 0xfe63, 0xfeedfaceL) + packet(2, 12, 50)
        val reader = LiveFrames(stream.inputStream())
        assertEquals(4, reader.next().size)
        assertEquals(0xfe63, reader.sequence)
        assertEquals(0xfeedfaceL, reader.timestampMs)
        assertTrue(runCatching { reader.next() }.exceptionOrNull() is EOFException)
        assertEquals(0xfe63, reader.sequence)
        assertEquals(0xfeedfaceL, reader.timestampMs)
    }
}
