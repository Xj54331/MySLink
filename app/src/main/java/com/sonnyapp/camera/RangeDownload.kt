package com.sonnyapp.camera

import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection

/**
 * One transfer only. No cached link or partial output survives this call. New connections
 * must be opened by the caller on the same Android Network as the first GET.
 */
internal class RangeDownload(
    private val open: () -> HttpURLConnection,
    private val clock: () -> Long,
    private val note: (String) -> Unit,
) {
    fun copy(out: OutputStream, checkActive: () -> Unit, onProgress: (Long, Long) -> Unit): Long {
        val start = clock()
        val buffer = ByteArray(BLOCK)
        var prefix: ByteArray? = null
        var tag: String? = null
        var headersMs: Long? = null
        var firstByteMs: Long? = null
        var reportedAt = start
        var total = -1L
        var done = 0L
        var retries = 0
        var finished = false
        var lastModified: String? = null
        try {
            while (true) {
                checkActive()
                val offset = done
                val range = if (offset > 0) "bytes=$offset-" else null
                var interruption: IOException? = null
                request(range, tag) { connection ->
                    if (range == null) {
                        if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                            throw IOException("相机返回 HTTP ${connection.responseCode}")
                        }
                        reportedAt = clock()
                        headersMs = reportedAt - start
                        total = connection.contentLengthLong
                        if (total >= LARGE && connection.identityEncoding()) {
                            tag = connection.strongTag()
                            lastModified = connection.getHeaderField("Last-Modified")
                            if (tag == null) prefix = ByteArray(BLOCK)
                        }
                    } else {
                        validate(connection, offset, total - 1, total, tag, lastModified)
                    }
                    val input = connection.inputStream
                    try {
                        while (true) {
                            checkActive()
                            // Only failures from input.read may trigger a Range request. A sink
                            // can throw after writing part of a block; that offset is unknowable.
                            val n = try {
                                input.read(buffer)
                            } catch (failure: IOException) {
                                interruption = failure
                                break
                            }
                            if (n <= 0) {
                                if (n == 0 || total >= 0 && done < total) {
                                    interruption = EOFException("相机提前结束传输")
                                }
                                break
                            }
                            checkActive()
                            if (total >= 0 && n > total - done) throw IOException("相机返回数据超过声明长度")
                            if (firstByteMs == null) firstByteMs = clock() - start
                            if (done < BLOCK) {
                                prefix?.let { buffer.copyInto(it, done.toInt(), 0, minOf(n, BLOCK - done.toInt())) }
                            }
                            out.write(buffer, 0, n)
                            done += n
                            val now = clock()
                            if (now - reportedAt >= 200) {
                                onProgress(done, total)
                                reportedAt = now
                            }
                        }
                    } finally {
                        if (interruption == null) input.close() else runCatching { input.close() }
                    }
                }
                val failure = interruption ?: break
                checkActive()
                if (retries >= MAX_TRIES || done < MIN_OFFSET || done >= total || (tag == null && prefix == null)) {
                    throw IOException("相机读取中断 · ${failure.javaClass.simpleName}", failure)
                }
                retries++
                note("Wi-Fi 读取中断 · 第 $retries 次尝试补传 · $done/$total B")
                if (tag == null) {
                    tag = verifyPrefix(checkNotNull(prefix), total, buffer, checkActive, lastModified)
                }
            }
            checkActive()
            out.flush()
            onProgress(done, total)
            finished = true
            return done
        } finally {
            val status = if (finished) "完成" else "未完成"
            note("Wi-Fi 传输$status · 响应头 ${headersMs ?: "—"} ms · 首包 ${firstByteMs ?: "—"} ms" +
                " · 共 ${clock() - start} ms · $done B · 补传尝试 $retries 次")
        }
    }

    private fun verifyPrefix(
        expected: ByteArray, total: Long, buffer: ByteArray, checkActive: () -> Unit, lastModified: String?,
    ): String? {
        checkActive()
        return request("bytes=0-${BLOCK - 1}", null) { connection ->
            validate(connection, 0L, BLOCK - 1L, total, null, lastModified)
            connection.inputStream.use { input ->
                var count = 0
                while (count < BLOCK) {
                    checkActive()
                    val n = input.read(buffer, count, BLOCK - count)
                    if (n <= 0) throw EOFException("补传前缀不完整")
                    count += n
                }
                if (!buffer.contentEquals(expected) || input.read() != -1) {
                    throw IOException("补传前缀与已接收文件不一致")
                }
            }
            connection.strongTag()
        }
    }

    private inline fun <T> request(range: String?, tag: String?, read: (HttpURLConnection) -> T): T {
        val connection = open()
        try {
            connection.connectTimeout = 8000
            connection.readTimeout = 15000
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (range != null) {
                connection.setRequestProperty("Range", range)
                if (tag != null) connection.setRequestProperty("If-Range", tag)
            }
            return read(connection)
        } finally {
            connection.disconnect()
        }
    }

    private fun validate(
        connection: HttpURLConnection, start: Long, end: Long, total: Long, tag: String?, lastModified: String?,
    ) {
        val status = connection.responseCode
        if (status != HttpURLConnection.HTTP_PARTIAL) throw IOException("相机未接受补传 · HTTP $status")
        val expected = "bytes $start-$end/$total"
        val range = connection.getHeaderField("Content-Range")?.trim()
        if (!expected.equals(range, ignoreCase = true) || connection.contentLengthLong != end - start + 1 ||
            !connection.identityEncoding()) {
            throw IOException("相机返回的补传区间或长度不符")
        }
        val modified = connection.getHeaderField("Last-Modified")
        if ((tag != null && connection.strongTag() != tag) ||
            (lastModified != null && modified != null && modified != lastModified)) {
            throw IOException("相机文件标识已变化，停止补传")
        }
    }

    private fun HttpURLConnection.strongTag(): String? =
        getHeaderField("ETag")?.trim()?.takeIf { STRONG_TAG.matches(it) }

    private fun HttpURLConnection.identityEncoding() =
        contentEncoding == null || contentEncoding.equals("identity", ignoreCase = true)

    private companion object {
        const val BLOCK = 64 * 1024
        const val LARGE = 1024 * 1024
        const val MIN_OFFSET = 256 * 1024
        const val MAX_TRIES = 2
        val STRONG_TAG = Regex("\"[!#-~]+\"")
    }
}
