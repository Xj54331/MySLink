package com.sonnyapp.device

import com.sonnyapp.core.dlna.DlnaItem
import com.sonnyapp.core.dlna.DlnaResource
import org.junit.Assert.*
import org.junit.Test

class CameraLibraryTest {
    private fun file(title: String, session: String = "active") =
        requireNotNull(wiredItem(session, "slot/45", title, 1000L, 1234567890000L))

    @Test fun directoryAndUsbKeepRawBytesDistinctFromPreview() {
        val raw = file("DSC5001.ARW")
        assertTrue(raw.canDownloadOriginal)
        assertEquals("image/x-sony-arw", raw.mediaMime)
        assertNotEquals(raw.previewUrl, raw.originalUrl)
        val wireless = raw.copy(resources = raw.resources.filterNot { it.isOriginal })
        assertFalse(wireless.canDownloadOriginal)
        assertEquals("image/jpeg", wireless.mediaMime)
        assertNotEquals(raw.resumeKey("A"), wireless.resumeKey("A"))
        assertNull(wiredItem("2", "path", "settings.xml", 1000L, 0))
    }

    @Test fun sessionUrlsDoNotSurviveReconnectButUnfinishedItemDoes() {
        val first = file("DSC1001.JPG", "a")
        val second = file("DSC1001.JPG", "b")
        assertNotEquals(first.originalUrl, second.originalUrl)
        assertEquals(first.resumeKey("A"), second.resumeKey("A"))
        assertNotEquals(first.resumeKey("B"), second.resumeKey("A"))
        assertNotEquals(first.resumeKey("A"), second.copy(date = "2025").resumeKey("A"))
    }

    @Test fun jpegPosterIsNeverImportedAsMovie() {
        val cover = DlnaResource("http://camera/ORG_JPEG", "http-get:*:image/jpeg:DLNA.ORG_PN=JPEG_LRG")
        val video = DlnaItem("1", title = "x.mp4", resources = listOf(cover))
        assertNull(video.bestDownloadUrl)
        val stream = DlnaResource("http://camera/original", "http-get:*:video/mp4:*", 155)
        val available = video.copy(resources = video.resources + stream)
        assertEquals(stream.url, available.bestDownloadUrl)
        assertEquals(155L, available.originalSize)
        assertEquals("video/mp4", available.mediaMime)
    }

    @Test fun searchAndFilterIntersect() {
        val movie = file("C0072.MP4")
        assertTrue(movie.matches(FilterMode.VIDEOS, "c007", emptySet()))
        assertFalse(movie.matches(FilterMode.PHOTOS, "", emptySet()))
        assertFalse(movie.matches(FilterMode.NEW, "", setOf(movie.id)))
        assertTrue(file("X.ARW").matches(FilterMode.RAW, "arw", emptySet()))
        assertFalse(file("X.JPG").matches(FilterMode.RAW, "x", emptySet()))
    }

    @Test fun dateTogglePreservesHiddenSelections() {
        val day = setOf("2", "3")
        assertEquals(setOf("1", "2", "3"), setOf("1", "2").toggleRange(day))
        assertEquals(setOf("1"), setOf("1", "2", "3").toggleRange(day))
    }

    @Test fun chunkedCopyReportsBytesAndHonoursCancel() {
        val input = ByteArray(800000) { it.toByte() }
        val sink = java.io.ByteArrayOutputStream()
        var total = 0L
        assertEquals(800000L, copyChunks(input.inputStream(), sink) { total = it })
        assertArrayEquals(input, sink.toByteArray())
        assertEquals(800000L, total)
        sink.reset()
        val error = runCatching { copyChunks(input.inputStream(), sink) { throw java.io.IOException("stop") } }
        assertTrue(error.isFailure)
        assertTrue(sink.size() in 1 until input.size)
    }
}
