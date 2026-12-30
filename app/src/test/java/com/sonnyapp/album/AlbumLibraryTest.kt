package com.sonnyapp.album

import com.sonnyapp.core.importer.ImportBatch
import com.sonnyapp.core.importer.ImportRecord
import com.sonnyapp.core.importer.TargetKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumLibraryTest {
    private val jpg = "content://media/external/images/media/9"
    private val movie = "content://media/external/video/media/9"
    private val saf = "content://provider/tree/1/document/4"

    @Test fun favoritesAndGroupsUseFullUriAndPreserveEmptyGroups() {
        val prefs = mutableMapOf<String, Set<String>>()
        fun persist(old: AlbumLibrary, new: AlbumLibrary): AlbumLibrary {
            new.writeChanges(old) { key, values ->
                if (values == null) prefs.remove(key) else prefs[key] = values
            }
            return AlbumLibrary.read(prefs)
        }
        val initial = AlbumLibrary()
        val first = initial.saveGroup(" 旅途 ", setOf(movie, jpg)).toggleFavorites(setOf(movie))
        val read = persist(initial, first)
        assertEquals(first, read)
        assertTrue(read.matches(movie, true, "旅途"))
        assertFalse(read.matches(jpg, true, "旅途"))
        assertFalse(read.matches(saf, false, "旅途"))
        val renamed = persist(read, read.saveGroup("旅行", setOf(jpg), "旅途"))
        assertEquals(setOf("旅行"), renamed.groups.keys)
        val next = persist(renamed, renamed.removeFile(jpg))
        assertEquals(emptySet<String>(), next.groups["旅行"])
        assertEquals(setOf(movie), next.favorites)
        assertTrue(persist(next, next.copy(groups = emptyMap())).groups.isEmpty())
    }

    @Test fun preventsAmbiguousOrMalformedNames() {
        val library = AlbumLibrary().saveGroup("Sony", emptySet())
        listOf(" ", " sony ", "a\nb", "A".repeat(33)).forEach { assertNotNull(library.nameError(it)) }
        assertNull(library.nameError("sony", "Sony"))
    }

    @Test fun dayAndAllTogglesRetainOtherSelections() {
        val day = listOf(jpg, movie)
        val some = setOf(saf, jpg)
        val all = toggleKeys(some, day)
        assertEquals(setOf(saf, jpg, movie), all)
        assertEquals(setOf(saf), toggleKeys(all, day))
        assertTrue(toggleKeys(all, all).isEmpty())
    }

    @Test fun rawAndMovieNeverSharedAsJpeg() {
        assertEquals("image/x-sony-arw", mediaMime("a.ArW", "application/octet-stream"))
        assertEquals("video/mp2t", mediaMime("clip.MTS", null))
        assertEquals("video/quicktime", mediaMime("clip.mov", null))
        assertEquals("video/mp4", shareMime(listOf("video/mp4")))
        assertEquals("image/*", shareMime(listOf("image/jpeg", "image/x-sony-arw")))
        assertEquals("video/*", shareMime(listOf("video/mp4", "video/mp2t")))
        assertEquals("*/*", shareMime(listOf("video/mp4", "image/jpeg")))
    }

    @Test fun batchMatchesByActualUriAndRetainsMissingDocumentsAsPlaceholders() {
        fun record(key: String) = ImportRecord("test", true, "DSC1.ARW", "DSC1.ARW|100",
            456L, 567L, 100L, key, false)
        val batch = ImportBatch("test", 1L, TargetKind.SAF, "旅行", listOf(
            record(jpg), record(saf), record(saf), record(movie).copy(ok = false),
        ))
        val actual = record(jpg).asLocalPhoto().copy(name = "DSC1 (1).ARW")
        val result = batch.localItems(mapOf(jpg to actual))
        assertEquals(listOf(jpg, saf), result.map { it.key })
        assertEquals("DSC1 (1).ARW", result.first().name)
        assertEquals("DSC1.ARW", result.last().name)
        assertTrue(result.last().document)
        assertTrue(result.last().matches(AlbumFilter.RAW))
        assertFalse(result.last().matches(AlbumFilter.PHOTO))
        val preview = record(saf).copy(title = "DSC1_预览.jpg", isPreview = true).asLocalPhoto()
        assertTrue(preview.matches(AlbumFilter.PREVIEW))
        assertFalse(preview.raw)
    }

    @Test fun dateJumpUsesItemIndicesAndViewerOrderMatchesGrid() {
        val day = 86_400_000L
        val shot = LocalPhoto(jpg, "z.jpg", day, 4 * day, 50, "image/jpeg")
        val clip = LocalPhoto(movie, "clip_proxy_1.mp4", 3 * day, 4 * day, 200, "video/mp4")
        val other = LocalPhoto(saf, "a.jpg", day, 4 * day, 100, "image/jpeg")
        val all = listOf(clip, shot, other)
        assertTrue(clip.matches(AlbumFilter.PROXY))
        assertEquals(listOf(0, 2), albumDays(all, AlbumSort.TAKEN, true).map { it.headerIndex })
        assertEquals(listOf(0, 3), albumDays(all, AlbumSort.TAKEN, false).map { it.headerIndex })
        assertEquals(1, albumDays(all, AlbumSort.SAVED, false).size)
        assertEquals(listOf(movie, saf, jpg),
            albumDays(all, AlbumSort.NAME, false).flatMap { it.items }.map { it.key })
        assertEquals(listOf(movie, jpg, saf),
            albumDays(all, AlbumSort.SIZE, false).flatMap { it.items }.map { it.key })
    }
}
