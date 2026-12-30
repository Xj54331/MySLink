package com.sonnyapp.video

import org.junit.Assert.*
import org.junit.Test

class VideoPlanTest {
    private val hd = VideoFormat(1920, 1080, 10.0)

    @Test fun presetsMatchOrientationAndSeparateProxies() {
        val landscape = VideoFormat.presets(false)
        assertEquals(2, landscape.count { it.proxy })
        assertTrue(landscape.all { it.valid && it.width > it.height })
        val portrait = VideoFormat.presets(true)
        assertEquals(landscape.map { it.width }, portrait.map { it.height })
        assertTrue(portrait.all { it.valid && it.width < it.height })
    }

    @Test fun catchesOddDimensionsOverBudgetInvalidRateAndHugeInputs() {
        assertTrue(hd.valid)
        assertTrue(VideoFormat(2160, 4096, 150.0).valid)
        assertFalse(hd.copy(width = 1919).valid)
        assertFalse(hd.copy(height = 120).valid)
        assertFalse(VideoFormat(4096, 4096, 8.0).valid)
        assertFalse(hd.copy(width = Int.MAX_VALUE).valid)
        assertFalse(hd.copy(mbps = Double.NaN).valid)
        assertFalse(hd.copy(mbps = 0.49).valid)
        assertFalse(hd.copy(mbps = 151.0).valid)
    }

    @Test fun trimAcceptsMillisecondsAndDecimalCommaWithoutRounding() {
        val trim = VideoRange(60003, "1,002", "60.003")
        assertTrue(trim.valid)
        assertEquals(1002L, trim.startMs)
        assertEquals(59001L, VideoPlan(hd, trim, false).length)
        assertEquals("60.003", seconds(60003L))
        assertEquals("1:00", clock(60003L))
    }

    @Test fun invalidOrIncompleteFieldsNeverTurnIntoFullExport() {
        val source = VideoRange(16000)
        listOf("", "1.0001", "-1", "NaN", "1e-3", "16", "17.0", "99999999999999999999").forEach {
            val invalid = source.copy(start = it)
            assertFalse(invalid.valid)
            assertTrue(runCatching { VideoPlan(hd, invalid, true) }.isFailure)
        }
        assertFalse(source.copy(end = "16.001").valid)
        assertFalse(source.copy(start = "2", end = "1").valid)
        assertFalse(VideoRange(0).valid)
    }

    @Test fun draggingOneHandlePreservesOtherAndNeverCrosses() {
        val original = VideoRange(32_000_001)
        val clip = original.drag(1250f..original.durationMs.toFloat())
        assertEquals(32_000_001L, clip.endMs)
        assertEquals(1250L, clip.startMs)
        assertEquals(1251L, clip.drag(1250f..1250f).endMs)
        assertEquals(0L, clip.drag(0f..clip.durationMs.toFloat()).startMs)
    }

    @Test fun estimatesUseSelectedIntervalAudioAndRoomForPendingCopy() {
        val silent = VideoPlan(hd, VideoRange(60000, "2", "10"), false)
        val sound = silent.copy(audio = true)
        assertEquals(10_000_000L, silent.outputBytes)
        assertEquals(10_192_000L, sound.outputBytes)
        assertTrue(sound.requiredBytes > sound.outputBytes * 2)
        assertTrue(sound.requiredBytes < VideoPlan(hd, VideoRange(60000), true).requiredBytes)
    }

    @Test fun verifyToleratesFrameRoundingButRejectsUntrimmedCopy() {
        val plan = VideoPlan(hd, VideoRange(12000, "1.050", "2.070"), true)
        plan.checkDuration(1040)
        assertTrue(runCatching { plan.checkDuration(0L) }.isFailure)
        assertTrue(runCatching { plan.checkDuration(12000L) }.isFailure)
    }

    @Test fun nameIsSafeAndDescribesCopy() {
        val copy = VideoPlan(hd.copy(proxy = true), VideoRange(60000, "2", "10"), true)
        assertEquals("相机_C0001_proxy_2000-10000ms_1920x1080_123.mp4", copy.outputName("相机/C0001.MP4", 123L))
        assertEquals("SonnyLink_edit_1920x1080_123.mp4",
            VideoPlan(hd, VideoRange(12000), true).outputName(".mp4", 123L))
    }
}
