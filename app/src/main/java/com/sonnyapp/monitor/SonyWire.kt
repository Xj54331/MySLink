package com.sonnyapp.monitor

import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URL
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/** The DD, RPC and stream may use different ports, but must belong to the same camera. */
internal fun cameraUrl(value: String, host: String): URL {
    val uri = URI(value)
    val octets = host.split('.').map { part -> part.toInt().also { require(it in 0..255 && it.toString() == part) } }
    require(octets.size == 4)
    require(octets[0] == 10 || (octets[0] == 172 && octets[1] in 16..31) ||
        (octets[0] == 192 && octets[1] == 168) || (octets[0] == 169 && octets[1] == 254))
    require(uri.scheme == "http" && uri.host == host && uri.userInfo == null && uri.fragment == null)
    return uri.toURL()
}

internal data class RemoteCamera(val name: String, val endpoint: URL)

internal fun parseCamera(xml: String, location: URL): RemoteCamera? {
    // Reject DTDs even on Android readers which do not implement disallow-doctype-decl.
    require(!xml.contains("<!DOCTYPE", ignoreCase = true) && !xml.contains('\u0000'))
    val builder = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        isExpandEntityReferences = false
    }.newDocumentBuilder()
    builder.setEntityResolver { _, _ -> throw IOException("不支持外部实体") }
    val device = builder.parse(org.xml.sax.InputSource(xml.reader())).documentElement
    fun Element.text(tag: String) =
        getElementsByTagNameNS("*", tag).item(0)?.textContent?.trim().orEmpty()
    val list = device.getElementsByTagNameNS("*", "X_ScalarWebAPI_Service")
    for (i in 0 until list.length) {
        val service = list.item(i) as Element
        if (service.text("X_ScalarWebAPI_ServiceType") != "camera") continue
        val url = service.text("X_ScalarWebAPI_ActionList_URL").trimEnd('/')
        if (url.isBlank()) continue
        val endpoint = cameraUrl(URL(location, "$url/camera").toString(), location.host)
        val name = device.text("friendlyName").take(48).ifBlank { "Sony" }
        return RemoteCamera(name, endpoint)
    }
    return null
}

/**
 * HttpURLConnection removes HTTP chunk boundaries. The Sony container still has a
 * common header (8), payload header (128), payload and up to 255 bytes of padding.
 * A metadata packet is consumed in full, never passed to BitmapFactory.
 */
internal class LiveFrames(input: InputStream) {
    private val reader = DataInputStream(input)
    private val header = ByteArray(136)
    private val discard = ByteArray(4096)
    private var pendingSkip = 0
    private fun u(index: Int) = header[index].toInt() and 255
    // These refer to the last returned JPEG, never a skipped metadata packet.
    private var lastSequence = 0
    private var lastTimestamp = 0L
    val sequence: Int get() = lastSequence
    val timestampMs: Long get() = lastTimestamp

    fun next(): ByteArray {
        repeat(32) {
            // Some bodies send a JPEG followed by stale bytes in the same container.
            // Drain those and the declared padding only on the next call. A late TCP
            // segment carrying just the tail must not delay an already complete image.
            while (pendingSkip > 0) {
                val n = minOf(pendingSkip, discard.size)
                reader.readFully(discard, 0, n)
                pendingSkip -= n
            }
            reader.readFully(header)
            if (u(0) != 255 || u(8) != 0x24 || u(9) != 0x35 || u(10) != 0x68 || u(11) != 0x79)
                throw IOException("取景帧头无效")
            val count = (u(12) shl 16) or (u(13) shl 8) or u(14)
            if (count > 4 * 1024 * 1024) throw IOException("取景帧过大")
            pendingSkip = count + u(15)
            if (u(1) != 1 || count < 4) return@repeat
            val jpeg = ByteArray(count)
            val scan = JpegBoundary()
            var filled = 0
            while (filled < count) {
                val n = reader.read(jpeg, filled, count - filled)
                if (n <= 0) throw EOFException("取景帧传输中断")
                filled += n
                pendingSkip -= n
                if (filled < 2) continue
                if (jpeg[0] != 0xff.toByte() || jpeg[1] != 0xd8.toByte()) break
                val end = scan.end(jpeg, filled)
                if (end < 0) continue
                lastSequence = (u(2) shl 8) or u(3)
                lastTimestamp = (u(4).toLong() shl 24) or (u(5).toLong() shl 16) or
                    (u(6).toLong() shl 8) or u(7).toLong()
                return if (end == count) jpeg else jpeg.copyOf(end)
            }
        }
        throw IOException("未收到取景图像")
    }
}

/** Incremental marker walk. Segment lengths skip embedded EXIF thumbnails and comments. */
private class JpegBoundary {
    private var cursor = 2

    fun end(data: ByteArray, filled: Int): Int {
        while (cursor + 1 < filled) {
            if (data[cursor] != 0xff.toByte()) {
                cursor++
                continue
            }
            when (data[cursor + 1].toInt() and 255) {
                0xd9 -> return cursor + 2
                0xff -> cursor++
                0x00, 0x01, in 0xd0..0xd8 -> cursor += 2
                else -> {
                    if (cursor + 3 >= filled) return -1
                    val length = ((data[cursor + 2].toInt() and 255) shl 8) or
                        (data[cursor + 3].toInt() and 255)
                    cursor += 2 + length
                }
            }
        }
        return -1
    }
}
