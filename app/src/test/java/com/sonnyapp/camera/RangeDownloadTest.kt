package com.sonnyapp.camera

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.CancellationException

class RangeDownloadTest {
    private val content = ByteArray(1024 * 1024 + 67) { (it * 7 + it / 7919).toByte() }
    private val split = 312_379
    private val tag = "\"movie-v1\""
    private val output = ByteArrayOutputStream()
    private val diagnostics = mutableListOf<String>()
    private val progress = mutableListOf<Pair<Long, Long>>()
    private var requests = 0

    private class Reply(
        val status: Int, val bytes: ByteArray, val length: Long, val range: String? = null,
        val tag: String? = null, val timeout: Boolean = false, val encoding: String? = null,
    ) : HttpURLConnection(URI("http://camera.invalid/private-token").toURL()) {
        var ended = false
        var bodyOpened = false
        var modified: String? = null
        override fun connect() = Unit
        override fun disconnect() { ended = true }
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getHeaderField(name: String?) = when (name?.lowercase()) {
            "content-range" -> range
            "etag" -> tag
            "last-modified" -> modified
            "content-encoding" -> encoding
            else -> null
        }
        override fun getContentLengthLong() = length
        override fun getInputStream(): InputStream {
            bodyOpened = true
            return object : ByteArrayInputStream(bytes) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (timeout && available() == 0) throw SocketTimeoutException("sensitive-network-name")
                    return super.read(b, off, minOf(len, 21791))
                }
            }
        }
    }

    private fun first(validator: String? = tag, timeout: Boolean = false) =
        Reply(200, content.copyOf(split), content.size.toLong(), tag = validator, timeout = timeout)

    private fun tail(start: Int, end: Int = content.size, validator: String? = tag) =
        Reply(206, content.copyOfRange(start, end), (content.size - start).toLong(),
            "bytes $start-${content.lastIndex}/${content.size}", validator)

    private fun prefix() = Reply(206, content.copyOf(65536), 65536, "bytes 0-65535/${content.size}")

    private fun runCopy(vararg replies: Reply, active: () -> Unit = {}, sink: ByteArrayOutputStream = output): Long {
        var now = 0L
        return RangeDownload(
            open = {
                if (requests > 0) assertTrue(replies[requests - 1].ended)
                replies[requests++]
            },
            clock = { now += 8; now },
            note = { diagnostics.add(it) },
        ).copy(sink, active) { done, total -> progress.add(done to total) }
    }

    @Test fun normalPathMakesOneGetAndReportsFinalSize() {
        val reply = Reply(200, content, content.size.toLong())
        assertEquals(content.size.toLong(), runCopy(reply))
        assertEquals("GET", reply.requestMethod)
        assertEquals("identity", reply.getRequestProperty("Accept-Encoding"))
        assertNull(reply.getRequestProperty("Range"))
        assertNull(reply.getRequestProperty("If-Range"))
        assertTrue(reply.ended)
        assertArrayEquals(content, output.toByteArray())
        assertEquals(content.size.toLong() to content.size.toLong(), progress.last())
        assertTrue(diagnostics.single().contains("首包"))
    }

    @Test fun strongValidatorResumesFromExactCommittedOffsetAfterReadTimeout() {
        val next = tail(split)
        runCopy(first(timeout = true), next)
        assertEquals("bytes=$split-", next.getRequestProperty("Range"))
        assertEquals(tag, next.getRequestProperty("If-Range"))
        assertArrayEquals(content, output.toByteArray())
        assertTrue(progress.zipWithNext().all { (a, b) -> a.first <= b.first })
        assertTrue(progress.all { it.second == content.size.toLong() })
        assertFalse(diagnostics.any { it.contains("private-token") || it.contains("sensitive") || it.contains(tag) })
    }

    @Test fun weakValidatorUsesIndependentVerifiedPrefixBeforeAppending() {
        val check = prefix()
        val next = tail(split, validator = null)
        runCopy(first("W/$tag"), check, next)
        assertEquals("bytes=0-65535", check.getRequestProperty("Range"))
        assertNull(next.getRequestProperty("If-Range"))
        assertEquals("bytes=$split-", next.getRequestProperty("Range"))
        assertArrayEquals(content, output.toByteArray())
    }

    @Test fun changedPrefixNeverOpensTail() {
        val check = prefix()
        check.bytes[41000]++
        assertThrows(IOException::class.java) { runCopy(first(null), check) }
        assertEquals(2, requests)
        assertArrayEquals(content.copyOf(split), output.toByteArray())
    }

    @Test fun changedModificationDateAbortsEvenWithMatchingPrefix() {
        val initial = first(null).apply { modified = "Sat, 12 Dec 2026 21:22:01 GMT" }
        val check = prefix().apply { modified = "Sat, 12 Dec 2026 21:23:09 GMT" }
        assertThrows(IOException::class.java) { runCopy(initial, check) }
        assertFalse(check.bodyOpened)
        assertArrayEquals(content.copyOf(split), output.toByteArray())
    }

    @Test fun rejectsIgnoredRangeWrongOffsetTotalLengthEncodingOrWeakETagBeforeReading() {
        val valid = tail(split)
        val failed = listOf(
            Reply(200, content, content.size.toLong()),
            Reply(206, content, valid.length, "bytes 0-${content.lastIndex}/${content.size}", tag),
            Reply(206, content, valid.length, "bytes $split-${content.lastIndex}/*", tag),
            Reply(206, content, valid.length + 1, valid.range, tag),
            Reply(206, content, valid.length, valid.range, tag, encoding = "gzip"),
            Reply(206, content, valid.length, valid.range, "W/$tag"),
            Reply(206, content, valid.length, valid.range, null),
        )
        for ((index, bad) in failed.withIndex()) {
            requests = 0
            output.reset()
            assertThrows(IOException::class.java) { runCopy(first(), bad) }
            assertFalse("Bad response $index must be rejected before opening the body", bad.bodyOpened)
            assertTrue(bad.ended)
            assertArrayEquals(content.copyOf(split), output.toByteArray())
        }
    }

    @Test fun repeatedDropStopsAfterTwoRecoveredRequests() {
        val second = tail(split, split + 100)
        val third = tail(split + 100, split + 200)
        assertThrows(IOException::class.java) { runCopy(first(), second, third) }
        assertEquals("bytes=${split + 100}-", third.getRequestProperty("Range"))
        assertEquals(3, requests)
        assertArrayEquals(content.copyOf(split + 200), output.toByteArray())
    }

    @Test fun outputFailureIsNeverRetriedEvenWhenBlockPartiallyWritten() {
        val sink = object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (size() > 300_000) {
                    super.write(b, off, 1)
                    throw IOException("storage full")
                }
                super.write(b, off, len)
            }
        }
        val error = assertThrows(IOException::class.java) {
            runCopy(Reply(200, content, content.size.toLong(), tag = tag), sink = sink)
        }
        assertEquals("storage full", error.message)
        assertEquals(1, requests)
    }

    @Test fun cancellationBeforeRetryOpensNoConnection() {
        val original = first()
        assertThrows(CancellationException::class.java) {
            runCopy(original, active = { if (original.ended) throw CancellationException() })
        }
        assertEquals(1, requests)
    }

    @Test fun noResumeForSmallUnknownOrEarlyResponses() {
        for (reply in listOf(
            Reply(200, content.copyOf(split), 800_000),
            Reply(200, content.copyOf(split), -1, timeout = true),
            Reply(200, content.copyOf(1024), content.size.toLong()),
        )) {
            requests = 0
            assertThrows(IOException::class.java) { runCopy(reply) }
            assertEquals(1, requests)
        }
    }
}
