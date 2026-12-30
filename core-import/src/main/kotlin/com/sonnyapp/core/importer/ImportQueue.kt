package com.sonnyapp.core.importer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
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
 *  2. **「领取」与「进入 RUNNING」合成一次原子转换**（[claimNextLocked]），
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
    private val _paused = MutableStateFlow(false)
    val paused: StateFlow<Boolean> = _paused.asStateFlow()
    private val _publishing = MutableStateFlow<Set<String>>(emptySet())
    val publishing: StateFlow<Set<String>> = _publishing.asStateFlow()

    /** 保护 runner / epoch / _tasks 的全部读改写。锁内不做 I/O。 */
    private val lock = Any()

    private var runner: Job? = null

    // 同一批次取消后立即重试时 id、batchId、attempt 都可能相同，用独立对象区分。
    private class Slot(var owner: ImportTask, val epoch: Int, var job: Job? = null)
    private val slots = mutableMapOf<String, Slot>()

    /** 会话纪元：cancelAll 递增，用来让旧排空循环立刻退出。 */
    private var epoch = 0

    /** 队列是否正在执行。 */
    val isActive: Boolean get() = synchronized(lock) { runner?.isActive == true || _publishing.value.isNotEmpty() }

    /** 未完成任务数。 */
    val pendingCount: Int get() = _tasks.value.count { !it.isFinished }

    /** 用真实响应长度修正相机目录的估算，忽略旧会话或旧尝试的回调。 */
    fun declareLength(task: ImportTask, length: Long) = synchronized(lock) {
        val slot = slots[task.id] ?: return@synchronized
        if (slot.owner !== task || slot.epoch != epoch || length < 1L) return@synchronized
        val list = _tasks.value
        val index = list.indexOfFirst { it.id == task.id && it.state == ImportState.RUNNING }
        if (index >= 0 && list[index].totalBytes != length && list[index].doneBytes <= length) {
            _tasks.value = list.toMutableList().apply { set(index, list[index].copy(totalBytes = length)) }
        }
    }

    /** 只接受该次 performer 收到的原对象，避免旧会话或同 id 重试越过发布边界。 */
    fun beginPublish(task: ImportTask): Boolean = synchronized(lock) {
        val slot = slots[task.id] ?: return false
        if (slot.epoch != epoch || slot.owner !== task || slot.job?.isActive != true ||
            task.id in _publishing.value || _tasks.value.none { it.id == task.id && it.state == ImportState.RUNNING }
        ) return false
        _publishing.value = _publishing.value + task.id
        true
    }

    private fun endPublishLocked(id: String) {
        if (id in _publishing.value) _publishing.value = _publishing.value - id
    }

    /** 只暂停领取，正在写入的照片正常收尾。恢复时由挂起的 worker 继续领取。 */
    fun setPaused(paused: Boolean) {
        synchronized(lock) {
            _paused.value = paused && _tasks.value.any { !it.isFinished }
        }
    }

    private fun releasePauseIfIdleLocked() {
        if (_paused.value && _tasks.value.all { it.isFinished }) _paused.value = false
    }

    /** 只取消该项的子协程，不中止其所在通道。返回原任务供上层记录取消原因。 */
    fun cancelItem(id: String, reason: String = "已取消"): ImportTask? {
        val (task, job) = synchronized(lock) {
            if (id in _publishing.value) return null
            val list = _tasks.value.toMutableList()
            val i = list.indexOfFirst { it.id == id && !it.isFinished }
            if (i < 0) return null
            val task = list[i]
            val job = slots.remove(id)?.job
            list[i] = task.copy(state = ImportState.FAILED, doneBytes = 0L, note = reason, retryable = true)
            _tasks.value = list
            releasePauseIfIdleLocked()
            task to job
        }
        job?.cancel()
        return task
    }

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

    /** 相机断开也不能打断本地发布。旧循环仅收尾，不再领取或重试。 */
    fun cancelAll(reason: String = "已取消"): List<ImportTask> {
        val jobs = mutableListOf<Job>()
        val pending = synchronized(lock) {
            val publishingIds = _publishing.value
            val pending = _tasks.value.filter { !it.isFinished && it.id !in publishingIds }
            epoch++
            if (publishingIds.isEmpty()) {
                runner?.let(jobs::add)
                slots.clear()
            } else {
                for (task in pending) slots.remove(task.id)?.job?.let(jobs::add)
            }
            runner = null
            _tasks.value = _tasks.value.map {
                if (!it.isFinished && it.id !in publishingIds) {
                    it.copy(state = ImportState.FAILED, note = reason, retryable = true)
                } else it
            }
            _paused.value = false
            pending
        }
        jobs.forEach { it.cancel() }
        return pending
    }

    /** 清掉已结束的任务（UI 确认后调用）。 */
    fun clearFinished(batchId: String? = null) {
        synchronized(lock) {
            _tasks.value = _tasks.value.filterNot { it.isFinished && (batchId == null || it.batchId == batchId) }
        }
    }

    // ------------------------------------------------------------ 排空循环

    /** 每个通道完成一张就继续领取，慢图只占用自己的通道。 */
    private suspend fun drain(performer: Performer, e: Int) {
        val workers = concurrencyProvider().coerceIn(1, 8)
        while (true) {
            coroutineScope {
                repeat(workers) {
                    launch {
                        while (true) {
                            _paused.first { !it }
                            val claim = synchronized(lock) {
                                if (e != epoch) return@launch
                                if (_paused.value) null else (claimNextLocked() ?: return@launch)
                            } ?: continue
                            executeInSlot(performer, claim, e)
                        }
                    }
                }
            }
            // 退出与新任务提交共用一把锁，避免最后一个通道退出时漏掉追加任务。
            synchronized(lock) {
                if (e != epoch) return
                if (_tasks.value.none { it.state == ImportState.QUEUED }) {
                    runner = null
                    return
                }
            }
        }
    }

    private fun claimNextLocked(): Claim? {
        val tasks = _tasks.value
        val index = tasks.indexOfFirst { it.state == ImportState.QUEUED }
        if (index < 0) return null
        val task = tasks[index]
        val running = task.copy(state = ImportState.RUNNING, attempts = task.attempts + 1, doneBytes = 0L)
        val slot = Slot(running, epoch)
        slots[task.id] = slot
        _tasks.value = tasks.toMutableList().apply { this[index] = running }
        return Claim(running.id, running.batchId, running.attempts, running, epoch, slot)
    }

    private suspend fun executeInSlot(performer: Performer, claim: Claim, e: Int) {
        try {
            coroutineScope {
                val child = coroutineContext.job
                synchronized(lock) {
                    if (slots[claim.id] !== claim.slot) return@coroutineScope
                    claim.slot.job = child
                }
                execute(performer, claim, e)
            }
        } catch (ce: CancellationException) {
            // cancelAll 取消的是父协程，必须传播；单项取消不影响后续领取。
            currentCoroutineContext().ensureActive()
            if (stillOwner(claim, e)) throw ce
        } finally {
            synchronized(lock) {
                if (slots[claim.id] === claim.slot) {
                    slots.remove(claim.id)
                    endPublishLocked(claim.id)
                }
            }
        }
    }

    private suspend fun execute(performer: Performer, initial: Claim, e: Int) {
        var claim = initial
        while (true) {
            currentCoroutineContext().ensureActive()
            if (!stillOwner(claim, e)) return
            val outcome = try {
                val attempt = claim
                performer.perform(attempt.task) { bytes -> onProgress(attempt, bytes, e) }
            } catch (ce: CancellationException) {
                // 当下载器自己的超时作用域被取消，当前通道仍在运行，需要正常处理失败。
                currentCoroutineContext().ensureActive()
                ImportOutcome.Failure(ce.message ?: "传输中断", retryable = true)
            } catch (ex: Exception) {
                ImportOutcome.Failure(ex.message ?: ex.javaClass.simpleName, retryable = true)
            }

            // 令牌校验：这次执行是否仍是该任务的最新一次？
            if (!stillOwner(claim, e)) return

            when (outcome) {
                is ImportOutcome.Success -> {
                    finishDone(claim, outcome)
                    return
                }
                is ImportOutcome.Failure -> {
                    if (outcome.retryable && claim.attempt < maxAttempts) {
                        // 重试：同一执行链立刻再跑一次，换成新令牌；
                        // 期间的旧进度回调因 attempt 不匹配自动作废。
                        val nextClaim = synchronized(lock) {
                            if (e == epoch) bumpAttempt(claim) else {
                                finishFailed(claim, outcome)
                                null
                            }
                        }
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

    private fun stillOwner(claim: Claim, e: Int): Boolean = synchronized(lock) {
        if (e != epoch && claim.id !in _publishing.value) return false
        val i = indexOf(claim)
        i >= 0 && _tasks.value[i].attempts == claim.attempt
    }

    private fun finishDone(claim: Claim, outcome: ImportOutcome.Success) {
        synchronized(lock) {
            val i = indexOf(claim)
            if (i < 0) return
            val t = _tasks.value[i]
            if (t.state != ImportState.RUNNING || t.attempts != claim.attempt) return
            val list = _tasks.value.toMutableList()
            list[i] = t.copy(
                state = ImportState.DONE,
                doneBytes = outcome.bytes,
                totalBytes = outcome.bytes,
                note = outcome.note.ifEmpty { humanSize(outcome.bytes) },
            )
            _tasks.value = list
            endPublishLocked(claim.id)
            releasePauseIfIdleLocked()
        }
    }

    private fun finishFailed(claim: Claim, outcome: ImportOutcome.Failure) {
        synchronized(lock) {
            val i = indexOf(claim)
            if (i < 0) return
            val t = _tasks.value[i]
            if (t.state != ImportState.RUNNING || t.attempts != claim.attempt) return
            val list = _tasks.value.toMutableList()
            list[i] = t.copy(
                state = ImportState.FAILED,
                note = outcome.reason,
                retryable = outcome.retryable,
            )
            _tasks.value = list
            endPublishLocked(claim.id)
            releasePauseIfIdleLocked()
        }
    }

    private fun bumpAttempt(claim: Claim): Claim? = synchronized(lock) {
        val i = indexOf(claim)
        if (i < 0) return@synchronized null
        val t = _tasks.value[i]
        if (t.state != ImportState.RUNNING || t.attempts != claim.attempt) return@synchronized null
        val attempt = t.attempts + 1
        val list = _tasks.value.toMutableList()
        endPublishLocked(claim.id)
        if (_paused.value) {
            // 重试也算一次新调度，等待用户继续，保留已经消耗的尝试次数。
            list[i] = t.copy(state = ImportState.QUEUED, doneBytes = 0L)
            _tasks.value = list
            return@synchronized null
        }
        list[i] = t.copy(state = ImportState.RUNNING, attempts = attempt, doneBytes = 0L)
        claim.slot.owner = list[i]
        _tasks.value = list
        Claim(t.id, t.batchId, attempt, list[i], epoch, claim.slot)
    }

    /** 令牌校验的进度写回：只有「同一任务 + 同一批次 + 同一尝试」才生效。 */
    private fun onProgress(claim: Claim, bytes: Long, e: Int) {
        synchronized(lock) {
            if (e != epoch) return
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
        if (slots[claim.id] !== claim.slot) return -1
        if (claim.epoch != epoch && claim.id !in _publishing.value) return -1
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
        val epoch: Int,
        val slot: Slot,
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
