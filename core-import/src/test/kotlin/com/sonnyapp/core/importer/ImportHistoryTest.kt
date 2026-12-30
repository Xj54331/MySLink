package com.sonnyapp.core.importer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 批次历史：落盘、重载、去重、删除回收。 */
class ImportHistoryTest {

    @Test
    fun `迟到的断线记录不能覆盖已经保存的照片`() {
        val history = ImportHistory(MemStore())
        history.add(rec("batch", "photo"))
        history.add(rec("batch", "photo", ok = false))
        assertEquals(1, history.batch("batch")!!.successCount)
        assertEquals(0, history.batch("batch")!!.failedCount)
    }

    private class MemStore : ImportHistory.Store {
        var text = ""
        var writes = 0
        override fun read(): String = text
        override fun write(text: String) {
            this.text = text
            writes++
        }
    }

    private fun rec(
        batch: String,
        key: String,
        ok: Boolean = true,
        uri: String = "content://media/1",
        taken: Long = 0L,
        at: Long = 1_000L,
    ) = ImportRecord(
        batchId = batch,
        ok = ok,
        title = key.substringBefore('|'),
        sourceKey = key,
        takenAt = taken,
        importedAt = at,
        bytes = 1000,
        uri = uri,
        isPreview = false,
        reason = if (ok) "" else "网络中断",
    )

    @Test
    fun `写入后重新加载能读回同一条结果`() {
        val store = MemStore()
        val h = ImportHistory(store)
        h.startBatch("b1", 500L, TargetKind.MEDIASTORE, "相册 · Pictures/SonnyLink")
        h.add(rec("b1", "DSC1.JPG|1000", uri = "content://media/1"))
        h.add(rec("b1", "DSC2.JPG|2000", ok = false))

        val reloaded = ImportHistory(store)
        val batch = reloaded.batch("b1")
        assertEquals(2, batch!!.records.size)
        assertEquals(1, batch.successCount)
        assertEquals(1, batch.failedCount)
        assertEquals("content://media/1", batch.succeeded.first().uri)
        assertEquals("网络中断", batch.failed.first().reason)
        assertEquals("DSC1.JPG", batch.succeeded.first().title)
        assertEquals(1_000L, batch.totalBytes)
    }

    @Test
    fun `最近一次导入取最新的有结果批次`() {
        val store = MemStore()
        val h = ImportHistory(store)
        h.startBatch("old", 100L, TargetKind.MEDIASTORE, "相册")
        h.add(rec("old", "A.JPG|1"))
        h.startBatch("new", 200L, TargetKind.SAF, "相机精选")
        h.add(rec("new", "B.JPG|2"))
        h.startBatch("empty", 300L, TargetKind.MEDIASTORE, "相册") // 空提交不算

        assertEquals("new", h.latest()!!.id)
        assertEquals("相机精选", h.latest()!!.containerLabel)
    }

    @Test
    fun `同批次同来源成功记录只保留一条`() {
        val store = MemStore()
        val h = ImportHistory(store)
        h.startBatch("b", 1L, TargetKind.MEDIASTORE, "相册")
        h.add(rec("b", "A.JPG|1", uri = "uri1"))
        h.add(rec("b", "A.JPG|1", uri = "uri2"))
        assertEquals(1, h.batch("b")!!.records.size)
        assertEquals("uri1", h.batch("b")!!.succeeded.first().uri)
    }

    @Test
    fun `失败记录在重试成功后被替换`() {
        val store = MemStore()
        val h = ImportHistory(store)
        h.startBatch("b", 1L, TargetKind.MEDIASTORE, "相册")
        h.add(rec("b", "A.JPG|1", ok = false))
        h.add(rec("b", "A.JPG|1", ok = true, uri = "uri-ok"))
        val batch = h.batch("b")!!
        assertEquals(1, batch.records.size)
        assertTrue(batch.records.first().ok)
    }

    @Test
    fun `删除文件后回收对应记录但保留同名其他记录`() {
        val store = MemStore()
        val h = ImportHistory(store)
        h.startBatch("b", 1L, TargetKind.MEDIASTORE, "相册")
        h.add(rec("b", "DSC1.JPG|1", uri = "uri-jpg"))
        h.add(rec("b", "DSC1.ARW|2", uri = "uri-raw-preview"))
        h.removeByUri("uri-raw-preview")
        val batch = h.batch("b")!!
        assertEquals(1, batch.records.size)
        assertEquals("uri-jpg", batch.records.first().uri)
        assertTrue(batch.records.first().ok)
    }

    @Test
    fun `未导入过的来源键返回 false`() {
        val h = ImportHistory(MemStore())
        assertFalse(h.wasImported("nope|1"))
        h.startBatch("b", 1L, TargetKind.MEDIASTORE, "相册")
        h.add(rec("b", "yes|1"))
        assertTrue(h.wasImported("yes|1"))
        assertFalse(h.wasImported("yes|2"))
    }

    @Test
    fun `空历史没有最近批次`() {
        assertNull(ImportHistory(MemStore()).latest())
    }
}
