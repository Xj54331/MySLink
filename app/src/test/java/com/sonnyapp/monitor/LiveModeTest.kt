package com.sonnyapp.monitor

import org.junit.Assert.*
import org.junit.Test

class LiveModeTest {
    @Test fun noGuessingWhenCameraHasNoSizeApi() {
        for (mode in LiveMode.entries) assertNull(mode.request(emptyList()))
        assertNull(LiveMode.SMOOTH.request(listOf("L", "unknown")))
        assertNull(LiveMode.DETAIL.request(listOf("M")))
        assertNull(LiveMode.DEFAULT.request(listOf("L","M")))
    }

    @Test fun smallerStreamOnlyWhenAvailable() {
        val available = listOf("L", "M")
        assertEquals("M",LiveMode.SMOOTH.request(available))
        assertEquals("L",LiveMode.DETAIL.request(available))
    }

    @Test fun decodingBoundsAreValidatedBeforeAllocation() {
        for (mode in LiveMode.entries) {
            assertEquals(0,mode.sampleSize(0,480))
            assertEquals(0,mode.sampleSize(Int.MAX_VALUE,Int.MAX_VALUE))
            assertEquals(0,mode.sampleSize(3840,2160))
            assertEquals(1,mode.sampleSize(640,480))
        }
        assertEquals(2,LiveMode.SMOOTH.sampleSize(1280,720))
        assertEquals(1,LiveMode.DEFAULT.sampleSize(1280,720))
        assertEquals(1,LiveMode.DETAIL.sampleSize(1600,1067))
    }

    @Test fun distinguishSourceFromCpuAndDrawBottlenecks() {
        assertTrue(FrameStats(15,15,15).explanation().contains("原始画面"))
        assertTrue(FrameStats(30,13,13).explanation().contains("解码跟不上"))
        assertTrue(FrameStats(30,30,13).explanation().contains("绘制跟不上"))
        assertTrue(FrameStats(30,30,30,gapMs=450).explanation().contains("不稳定"))
    }
}
