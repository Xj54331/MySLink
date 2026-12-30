package com.sonnyapp.device

import com.sonnyapp.core.dlna.DlnaItem
import com.sonnyapp.core.dlna.DlnaResource
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

internal val DlnaItem.mediaMime: String get() = when {
    !downloadIsOriginal -> "image/jpeg"
    isVideo -> when (extension) {
        "MOV" -> "video/quicktime"
        "AVI" -> "video/x-msvideo"
        "M2TS", "MTS" -> "video/mp2t"
        "MKV" -> "video/x-matroska"
        "MPG" -> "video/mpeg"
        "WEBM" -> "video/webm"
        "3GP" -> "video/3gpp"
        else -> "video/mp4"
    }
    else -> when (extension) {
        "ARW" -> "image/x-sony-arw"
        "SR2" -> "image/x-sony-sr2"
        "SRF" -> "image/x-sony-srf"
        "NEF" -> "image/x-nikon-nef"
        "DNG" -> "image/x-adobe-dng"
        "CR2", "CR3" -> "image/x-canon-${extension.lowercase()}"
        "RW2" -> "image/x-panasonic-rw2"
        "RAF" -> "image/x-fuji-raf"
        "ORF" -> "image/x-olympus-orf"
        "RAW" -> "image/x-raw"
        "HIF", "HEIF", "HEIC" -> "image/heif"
        "PNG" -> "image/png"
        "WEBP" -> "image/webp"
        else -> "image/jpeg"
    }
}

internal fun sourceKey(value: String): String = UUID.nameUUIDFromBytes(value.toByteArray()).toString()

internal fun DlnaItem.resumeKey(camera: String) =
    sourceKey("$camera|${if (date.isBlank() || originalSize < 1) id else ""}|$title|$date|$originalSize|$downloadIsOriginal")

internal fun wiredItem(session: String, path: String, name: String, bytes: Long, time: Long): DlnaItem? {
    val title = name.substringAfterLast('/').substringAfterLast('\\')
    val id = sourceKey("$path|$title|$bytes|$time")
    val date = if (time <= 0L) "" else Instant.ofEpochMilli(time)
        .atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"))
    val item = DlnaItem(id = id, title = title, date = date)
    if (!item.isRaw && !item.isVideo && item.extension !in
        setOf("JPG", "JPEG", "HEIC", "HIF", "HEIF", "PNG", "WEBP")) return null
    val base = "wired://$session"
    val thumbnail = "$base/TN_$id"
    return item.copy(resources = listOf(
        DlnaResource("$base/ORG_$id", sizeBytes = bytes),
        DlnaResource(thumbnail, "DLNA.ORG_PN=JPEG_TN"),
        DlnaResource(if (item.isRaw || item.isVideo) thumbnail else "$base/LRG_$id", "DLNA.ORG_PN=JPEG_LRG"),
    ))
}

internal inline fun copyChunks(
    input: java.io.InputStream,
    output: java.io.OutputStream,
    progress: (Long) -> Unit,
): Long {
    val buffer = ByteArray(256 * 1024)
    var total = 0L
    while (true) {
        val n = input.read(buffer)
        if (n < 0) return total
        if (n == 0) throw java.io.IOException("文件读取中断")
        output.write(buffer, 0, n)
        total += n
        progress(total)
    }
}
