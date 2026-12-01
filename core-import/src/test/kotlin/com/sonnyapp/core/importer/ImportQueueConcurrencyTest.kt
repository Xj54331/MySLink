package com.sonnyapp.core.importer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 真实多线程下的队列正确性测试。
 *
 * 这些用例**不用**虚拟时间：竞态只在真线程调度下才会暴露。
 * 对应交接文档验收清单里的「100 张并发／追加／重试」一条：
 * 全部成功时必须是 100 次执行、100 个完成、100 个唯一目标。
 */
class ImportQueueConcurrencyTest {

    private fun scope() = CoroutineScope(Dispatchers.Default + SupervisorJob())

    private fun task(id: String) = ImportTask(id = id, title = "$id.JPG", totalBytes = 1000L)

    private fun ImportQueue.awaitIdle(timeoutMs: Long = 20_000) = runBlocking {
        withTimeout(timeoutMs) {
            while (pendingCount > 0) delay(5)
        }
    }

    @Test
    fun `100 个任务在 3 路并发下恰好执行 100 次`() {
        val s = scope()
        try {
            val executions = AtomicInteger()
            val targets = ConcurrentHashMap.newKeySet<String>()
            val q = ImportQueue(s, concurrencyProvider = { 3 })
            q.submit((1..100).map { task("p$it") })
            val performer = ImportQueue.Performer { t, onProgress ->
                executions.incrementAndGet()
                targets.add(t.id)
                delay(2)
                onProgress(t.totalBytes)
                ImportOutcome.Success(t.totalBytes)
            }
            // 重复启动不得产生第二套 worker（v1 的竞态入口）
            repeat(4) { q.start(performer) }
            q.awaitIdle()

            assertEquals("执行次数", 100, executions.get())
            assertEquals("唯一目标", 100, targets.size)
            assertEquals("完成数", 100, q.tasks.value.count { it.state == ImportState.DONE })
            assertEquals("未完成", 0, q.pendingCount)
        } finally {
            s.cancel()
        }
    }

    @Test
    fun `8 路高并发下同样不重复执行`() {
        val s = scope()
        try {
            val executions = AtomicInteger()
            val q = ImportQueue(s, concurrencyProvider = { 8 })
            q.submit((1..100).map { task("h$it") })
            q.start(ImportQueue.Performer { t, _ ->
                executions.incrementAndGet()
                delay(1)
                ImportOutcome.Success(t.totalBytes)
            })
            q.awaitIdle()
            assertEquals(100, executions.get())
            assertEquals(100, q.tasks.value.count { it.state == ImportState.DONE })
        } finally {
            s.cancel()
        }
    }

    @Test
    fun `运行中重复提交同一批不会重复执行`() {
        val s = scope()
        try {
            val executions = AtomicInteger()
            val q = ImportQueue(s, concurrencyProvider = { 3 })
            val batch = (1..30).map { task("d$it") }
            val gate = java.util.concurrent.CountDownLatch(1)
            q.submit(batch)
            q.start(ImportQueue.Performer { t, _ ->
                executions.incrementAndGet()
                gate.await()
                ImportOutcome.Success(t.totalBytes)
            })
            // 任务处于 RUNNING/QUEUED 期间反复提交同样 id —— 应全部被去重
            var reAccepted = 0
            repeat(5) {
                reAccepted += q.submit(batch).accepted
                q.start(ImportQueue.Performer { t, _ ->
                    executions.incrementAndGet()
                    ImportOutcome.Success(t.totalBytes)
                })
                Thread.sleep(2)
            }
            gate.countDown()
            q.awaitIdle()
            assertEquals("活跃任务不应被重复接收", 0, reAccepted)
            assertEquals("重复提交后执行次数", 30, executions.get())
        } finally {
            s.cancel()
        }
    }

    @Test
    fun `连续追加任务不会被漏掉`() {
        val s = scope()
        try {
            val q = ImportQueue(s, concurrencyProvider = { 1 })
            val performer = ImportQueue.Performer { t, _ ->
                delay(1)
                ImportOutcome.Success(t.totalBytes)
            }
            repeat(40) { round ->
                q.submit(listOf(task("r$round")))
                q.start(performer)
                runBlocking {
                    withTimeout(3_000) {
                        while (q.tasks.value.none { it.id == "r$round" && it.state == ImportState.DONE }) {
                            delay(1)
                        }
                    }
                }
            }
            assertEquals(40, q.tasks.value.count { it.state == ImportState.DONE })
        } finally {
            s.cancel()
        }
    }

    @Test
    fun `取消后迟到的进度与完成回调被丢弃`() {
        val s = scope()
        try {
            val q = ImportQueue(s, concurrencyProvider = { 2 })
            q.submit(listOf(task("x"), task("y")))
            q.start(ImportQueue.Performer { _, onProgress ->
                onProgress(500)
                delay(200)
                onProgress(1000)
                ImportOutcome.Success(1000)
            })
            Thread.sleep(30)
            q.cancelAll("用户断开")
            Thread.sleep(300)
            val list = q.tasks.value
            assertTrue("取消后不应出现 DONE：$list", list.none { it.state == ImportState.DONE })
            assertTrue("未完成项应标为失败", list.all { it.note == "用户断开" })
        } finally {
            s.cancel()
        }
    }
}
