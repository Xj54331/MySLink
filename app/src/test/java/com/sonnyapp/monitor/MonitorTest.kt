package com.sonnyapp.monitor

import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.IOException
import java.net.URL
import org.junit.Assert.*
import org.junit.Test

class MonitorTest {
    private val dd = URL("http://192.168.122.1:61000/scalarwebapi_dd.xml")
    private val description = """
        <root xmlns="urn:schemas-upnp-org:device-1-0" xmlns:av="urn:schemas-sony-com:av">
          <device><friendlyName>ILCE-6300</friendlyName>
            <av:X_ScalarWebAPI_Service>
              <av:X_ScalarWebAPI_ServiceType>guide</av:X_ScalarWebAPI_ServiceType>
              <av:X_ScalarWebAPI_ActionList_URL>http://192.168.122.1:10000/guide</av:X_ScalarWebAPI_ActionList_URL>
            </av:X_ScalarWebAPI_Service>
            <av:X_ScalarWebAPI_Service>
              <av:X_ScalarWebAPI_ServiceType>camera</av:X_ScalarWebAPI_ServiceType>
              <av:X_ScalarWebAPI_ActionList_URL>http://192.168.122.1:8080/sony/</av:X_ScalarWebAPI_ActionList_URL>
            </av:X_ScalarWebAPI_Service>
          </device>
        </root>
    """.trimIndent()

    @Test fun cameraServiceUsesAdvertisedBaseAndPort() {
        val camera = requireNotNull(parseCamera(description, dd))
        assertEquals("ILCE-6300", camera.name)
        assertEquals("http://192.168.122.1:8080/sony/camera", camera.endpoint.toString())
        assertNull(parseCamera(description.replace(">camera<", ">avContent<"), dd))
    }

    @Test fun rejectsExternalTargetsAndDtd() {
        for (target in listOf("http://127.0.0.1:8080/", "file:///etc/hosts", "http://192.168.122.2/",
            "http://8.8.8.8/", "http://user@192.168.122.1/")) {
            assertTrue(runCatching { cameraUrl(target, dd.host) }.isFailure)
        }
        assertTrue(runCatching { cameraUrl("http://8.8.8.8/liveview", "8.8.8.8") }.isFailure)
        assertTrue(runCatching { parseCamera("<!DOCTYPE root>" + description, dd) }.isFailure)
        assertTrue(runCatching { parseCamera(description.replace("122.1", "122.2"), dd) }.isFailure)
    }

    private fun packet(type: Int, data: ByteArray, padding: Int = 0): ByteArray {
        val header = ByteArray(136)
        header[0] = -1
        header[1] = type.toByte()
        byteArrayOf(0x24, 0x35, 0x68, 0x79).copyInto(header, 8)
        header[12] = (data.size ushr 16).toByte()
        header[13] = (data.size ushr 8).toByte()
        header[14] = data.size.toByte()
        header[15] = padding.toByte()
        return header + data + ByteArray(padding)
    }

    @Test fun splitReadsMetadata24BitPayloadAndUnsignedPadding() {
        val first = byteArrayOf(-1, -40) + ByteArray(70001) + byteArrayOf(-1, -39)
        val last = byteArrayOf(-1, -40, -1, -39)
        val bytes = packet(2, last, 255) + packet(1, first, 180) + packet(1, last)
        val stream = object : ByteArrayInputStream(bytes) {
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(7, len))
        }
        val frames = LiveFrames(stream)
        assertArrayEquals(first, frames.next())
        assertArrayEquals(last, frames.next())
        assertTrue(runCatching { frames.next() }.exceptionOrNull() is EOFException)
    }

    @Test fun badHeadersTruncationAndOversizedLengthFailClosed() {
        val frame = packet(1, byteArrayOf(-1, -40, -1, -39))
        for (data in listOf(frame.copyOf(139), frame.copyOf().apply { this[8] = 0 },
            frame.copyOf().apply { this[12] = 0x7f })) {
            assertTrue(runCatching { LiveFrames(data.inputStream()).next() }.exceptionOrNull() is IOException)
        }
    }

    @Test fun scopeSeesOriginalSignalEvenWithZebraAndFalseColor() {
        val plain = intArrayOf(rgb(255,255,255), rgb(0,0,0), rgb(127,127,127))
        val rendered = plain.copyOf()
        val processor = Signal()
        val raw = processor.process(plain, 3, 1, Assist(scope = 2))!!
        val adjusted = processor.process(rendered, 3, 1, Assist(scope = 2, zebra = 90, mode = 1))!!
        assertArrayEquals(raw, adjusted)
        assertTrue(raw[0] != 0)
        assertEquals(rgb(15,15,15), rendered[0])
        assertEquals(falseColor(127), rendered[2])
        assertEquals(rgb(255,255,255), plain[0])
    }

    @Test fun peakingAndAllScopesOperateOnSmallFrames() {
        val source = IntArray(9) { if (it == 4) rgb(255,255,255) else rgb(0,0,0) }
        val peak = rgb(255,0,0)
        val processor = Signal()
        for (mode in 1..4) {
            val pixels = source.copyOf()
            val scope = processor.process(pixels, 3, 3, Assist(scope = mode, peak = peak))!!
            assertTrue(scope.any { it != 0 })
            assertEquals(peak, pixels[4])
            assertEquals(source[0], pixels[0])
        }
    }

    @Test fun cleanModeHidesOnlyUncheckedTools() {
        val setup = Assist(peak = rgb(255,0,0), zebra = 90, mode = 1, scope = 3)
        val clean = setup.forClean(setOf(Keep.SCOPE, Keep.ZEBRA))
        assertEquals(3, clean.scope)
        assertEquals(90, clean.zebra)
        assertEquals(0, clean.mode)
        assertEquals(0, clean.peak)
        assertEquals(1, setup.mode)
        assertEquals(Assist(), Assist().forClean(Keep.entries.toSet()))
    }

    @Test fun lutInterpolatesAndRejectsPartialOrOversizedInput() {
        val cube = Cube.read(sequenceOf("LUT_3D_SIZE 2", "0 0 0", "1 0 0", "0 1 0", "1 1 0",
            "0 0 1", "1 0 1", "0 1 1", "1 1 1"))
        val p = rgb(86, 198, 25)
        assertEquals(p, cube.apply(p))
        assertTrue(runCatching { Cube.read(sequenceOf("LUT_3D_SIZE 2", "1 1 1")) }.isFailure)
        assertTrue(runCatching { Cube.read(sequenceOf("LUT_3D_SIZE 200")) }.isFailure)
    }

    @Test fun movableScopeRemainsOnScreenAfterRotation() {
        val bounds = ScopeBounds()
        bounds.fit(1080, 1920, 60, 80, 10f, ScopeSize.LARGE)
        val moved = bounds.move(MonitorLayout(size = ScopeSize.LARGE), -9999f, 9999f)
        assertEquals(0f, moved.x, 0f)
        assertEquals(1f, moved.y, 0f)
        bounds.fit(1920, 1080, 60, 80, 10f, moved.size)
        assertEquals(10f, bounds.leftOf(moved), 0f)
        assertTrue(bounds.topOf(moved) + bounds.height <= 990.1f)
    }
}
