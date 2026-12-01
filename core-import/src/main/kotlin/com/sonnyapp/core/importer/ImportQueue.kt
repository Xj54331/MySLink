package com.sonnyapp.core.importer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 导入队列：并发受限、失败重试一次、进度不可变快照发布。
 *
 * ## 为什么这里必须串行化（v2 修复）
 *
 * v1 的 `update()` 是「读快照 -> 改一个下标 -> 写回」的读改写循环。
 * 多个协程同时进入会互相覆盖：A 把 attempts 从 1 改成 2，B 拿旧快照写回，
 * attempts 又变回 1 —— 同一任务被多跑一次，进度也会回退。
 * `start()` 里 `job?.isActive` 的判断同样不是原子的：两次连续提交可能起两条
 * 排空循环，同一批任务被两套 worker 各领一次（真实多线程模拟里 100 个任务
 * 执行了 160 次，就是这么来的）。
 *
 * v2 的原则：
 *  1. **所有状态变更走同一把锁**（[lock]），锁内只做纯内存操作，绝不调用网络。
 *  2. **「领取」与「进入 RUNNING」合成一次原子转换**（[claimBatchLocked]），
 *     一个任务在同一时刻只可能被一条执行链拥有。
 *  3. **每次执行带令牌**（任务 id + 批次 id + 第几次尝试）。进度回调与完成
 *     回调都要校验令牌，丢弃取消或重试后迟到的旧回调。
 *  4. 下载/落盘在锁外执行，锁只保护状态机，不拖慢吞吐。
 *
 * ## 其余设计
 *
 *  - **纯 Kotlin**：不依赖 Android / 真实网络，performer 由外部注入，可 JVM 单测。
 *  - **不可变任务列表**：一次状态转换只替换一个下标，其余元素复用实例，
 *    Compose 侧比较天然跳过无变化的重组。
 *  - **重试一次**：弱网断流很常见；重试仍失败交给用户，避免无限重试拖死队列。
 */
class ImportQueue(
    private val scope: CoroutineScope,
    private val concurrencyProvider: () -> Int = { 3 },
    private val maxAttempts: Int = 2,
) {

    /** 真正干活的执行器：下载 + 落盘。实现方负责节流 onProgress（建议 500ms）。 */
    fun interface Performer {
        suspend fun perform(task: ImportTask, onProgress: (Long) -> Unit): ImportOutcome
    }

    private val _tasks = MutableStateFlow<List<ImportTask>>(emptyList())
    val tasks: StateFlow<List<ImportTask>> = _tasks.asStateFlow()

    /** 保护 runner / epoch / _tasks 的全部读改写。锁内不做 I/O。 */
    private val lock = Any()

    private var runner: Job? = null

    /** 会话纪元：cancelAll 递增，用来让旧排空循环立刻退出。 */
    private var epoch = 0

    /** 队列是否正在执行。 */
    val isActive: Boolean get() = synchronized(lock) { runner?.isActive == true }

    /** 未完成任务数。 */
    val pendingCount: Int get() = _tasks.value.count { !it.isFinished }

    /**
     * 提交任务。队列中（QUEUED/RUNNING）已存在同 id 时跳过 —— 同一张图重复点下载是常见操作。
     * 已结束（DONE/FAILED）的同 id 任务会被新任务替换（用户显式重试）。
     */
    fun submit(new: List<ImportTask>): SubmitResult = synchronized(lock) {
        var accepted = 0
        var skipped = 0
        val cur = _tasks.value
        val activeIds = HashSet(cur.filter { !it.isFinished }.map { it.id })
        val newIds = new.mapTo(HashSet()) { it.id }
        val list = cur.filterNot { it.isFinished && it.id in newIds }.toMutableList()
        for (t in new) {
            if (!activeIds.add(t.id)) {
                skipped++
                continue
            }
            list.add(t.copy(state = ImportState.QUEUED, doneBytes = 0L, attempts = 0, note = ""))
            accepted++
        }
        if (accepted > 0) _tasks.value = list
        SubmitResult(accepted, skipped)
    }

    /**
     * 启动排空。已有循环在跑时不再起第二个 —— 这正是 v1 同时起两套 worker 的入口。
     */
    fun start(performer: Performer) {
        synchronized(lock) {
            if (runner?.isActive == true) return
            val e = epoch
            runner = scope.launch { drain(performer, e) }
        }
    }

    /** 取消整个队列（未完成任务标 FAILED）。迟到的回调因令牌不匹配被丢弃。 */
    fun cancelAll(reason: String = "已取消") {
        synchronized(lock) {
            epoch++
            runner?.cancel()
            runner = null
            _tasks.value = _tasks.value.map {
                if (!it.isFinished) {
                    it.copy(state = ImportState.FAILED, note = reason, retryable = true)
                } else {
                    it
                }
            }
        }
    }

    /** 清掉已结束的任务（UI 确认后调用）。 */
    fun clearFinished() {
        synchronized(lock) {
            _tasks.value = _tasks.value.filterNot { it.isFinished }
        }
    }

    // ------------------------------------------------------------ 排空循环

    /**
     * 每轮原子领取至多 N 个 QUEUED（N = 当前并发数），并发跑完后重新领取，
     * 直到「领取为空」且「二次确认队列里真的没有 QUEUED」才退出。
     *
     * 为什么要二次确认：提交可能恰好发生在领取与退出之间。submit 持锁时看到
     * runner 仍活跃就不会另起循环，所以退出前必须再看一眼，否则任务会成孤岛。
     */
    private suspend fun drain(performer: Performer, e: Int) {
        while (true) {
            var cancelled = false
            var exit = false
            val batch = synchronized(lock) {
                if (e != epoch) {
                    cancelled = true
                    emptyList()
                } else {
                    claimBatchLocked()
                }
            }
            if (cancelled) return
            if (batch.isEmpty()) {
                synchronized(lock) {
                    if (e != epoch) {
                        cancelled = true
                    } else if (_tasks.value.none { it.state == ImportState.QUEUED }) {
                        runner = null
                        exit = true
                    }
                }
                if (cancelled || exit) return
                continue
            }
            coroutineScope {
                batch.map { claim -> async { execute(performer, claim, e) } }.awaitAll()
            }
        }
    }

    /** 一次原子领取：把任务从 QUEUED 直接改成 RUNNING + attempts+1，返回令牌。 */
    private fun claimBatchLocked(): List<Claim> {
        val n = concurrencyProvider().coerceIn(1, 8)
        val cur = _tasks.value
        val next = cur.toMutableList()
        val claims = ArrayList<Claim>(n)
        for (i in next.indices) {
            if (claims.size >= n) break
            val t = next[i]
            if (t.state != ImportState.QUEUED) continue
            val attempt = t.attempts + 1
            val updated = t.copy(state = ImportState.RUNNING, attempts = attempt, doneBytes = 0L)
            next[i] = updated
            claims.add(Claim(updated.id, updated.batchId, attempt, updated))
        }
        if (claims.isNotEmpty()) _tasks.value = next
        return claims
    }

    private suspend fun execute(performer: Performer, initial: Claim, e: Int) {
        var claim = initial
        while (true) {
            if (synchronized(lock) { e != epoch }) return
            val outcome = try {
                performer.perform(claim.task) { bytes -> onProgress(claim, bytes) }
            } catch (ce: CancellationException) {
                // 取消必须向上传播，否则队列会在 cancelAll 之后继续空转。
                throw ce
            } catch (ex: Exception) {
                ImportOutcome.Failure(ex.message ?: ex.javaClass.simpleName, retryable = true)
            }

            // 令牌校验：这次执行是否仍是该任务的最新一次？
            if (!stillOwner(claim)) return

            when (outcome) {
                is ImportOutcome.Success -> {
                    finishDone(claim, outcome)
                    return
                }
                is ImportOutcome.Failure -> {
                    if (outcome.retryable && claim.attempt < maxAttempts) {
                        // 重试：同一执行链立刻再跑一次，换成新令牌；
                        // 期间的旧进度回调因 attempt 不匹配自动作废。
                        val nextClaim = bumpAttempt(claim)
                        if (nextClaim == null) return
                        claim = nextClaim
                        continue
                    }
                    finishFailed(claim, outcome)
                    return
                }
            }
        }
    }

    private fun stillOwner(claim: Claim): Boolean = synchronized(lock) {
        val i = indexOf(claim)
        i >= 0 && _tasks.value[i].attempts == claim.attempt
    }

    private fun finishDone(claim: Claim, outcome: ImportOutcome.Success) {
        synchronized(lock) {
            val i = indexOf(claim)
            if (i < 0) return
            val t = _tasks.value[i]
            if (t.attempts != claim.attempt) return
            val list = _tasks.value.toMutableList()
            list[i] = t.copy(
                state = ImportState.DONE,
                doneBytes = if (t.totalBytes > 0) t.totalBytes else outcome.bytes,
                note = outcome.note.ifEmpty { humanSize(outcome.bytes) },
            )
            _tasks.value = list
        }
    }

    private fun finishFailed(claim: Claim, outcome: ImportOutcome.Failure) {
        synchronized(lock) {
            val i = indexOf(claim)
            if (i < 0) return
            val t = _tasks.value[i]
            if (t.attempts != claim.attempt) return
            val list = _tasks.value.toMutableList()
            list[i] = t.copy(
                state = ImportState.FAILED,
                note = outcome.reason,
                retryable = outcome.retryable,
            )
            _tasks.value = list
        }
    }

    private fun bumpAttempt(claim: Claim): Claim? = synchronized(lock) {
        val i = indexOf(claim)
        if (i < 0) return@synchronized null
        val t = _tasks.value[i]
        if (t.attempts != claim.attempt) return@synchronized null
        val attempt = t.attempts + 1
        val list = _tasks.value.toMutableList()
        list[i] = t.copy(state = ImportState.RUNNING, attempts = attempt, doneBytes = 0L)
        _tasks.value = list
        Claim(t.id, t.batchId, attempt, list[i])
    }

    /** 令牌校验的进度写回：只有「同一任务 + 同一批次 + 同一尝试」才生效。 */
    private fun onProgress(claim: Claim, bytes: Long) {
        synchronized(lock) {
            val i = indexOf(claim)
            if (i < 0) return
            val t = _tasks.value[i]
            if (t.state != ImportState.RUNNING || t.attempts != claim.attempt) return
            if (t.doneBytes == bytes) return
            val list = _tasks.value.toMutableList()
            list[i] = t.copy(doneBytes = bytes)
            _tasks.value = list
        }
    }

    private fun indexOf(claim: Claim): Int {
        val list = _tasks.value
        for (i in list.indices) {
            val t = list[i]
            if (t.id == claim.id && t.batchId == claim.batchId) return i
        }
        return -1
    }

    /** 一次执行的不可伪造凭据。 */
    private data class Claim(
        val id: String,
        val batchId: String,
        val attempt: Int,
        val task: ImportTask,
    )

    companion object {
        fun humanSize(bytes: Long): String = when {
            bytes <= 0 -> "?"
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> "${bytes / 1024} KB"
            else -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)
        }
    }
}
