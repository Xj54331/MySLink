package com.sonnyapp.device

import com.sonnyapp.core.dlna.DlnaItem
import com.sonnyapp.core.dlna.DlnaResource
import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MediaValidationTest {
    private fun original(title: String) = DlnaItem("key", title = title,
        resources = listOf(DlnaResource("http://camera/ORG_1")))
    private fun signature(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
    private fun ftyp(brand: String) = ByteArray(4) + ("ftyp" + brand).toByteArray()
    private val jpg = signature(0xff, 0xd8, 0xff, 0xe1)
    private val arw = signature(0x49, 0x49, 0x2a, 0)

    private fun checkValid(item: DlnaItem, bytes: ByteArray) {
        val saved = ByteArrayOutputStream()
        val out = ValidatingOutputStream(saved, item)
        // 模拟网络短读、单字节写和任意起点的切片，检查没有丢失或重复文件头。
        out.write(bytes.first().toInt())
        val buffer = ByteArray(7) + bytes + ByteArray(4)
        out.write(buffer, 8, bytes.size - 1)
        out.verify()
        out.verify()
        out.flush()
        assertArrayEquals(bytes, saved.toByteArray())
    }

    private fun reject(item: DlnaItem, bytes: ByteArray) {
        assertThrows(IOException::class.java) {
            val out = ValidatingOutputStream(ByteArrayOutputStream(), item)
            out.write(bytes)
            out.verify()
        }
    }

    @Test fun checksShortWritesAndRejectsEmptyAndHttpErrorPages() {
        val file = original("DSC0001.JPG")
        checkValid(file, jpg)
        reject(file, ByteArray(0))
        reject(file, signature(0xff, 0xd8))
        reject(file, "<html>camera busy</html>".toByteArray())
        reject(file, ByteArray(1024))
        reject(file, ftyp("MSNV"))
    }

    @Test fun jpegPreviewFromRawIsDistinctFromOriginal() {
        val preview = DlnaItem("preview", title = "DSC0001.ARW",
            resources = listOf(DlnaResource("http://camera/LRG_1", "DLNA.ORG_PN=JPEG_LRG")))
        checkValid(preview, jpg)
        reject(preview, arw)
        checkValid(original("DSC0001.ARW"), arw)
        reject(original("DSC0001.ARW"), jpg)
    }

    @Test fun detectsReaderFormatsIncludingOtherRawContainers() {
        checkValid(original("DSC.DNG"), signature(0x4d, 0x4d, 0, 42))
        checkValid(original("P.RW2"), signature(73, 73, 85, 0))
        checkValid(original("P.CR3"), ftyp("crx "))
        checkValid(original("P.RAF"), "FUJIFILMCCD-RAW ".toByteArray())
        checkValid(original("P.HIF"), ftyp("heix"))
        checkValid(original("P.HEIC"), ftyp("mif1"))
        checkValid(original("P.PNG"), signature(137, 80, 78, 71, 13, 10, 26, 10))
        checkValid(original("P.WEBP"), "RIFF----WEBP".toByteArray())
        reject(original("P.HIF"), ftyp("MSNV"))
    }

    @Test fun acceptsAvchdAndStandardTransportStreamButRejectsIsolatedSyncByte() {
        val file = original("00001.MTS")
        checkValid(file, ByteArray(576) { if (it % 192 == 4) 0x47 else 0 })
        checkValid(file, ByteArray(564) { if (it % 188 == 0) 0x47 else 0 })
        reject(file, ByteArray(600).apply { this[0] = 0x47 })
    }

    @Test fun recognisesSonyVideoAndQuicktimeWithoutFtyp() {
        for (brand in listOf("XAVC", "MSNV", "isom", "mp42")) {
            checkValid(original("C0001.MP4"), ftyp(brand) + ByteArray(1024))
        }
        checkValid(original("movie.mov"), ftyp("qt  "))
        checkValid(original("movie.mov"), ByteArray(4) + "mdat".toByteArray())
        checkValid(original("movie.avi"), "RIFF----AVI ".toByteArray())
        checkValid(original("movie.mkv"), signature(0x1a, 0x45, 0xdf, 0xa3))
        reject(original("movie.mp4"), ftyp("heic"))
        reject(original("movie.mp4"), jpg)
    }

    @Test fun rejectsInvalidLargeResponseDuringFirstWrite() {
        val saved = ByteArrayOutputStream()
        val out = ValidatingOutputStream(saved, original("DSC.ARW"))
        assertThrows(IOException::class.java) { out.write(ByteArray(16384)) }
        assertArrayEquals(ByteArray(0), saved.toByteArray())
    }
}
