package com.sonnyapp.monitor

import org.junit.Assert.*
import org.junit.Test

class RgbScopeTest {
    @Test fun isolatedChannelsAndNoStaleTrace() {
        val signal = Signal()
        val scratch = IntArray(SW * SH)
        val sample = intArrayOf(rgb(12,70,170))
        val image = signal.process(sample,1,1,Assist(scope=5),scratch)!!
        assertArrayEquals(intArrayOf(rgb(12,70,170)),sample)
        fun bar(v:Int) = image[(SH-4)*SW + (v*SW+255)/256]
        assertEquals(rgb(182,48,56),bar(12))
        assertEquals(rgb(31,196,56),bar(70))
        assertEquals(rgb(31,48,241),bar(170))
        signal.process(intArrayOf(rgb(50,50,50)),1,1,Assist(scope=5),scratch)
        assertEquals(0,bar(170))
        assertEquals(rgb(182,196,241),bar(50))
    }
}
