package com.sonnyapp.device

import com.sonnyapp.core.dlna.DlnaItem
import java.io.IOException
import java.io.OutputStream

/**
 * 边写边检查文件头，不增加第二次读盘，也不改变已写字节数、进度或流的所有权。
 * 写入目标仍是未发布文件；调用者必须在发布前调用 [verify]，异常时清理该目标。
 * 只验证文件类型，完整性仍由写入端核对实际长度。
 */
class ValidatingOutputStream(
    private val out: OutputStream,
    private val item: DlnaItem,
) : OutputStream() {
    // 可容纳 188 字节的 TS 或带 4 字节时间戳的 192 字节 AVCHD 的三个同步字节。
    private val prefix = ByteArray(400)
    private var count = 0
    private var verified = false

    override fun write(b: Int) {
        if (!verified) {
            if (count < prefix.size) prefix[count++] = b.toByte()
            if (count == prefix.size) verify()
        }
        out.write(b)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (off < 0 || len < 0 || off > b.size - len) throw IndexOutOfBoundsException()
        if (!verified) {
            val n = minOf(len, prefix.size - count)
            b.copyInto(prefix, count, off, off + n)
            count += n
            if (count == prefix.size) verify()
        }
        out.write(b, off, len)
    }

    override fun flush() = out.flush()
    override fun close() = out.close()

    @Throws(IOException::class)
    fun verify() {
        if (verified) return
        val actual = identify(prefix, count)
        val expected = when {
            item.isVideo -> Format.VIDEO
            // 有转码资源、无原文件时，ImportManager 将保存为 *_预览.jpg。
            !item.downloadIsOriginal && item.bestDownloadUrl != null -> Format.JPEG
            item.isRaw -> Format.RAW
            item.extension in setOf("HIF", "HEIF", "HEIC") -> Format.HEIF
            item.extension == "PNG" -> Format.PNG
            item.extension == "WEBP" -> Format.WEBP
            else -> Format.JPEG
        }
        if (actual != expected) {
            throw IOException("文件头不匹配，预期" + expected.label + "，收到" + actual.label + "。请重试导入")
        }
        verified = true
    }
}

private enum class Format(val label: String) {
    JPEG("JPEG"), HEIF("HEIF"), PNG("PNG"), WEBP("WebP"),
    RAW("RAW 原片"), VIDEO("视频"), UNKNOWN("无法识别的内容"),
}

private fun identify(bytes: ByteArray, count: Int): Format {
    fun u(i: Int) = if (i < count) bytes[i].toInt() and 255 else -1
    fun at(i: Int, text: String): Boolean =
        i + text.length <= count && text.indices.all { u(i + it) == text[it].code }
    fun sync(start: Int, stride: Int): Boolean =
        u(start) == 0x47 && u(start + stride) == 0x47 &&
            (count <= start + 2 * stride || u(start + 2 * stride) == 0x47)

    if (u(0) == 0xff && u(1) == 0xd8 && u(2) == 0xff) return Format.JPEG
    if (at(0, "\u0089PNG\r\n\u001a\n")) return Format.PNG
    if (at(0, "RIFF") && at(8, "WEBP")) return Format.WEBP

    // Sony ARW / SRF / SR2、NEF、DNG、CR2 等使用 TIFF 大小端标识。
    if (at(0, "II*\u0000") || at(0, "MM\u0000*") ||
        at(0, "II+\u0000") || at(0, "MM\u0000+") ||
        at(0, "IIU\u0000") || at(0, "IIRO") || at(0, "IIRS") ||
        at(0, "MMOR") || at(0, "FUJIFILMCCD-RAW")) return Format.RAW

    if (count >= 12 && at(4, "ftyp")) {
        // Sony 相机使用多种 MP4 brand，包括 XAVC、MSNV；不要只允许 isom/mp42。
        return when (String(bytes, 8, 4, Charsets.US_ASCII)) {
            "heic", "heix", "hevc", "hevx", "heim", "heis", "hevm", "hevs",
            "mif1", "msf1", "avif", "avis" -> Format.HEIF
            "crx ", "cr3 " -> Format.RAW
            else -> Format.VIDEO
        }
    }
    if (at(4, "moov") || at(4, "mdat") || at(4, "wide") || at(4, "free") ||
        at(4, "skip") || at(4, "styp") || at(4, "moof") ||
        (at(0, "RIFF") && (at(8, "AVI ") || at(8, "AVIX"))) ||
        at(0, "\u001aE\u00df\u00a3") ||
        (u(0) == 0 && u(1) == 0 && u(2) == 1 && u(3) in 0xb0..0xef) ||
        sync(0, 188) || sync(4, 192)) return Format.VIDEO
    return Format.UNKNOWN
}
