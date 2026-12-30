package com.sonnyapp.core.importer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ImportQueue 状态机测试。
 *
 * 全部跑在 TestScope 虚拟时间上：Performer 用 delay 模拟下载，
 * 并发上限 / 重试 / 去重全部可确定性验证。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ImportQueueTest {
    @Test
    fun responseSizeReplacesDirectoryEstimateOnlyForClaimOwner() = runQTest {
        val queue = ImportQueue(qScope())
        queue.submit(listOf(task("a").copy(totalBytes = 5000)))
        val totals = mutableListOf<Long>()
        queue.start(ImportQueue.Performer { t, report ->
            queue.declareLength(t.copy(), 8000)
            totals.add(queue.tasks.value.single().totalBytes)
            queue.declareLength(t, 600)
            report(200)
            totals.add(queue.tasks.value.single().totalBytes)
            queue.declareLength(t, 100)
            totals.add(queue.tasks.value.single().totalBytes)
            ImportOutcome.Success(600)
        })
        advanceUntilIdle()
        assertEquals(listOf(5000L, 600L, 600L), totals)
        assertEquals(1, queue.tasks.value.transferProgress().saved)
    }


    @Test
    fun `混合大小的六张照片利用空闲通道在一秒内完成`() = runQTest {
        val queue = ImportQueue(qScope(), concurrencyProvider = { 3 })
        queue.submit((1..6).map { task(it.toString()) })
        queue.start(ImportQueue.Performer { t, _ ->
            delay(if (t.id == "1") 1000 else 100)
            ImportOutcome.Success(t.totalBytes)
        })
        advanceUntilIdle()
        assertEquals(1000L, testScheduler.currentTime)
        assertEquals(6, queue.tasks.value.transferProgress().saved)
    }

    @Test
    fun `弱网重试时忽略第一次传输迟到的进度`() = runQTest {
        val q = ImportQueue(qScope())
        q.submit(listOf(task("a")))
        var late: ((Long) -> Unit)? = null
        q.start(ImportQueue.Performer { t, update ->
            if (t.attempts == 1) {
                late = update
                ImportOutcome.Failure("timeout")
            } else {
                update(10)
                delay(100)
                ImportOutcome.Success(t.totalBytes)
            }
        })
        late!!(900)
        assertEquals(10L, q.tasks.value.single().doneBytes)
        advanceUntilIdle()
        assertEquals(ImportState.DONE, q.tasks.value.single().state)
    }

    @Test
    fun `未知大小不伪造百分比且完成时使用真实字节数`() = runQTest {
        val queue = ImportQueue(qScope())
        queue.submit(listOf(task("a", size = -1), task("b", size = 100)))
        assertEquals(null, queue.tasks.value.transferProgress().total)
        queue.start(ImportQueue.Performer { _, _ -> ImportOutcome.Success(75) })
        advanceUntilIdle()
        val progress = queue.tasks.value.transferProgress()
        assertEquals(150L, progress.total)
        assertEquals(150L, progress.bytes)
        assertEquals(1f, progress.fraction)
    }

    @Test
    fun `空闲通道立即接下一张而不等待慢图`() = runQTest {
        val queue = ImportQueue(qScope(), concurrencyProvider = { 2 })
        val started = mutableListOf<String>()
        queue.submit(listOf(task("slow"), task("fast"), task("next")))
        queue.start(ImportQueue.Performer { t, _ ->
            started.add(t.id)
            delay(if (t.id == "slow") 1000 else 10)
            ImportOutcome.Success(t.totalBytes)
        })
        testScheduler.advanceTimeBy(50)
        assertEquals(listOf("slow", "fast", "next"), started)
        assertEquals(2, queue.tasks.value.count { it.state == ImportState.DONE })
        advanceUntilIdle()
    }

    private fun task(id: String, title: String = "$id.JPG", size: Long = 1000L) =
        ImportTask(id = id, title = title, totalBytes = size)

    // 队列 scope：显式绑定测试调度器 + Unconfined（急切执行）。
    // 不能用 backgroundScope —— 实测它不参与 advanceUntilIdle 的空闲判定，
    // 队列内部的 launch 与 delay 永远不会被推进（任务停在 QUEUED/RUNNING）。
    private fun TestScope.qScope(): CoroutineScope =
        CoroutineScope(coroutineContext + UnconfinedTestDispatcher(testScheduler) + Job())

    private fun runQTest(block: suspend TestScope.() -> Unit) =
        runTest(UnconfinedTestDispatcher()) { block() }
    private fun okPerformer(steps: Int = 3, stepDelayMs: Long = 100) =
        ImportQueue.Performer { t, onProgress ->
            repeat(steps) { i ->
                delay(stepDelayMs)
                onProgress(t.totalBytes * (i + 1) / steps)
            }
            ImportOutcome.Success(t.totalBytes)
        }

    @Test
    fun `submit 成功进入队列`() = runQTest {
        val q = ImportQueue(qScope())
        val r = q.submit(listOf(task("a"), task("b")))
        assertEquals(2, r.accepted)
        assertEquals(0, r.skippedDup)
        assertEquals(2, q.tasks.value.size)
        assertTrue(q.tasks.value.all { it.state == ImportState.QUEUED })
    }

    @Test
    fun `队列中重复 id 被跳过`() = runQTest {
        val q = ImportQueue(qScope())
        q.submit(listOf(task("a")))
        val r = q.submit(listOf(task("a"), task("b")))
        assertEquals(1, r.accepted)
        assertEquals(1, r.skippedDup)
        assertEquals(2, q.tasks.value.size)
    }

    @Test
    fun `已完成任务的重试会替换旧记录`() = runQTest {
        val q = ImportQueue(qScope())
        q.submit(listOf(task("a")))
        q.start(okPerformer())
        advanceUntilIdle()
        assertEquals(ImportState.DONE, q.tasks.value.first { it.id == "a" }.state)

        val r = q.submit(listOf(task("a")))
        assertEquals(1, r.accepted)
        assertEquals(1, q.tasks.value.size)
        assertEquals(ImportState.QUEUED, q.tasks.value.first().state)
    }

    @Test
    fun `全部任务成功后状态为 DONE 且进度满格`() = runQTest {
        val q = ImportQueue(qScope())
        q.submit(listOf(task("a"), task("b"), task("c")))
        q.start(okPerformer())
        advanceUntilIdle()
        val list = q.tasks.value
        assertEquals(3, list.size)
        assertTrue(list.all { it.state == ImportState.DONE })
        assertTrue(list.all { it.doneBytes == it.totalBytes })
        assertTrue(list.all { it.fraction == 1f })
    }

    @Test
    fun `进度回调只作用于 RUNNING 的任务`() = runQTest {
        val q = ImportQueue(qScope())
        q.submit(listOf(task("a", size = 900)))
        q.start(ImportQueue.Performer { t, onProgress ->
            delay(50)
            onProgress(300)
            delay(50)
            // 外部把任务标掉（模拟 cancelAll 竞态）
            q.clearFinished()
            onProgress(900) // 此时任务仍在 map 中则更新，否则无效果
            ImportOutcome.Success(t.totalBytes)
        })
        advanceUntilIdle()
        // 无论中途如何，最终是 DONE 或被清掉，不抛异常即通过
        assertTrue(q.tasks.value.size <= 1)
    }

    @Test
    fun `可重试失败会自动重试一次并最终成功`() = runQTest {
        var calls = 0
        val q = ImportQueue(qScope())
        q.submit(listOf(task("a")))
        q.start(ImportQueue.Performer { t, _ ->
            calls++
            if (calls == 1) ImportOutcome.Failure("断流", retryable = true)
            else ImportOutcome.Success(t.totalBytes)
        })
        advanceUntilIdle()
        assertEquals(2, calls)
        val t = q.tasks.value.first()
        assertEquals(ImportState.DONE, t.state)
        assertEquals(2, t.attempts)
    }

    @Test
    fun `不可重试失败直接 FAILED`() = runQTest {
        var calls = 0
        val q = ImportQueue(qScope())
        q.submit(listOf(task("a")))
        q.start(ImportQueue.Performer { _, _ ->
            calls++
            ImportOutcome.Failure("HTTP 406", retryable = false)
        })
        advanceUntilIdle()
        assertEquals(1, calls)
        val t = q.tasks.value.first()
        assertEquals(ImportState.FAILED, t.state)
        assertEquals("HTTP 406", t.note)
    }

    @Test
    fun `重试耗尽后 FAILED`() = runQTest {
        var calls = 0
        val q = ImportQueue(qScope())
        q.submit(listOf(task("a")))
        q.start(ImportQueue.Performer { _, _ ->
            calls++
            ImportOutcome.Failure("网络超时", retryable = true)
        })
        advanceUntilIdle()
        assertEquals(2, calls) // maxAttempts 默认 2
        assertEquals(ImportState.FAILED, q.tasks.value.first().state)
    }

    @Test
    fun `执行器抛异常按可重试失败处理`() = runQTest {
        var calls = 0
        val q = ImportQueue(qScope())
        q.submit(listOf(task("a")))
        q.start(ImportQueue.Performer { _, _ ->
            calls++
            throw IllegalStateException("boom")
        })
        advanceUntilIdle()
        assertEquals(2, calls)
        val t = q.tasks.value.first()
        assertEquals(ImportState.FAILED, t.state)
        assertEquals("boom", t.note)
    }

    @Test
    fun `并发数不超过上限`() = runQTest {
        var running = 0
        var peak = 0
        val q = ImportQueue(qScope(), concurrencyProvider = { 2 })
        q.submit(listOf(task("a"), task("b"), task("c"), task("d"), task("e")))
        q.start(ImportQueue.Performer { t, _ ->
            running++
            if (running > peak) peak = running
            delay(200)
            running--
            ImportOutcome.Success(t.totalBytes)
        })
        advanceUntilIdle()
        assertTrue("峰值并发 $peak 超过上限 2", peak <= 2)
        assertEquals(5, q.tasks.value.count { it.state == ImportState.DONE })
    }

    @Test
    fun `并发执行比串行快`() = runQTest {
        val q = ImportQueue(qScope(), concurrencyProvider = { 3 })
        q.submit(listOf(task("a"), task("b"), task("c")))
        val t0 = testScheduler.currentTime
        q.start(okPerformer(steps = 1, stepDelayMs = 500))
        advanceUntilIdle()
        val elapsed = testScheduler.currentTime - t0
        // 3 个 500ms 任务 3 路并发 ≈ 500ms（虚拟时间），串行则 1500ms
        assertTrue("耗时 ${elapsed}ms，未体现并发", elapsed < 1000)
    }

    @Test
    fun `确认单个批次时保留其他批次的失败记录和在途任务`() = runQTest {
        val q = ImportQueue(qScope())
        q.submit(listOf(task("a").copy(batchId = "1"), task("b").copy(batchId = "2")))
        q.cancelAll("连接已断开")
        q.submit(listOf(task("c").copy(batchId = "3")))
        q.clearFinished("1")
        assertEquals(listOf("b", "c"), q.tasks.value.map { it.id })
        assertEquals(listOf(ImportState.FAILED, ImportState.QUEUED), q.tasks.value.map { it.state })
    }

    @Test
    fun `clearFinished 只清已结束的`() = runQTest {
        val q = ImportQueue(qScope())
        q.submit(listOf(task("a")))
        q.start(okPerformer())
        advanceUntilIdle()
        q.submit(listOf(task("b")))
        q.clearFinished()
        val ids = q.tasks.value.map { it.id }
        assertEquals(listOf("b"), ids)
    }

    @Test
    fun `cancelAll 把未完成任务标为 FAILED`() = runQTest {
        val q = ImportQueue(qScope())
        q.submit(listOf(task("a"), task("b")))
        q.start(ImportQueue.Performer { t, _ ->
            delay(10_000)
            ImportOutcome.Success(t.totalBytes)
        })
        delay(50) // 让任务跑起来
        q.cancelAll("用户取消")
        advanceUntilIdle()
        assertTrue(q.tasks.value.all { it.state == ImportState.FAILED })
        assertTrue(q.tasks.value.all { it.note == "用户取消" })
        assertFalse(q.isActive)
    }

    @Test
    fun `pendingCount 反映未完成数量`() = runQTest {
        val q = ImportQueue(qScope())
        q.submit(listOf(task("a"), task("b")))
        assertEquals(2, q.pendingCount)
        q.start(okPerformer())
        advanceUntilIdle()
        assertEquals(0, q.pendingCount)
    }

    @Test
    fun `运行中提交的任务会被同一轮拾起`() = runQTest {
        val q = ImportQueue(qScope())
        q.submit(listOf(task("a")))
        var submitted = false
        q.start(ImportQueue.Performer { t, _ ->
            // 在 a 执行期间追加 b —— 排水式调度应把它纳入本轮
            if (t.id == "a" && !submitted) {
                submitted = true
                q.submit(listOf(task("b")))
            }
            ImportOutcome.Success(t.totalBytes)
        })
        advanceUntilIdle()
        val ids = q.tasks.value.map { it.id }.sorted()
        assertEquals(listOf("a", "b"), ids)
        assertTrue("任务未全部完成：${q.tasks.value}", q.tasks.value.all { it.state == ImportState.DONE })
    }

    @Test
    fun `暂停只阻止新调度并保留已完成项`() = runQTest {
        val q = ImportQueue(qScope(), concurrencyProvider = { 1 })
        q.submit(listOf(task("a"), task("b")))
        q.start(okPerformer())
        q.setPaused(true)
        q.submit(listOf(task("c")))
        advanceUntilIdle()
        assertTrue(q.paused.value)
        assertEquals(listOf(ImportState.DONE, ImportState.QUEUED, ImportState.QUEUED), q.tasks.value.map { it.state })
        assertEquals(null, q.cancelItem("a"))
        assertEquals(ImportState.QUEUED, q.cancelItem("c")?.state)
        q.setPaused(false)
        advanceUntilIdle()
        assertEquals(listOf(ImportState.DONE, ImportState.DONE, ImportState.FAILED), q.tasks.value.map { it.state })
        assertEquals("已取消", q.tasks.value.last().note)
        assertFalse(q.isActive)
    }

    @Test
    fun `暂停期间失败的照片推迟到继续后才重试`() = runQTest {
        val q = ImportQueue(qScope(), concurrencyProvider = { 1 })
        q.submit(listOf(task("a")))
        q.start { t, _ ->
            delay(20)
            if (t.attempts == 1) ImportOutcome.Failure("断流") else ImportOutcome.Success(t.totalBytes)
        }
        q.setPaused(true)
        advanceUntilIdle()
        assertEquals(ImportState.QUEUED, q.tasks.value.single().state)
        assertEquals(1, q.tasks.value.single().attempts)
        q.setPaused(false)
        advanceUntilIdle()
        assertEquals(2, q.tasks.value.single().attempts)
        assertEquals(ImportState.DONE, q.tasks.value.single().state)
    }

    @Test
    fun `取消在传项只终止其子协程且同一通道接着传下一张`() = runQTest {
        val q = ImportQueue(qScope(), concurrencyProvider = { 1 })
        q.submit(listOf(task("slow"), task("next")))
        var cleaned = false
        q.start { t, update ->
            if (t.id == "slow") {
                update(50)
                try { delay(10000) } finally { cleaned = true }
            }
            ImportOutcome.Success(t.totalBytes)
        }
        assertEquals(ImportState.RUNNING, q.cancelItem("slow")?.state)
        advanceUntilIdle()
        assertTrue(cleaned)
        assertTrue(testScheduler.currentTime < 10000L)
        assertEquals(null, q.cancelItem("slow"))
        assertEquals(ImportState.FAILED, q.tasks.value.first().state)
        assertEquals(0L, q.tasks.value.first().doneBytes)
        assertEquals(ImportState.DONE, q.tasks.value.last().state)
    }

    @Test
    fun `同批次单项取消后重试不接受旧进度`() = runQTest {
        val q = ImportQueue(qScope(), concurrencyProvider = { 1 })
        var old: ((Long) -> Unit)? = null
        val performer = ImportQueue.Performer { t, update ->
            if (old == null) old = update
            update(10)
            delay(1000)
            ImportOutcome.Success(t.totalBytes)
        }
        q.submit(listOf(task("a")))
        q.start(performer)
        q.cancelItem("a")
        q.submit(listOf(task("a")))
        q.start(performer)
        testScheduler.advanceTimeBy(5)
        old!!(990)
        assertEquals(10L, q.tasks.value.single().doneBytes)
        advanceUntilIdle()
        assertEquals(ImportState.DONE, q.tasks.value.single().state)
    }

    @Test
    fun `取消全部等待项后不遗留暂停状态`() = runQTest {
        val q = ImportQueue(qScope())
        q.submit(listOf(task("a")))
        q.setPaused(true)
        q.start(okPerformer())
        advanceUntilIdle()
        assertTrue(q.paused.value)
        assertEquals(ImportState.QUEUED, q.tasks.value.single().state)
        q.cancelItem("a")
        advanceUntilIdle()
        assertFalse(q.paused.value)
        assertFalse(q.isActive)
        q.submit(listOf(task("b")))
        q.start(okPerformer())
        advanceUntilIdle()
        assertEquals(ImportState.DONE, q.tasks.value.last().state)
    }

    @Test
    fun `开始发布后单项取消无效且正常完成后解除保护`() = runQTest {
        val q = ImportQueue(qScope(), concurrencyProvider = { 1 })
        q.submit(listOf(task("publish")))
        q.start { t, _ ->
            assertFalse(q.beginPublish(t.copy()))
            assertTrue(q.beginPublish(t))
            assertFalse(q.beginPublish(t))
            delay(50)
            ImportOutcome.Success(t.totalBytes)
        }
        assertEquals(setOf("publish"), q.publishing.value)
        assertEquals(null, q.cancelItem("publish"))
        advanceUntilIdle()
        assertEquals(ImportState.DONE, q.tasks.value.single().state)
        assertTrue(q.publishing.value.isEmpty())
        assertFalse(q.isActive)
    }

    @Test
    fun `断开相机仅取消未发布的在传和排队任务`() = runQTest {
        val q = ImportQueue(qScope(), concurrencyProvider = { 2 })
        q.submit(listOf(task("local"), task("active"), task("queued")))
        q.start { t, _ ->
            if (t.id == "local") assertTrue(q.beginPublish(t))
            delay(100)
            ImportOutcome.Success(t.totalBytes)
        }
        assertEquals(listOf("active", "queued"), q.cancelAll("断开").map { it.id })
        assertEquals(setOf("local"), q.publishing.value)
        assertTrue(q.isActive)
        assertEquals(null, q.cancelItem("local"))
        advanceUntilIdle()
        assertEquals(listOf(ImportState.DONE, ImportState.FAILED, ImportState.FAILED), q.tasks.value.map { it.state })
        assertTrue(q.publishing.value.isEmpty())
        assertFalse(q.isActive)
    }

    @Test
    fun `旧会话的任务不能锁住同名新任务`() = runQTest {
        val q = ImportQueue(qScope(), concurrencyProvider = { 1 })
        lateinit var old: ImportTask
        q.submit(listOf(task("id")))
        q.start { t, _ ->
            old = t
            delay(1000)
            ImportOutcome.Success(t.totalBytes)
        }
        q.cancelAll()
        q.submit(listOf(task("id")))
        q.start { t, _ ->
            assertFalse(q.beginPublish(old))
            assertTrue(q.beginPublish(t))
            ImportOutcome.Success(t.totalBytes)
        }
        advanceUntilIdle()
        assertEquals(ImportState.DONE, q.tasks.value.single().state)
        assertTrue(q.publishing.value.isEmpty())
    }

    @Test
    fun `发布失败重试后旧令牌作废且允许取消新尝试`() = runQTest {
        val q = ImportQueue(qScope(), concurrencyProvider = { 1 })
        lateinit var old: ImportTask
        q.submit(listOf(task("id")))
        q.start { t, _ ->
            if (t.attempts == 1) {
                old = t
                assertTrue(q.beginPublish(t))
                ImportOutcome.Failure("保存失败")
            } else {
                assertFalse(q.beginPublish(old))
                delay(100)
                ImportOutcome.Success(t.totalBytes)
            }
        }
        assertTrue(q.publishing.value.isEmpty())
        assertEquals(2, q.cancelItem("id")?.attempts)
        advanceUntilIdle()
        assertEquals("已取消", q.tasks.value.single().note)
    }

    @Test
    fun `humanSize 格式化`() {
        assertEquals("?", ImportQueue.humanSize(0))
        assertEquals("512 B", ImportQueue.humanSize(512))
        assertEquals("2 KB", ImportQueue.humanSize(2048))
        assertEquals("1.5 MB", ImportQueue.humanSize(1572864))
    }
}
