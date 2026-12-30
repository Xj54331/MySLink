package com.sonnyapp.import

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.ExifInterface
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import com.sonnyapp.core.dlna.DlnaItem
import com.sonnyapp.core.importer.DownloadedIndex
import com.sonnyapp.core.importer.ImportBatch
import com.sonnyapp.core.importer.ImportHistory
import com.sonnyapp.core.importer.ImportOutcome
import com.sonnyapp.core.importer.ImportQueue
import com.sonnyapp.core.importer.ImportRecord
import com.sonnyapp.core.importer.ImportTarget
import com.sonnyapp.core.importer.ImportTask
import com.sonnyapp.core.importer.TargetKind
import com.sonnyapp.device.DeviceRepository
import com.sonnyapp.device.mediaMime
import com.sonnyapp.device.copyChunks
import com.sonnyapp.device.resumeKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** 一次提交的结果：接了几张、属于哪个批次、存到哪。 */
data class EnqueueOutcome(
    val accepted: Int,
    val batchId: String?,
    val containerLabel: String,
    val targetKind: TargetKind,
)

/**
 * 导入管理器：队列调度 + MediaStore/SAF 落盘 + 批次结果 + 已下载索引。
 *
 * 挂在 [com.sonnyapp.SonnyApp]（Application 级），生命周期与进程一致 ——
 * 批量下载中切页面/旋转屏幕不丢任务；真正的「息屏不死」由前台服务保障。
 *
 * ## 与 v1 的关键差异（交接文档第 4 节）
 *
 *  1. **每次用户提交分配稳定批次 ID**，成功项把「实际目标 URI / 显示名 /
 *     目标类型 / 字节数」写进 [ImportHistory]，立刻落盘。杀掉进程再开，
 *     「最近一次导入」仍然找得到这 8 张。
 *  2. **成功 = 关闭输出流 + 长度校验 + 完成 MediaStore 发布 / SAF 写入**。
 *     进度到 100% 不算成功，写一半的条目会被删除再允许重试。
 *  3. 失败保存可读原因与可重试条件；重试只补失败项，批次不变。
 *  4. 不持久化相机密码，也不把临时下载 URL 当成永久文件地址。
 */
class ImportManager(context: Context) {

    private val ctx = context.applicationContext
    private val prefs = ctx.getSharedPreferences("sonnyapp_import", 0)

    /** 队列协程作用域：进程级，独立于任何页面。 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val queue = ImportQueue(scope, concurrencyProvider = { _concurrency.value })

    /** 任务快照（含进度），UI 直接 collect。 */
    val tasks: StateFlow<List<ImportTask>> = queue.tasks

    /** DLNA 条目引用表（任务 id -> 条目），供 performer 解析下载 URL。 */
    private val itemsById = ConcurrentHashMap<String, DlnaItem>()
    private val destinations = ConcurrentHashMap<String, String>()
    private val batchCameras = ConcurrentHashMap<String, String>()
    private val recovery = ctx.getSharedPreferences("sonny_pending_v1", 0)
    private val lock = Any()

    val publishing = queue.publishing
    val paused: StateFlow<Boolean> = queue.paused
    fun setPaused(value: Boolean) = queue.setPaused(value)

    fun cancelItem(id: String) {
        val task = queue.cancelItem(id) ?: return
        val item = itemsById[id]
        if (item != null) forget(task.batchId, item)
        scope.launch { fail(task, "已取消", retryable = true, item = item) }
    }

    // Store fingerprints only. A session URL, USB permission or password must never be replayed.
    private fun rememberPending(batchId: String, items: List<DlnaItem>) = synchronized(lock) {
        val camera = batchCameras[batchId]?.takeIf { it.isNotBlank() } ?: return@synchronized
        val keys = recovery.getStringSet("pending", null).orEmpty().toMutableSet()
        items.mapTo(keys) { it.resumeKey(camera) }
        recovery.edit().putStringSet("pending", keys).apply()
    }

    private fun forget(batchId: String, item: DlnaItem) = synchronized(lock) {
        val camera = batchCameras[batchId] ?: return@synchronized
        val keys = recovery.getStringSet("pending", null).orEmpty().toMutableSet()
        if (keys.remove(item.resumeKey(camera))) recovery.edit().putStringSet("pending", keys).apply()
    }

    fun recoverable(camera: String, items: List<DlnaItem>): List<DlnaItem> {
        val saved = recovery.getStringSet("pending", null).orEmpty()
        if (camera.isBlank() || saved.isEmpty()) return emptyList()
        val active = tasks.value.filterNot { it.isFinished }.mapTo(HashSet()) { it.id }
        return items.filter { it.id !in active && it.resumeKey(camera) in saved &&
            !downloadedIndex.contains(it.title, indexKeySize(it)) }
    }

    fun discard(camera: String, items: List<DlnaItem>) = synchronized(lock) {
        val keys = recovery.getStringSet("pending", null).orEmpty().toMutableSet()
        for (item in items) keys.remove(item.resumeKey(camera))
        recovery.edit().putStringSet("pending", keys).apply()
    }

    @Volatile
    private var repo: DeviceRepository? = null

    /** 已下载索引（文件名 + 大小），持久化到 filesDir —— 负责网格 ✓ 与去重。 */
    val downloadedIndex = DownloadedIndex(DownloadedIndexFile(File(ctx.filesDir, DOWNLOADED_INDEX)))

    /** 批次结果历史 —— 负责「这次导了什么、存在哪」。 */
    val history = ImportHistory(ImportHistoryFile(File(ctx.filesDir, IMPORT_HISTORY)))

    private val _batches = MutableStateFlow<List<ImportBatch>>(emptyList())

    /** 全部批次（新到旧），批次写入后刷新。UI 直接 collect。 */
    val batches: StateFlow<List<ImportBatch>> = _batches.asStateFlow()

    private val _concurrency = MutableStateFlow(prefs.getInt(KEY_CONC, 3))
    val concurrency: StateFlow<Int> = _concurrency.asStateFlow()

    private val _saveTreeUri = MutableStateFlow(prefs.getString(KEY_TREE, null))
    val saveTreeUri: StateFlow<String?> = _saveTreeUri.asStateFlow()

    /** 队列是否在干活（含等待中的任务）。 */
    val isActive: Boolean get() = queue.isActive

    init {
        refreshBatches()
    }

    private var previews: com.sonnyapp.preview.PreviewLoader? = null

    /** 关联当前相机会话（连接成功时调用）。 */
    fun attachRepository(r: DeviceRepository, previewLoader: com.sonnyapp.preview.PreviewLoader) {
        previews = previewLoader
        repo = r
    }

    /**
     * 会话结束。剩余排队任务统一失败（重连后用户可重试，索引会去重已成功的）。
     * 注意：批次结果不受影响 —— 已成功的记录仍在历史里。
     */
    fun detachRepository() {
        val pending = queue.cancelAll("连接已断开")
        repo = null
        previews = null
        if (pending.isNotEmpty()) {
            val interrupted = pending.map { it to itemsById[it.id] }
            scope.launch {
                for ((task, item) in interrupted) {
                    fail(task, "连接已断开", retryable = true, item = item)
                }
            }
        }
    }

    /**
     * 提交导入。已在索引里（之前导过）或队列中的自动跳过。
     *
     * @return 实际进入队列的数量与批次信息；0 表示全部重复（返回的 batchId 为空）。
     */
    fun enqueue(items: List<DlnaItem>): EnqueueOutcome {
        downloadedIndex.ensureLoaded()
        if (repo?.isReady != true) return EnqueueOutcome(0, null, currentLabel(), currentKind())
        val active = tasks.value.filterNot { it.isFinished }.mapTo(HashSet()) { it.id }
        val fresh = items.filterNot {
            it.id in active || downloadedIndex.contains(it.title, indexKeySize(it))
        }
        if (fresh.isEmpty()) {
            return EnqueueOutcome(0, null, currentLabel(), currentKind())
        }
        val batchId = UUID.randomUUID().toString()
        batchCameras[batchId] = repo?.deviceKey.orEmpty()
        destinations[batchId] = _saveTreeUri.value.orEmpty()
        val kind = currentKind()
        val label = when {
            _saveTreeUri.value != null -> currentLabel()
            fresh.all { it.isVideo } -> "相册 · Movies/SonnyLink"
            fresh.any { it.isVideo } -> "系统相册 · 图片与视频"
            else -> currentLabel()
        }
        history.startBatch(batchId, System.currentTimeMillis(), kind, label)
        val accepted = submitInto(fresh, batchId)
        refreshBatches()
        return EnqueueOutcome(accepted, batchId, label, kind)
    }

    /**
     * 只重试某批次里失败的项。
     *
     * @return 重新入队的数量；0 = 没有可解析的失败项（需要先连回原相机）。
     */
    fun retryFailed(batchId: String, sessionItems: Map<String, DlnaItem>, itemId: String? = null): Int {
        val camera = repo ?: return 0
        if (!camera.isReady || camera.deviceKey != batchCameras[batchId]) return 0
        val items = tasks.value.mapNotNull { task ->
            if ((itemId != null && task.id != itemId) || task.batchId != batchId || task.state != com.sonnyapp.core.importer.ImportState.FAILED) {
                return@mapNotNull null
            }
            val original = itemsById[task.id] ?: return@mapNotNull null
            sessionItems[task.id]?.takeIf {
                it.title == original.title && it.date == original.date &&
                    it.originalSize == original.originalSize && it.downloadIsOriginal == original.downloadIsOriginal &&
                    !downloadedIndex.contains(it.title, indexKeySize(it))
            }
        }
        if (items.isEmpty()) return 0
        val n = submitInto(items, batchId)
        refreshBatches()
        return n
    }

    /** 最近一次有结果的批次。 */
    fun latestBatch(): ImportBatch? = history.latest()

    /** 批次已写入后刷新 UI 可见快照。 */
    fun refreshBatches() {
        _batches.value = history.all()
    }

    fun clearFinished(batchId: String) {
        queue.clearFinished(batchId)
        val remaining = tasks.value
        itemsById.keys.retainAll(remaining.mapTo(HashSet()) { it.id })
        batchCameras.keys.retainAll(remaining.mapTo(HashSet()) { it.batchId })
        destinations.keys.retainAll(batchCameras.keys)
    }

    fun setConcurrency(n: Int) {
        _concurrency.value = n.coerceIn(1, 8)
        prefs.edit().putInt(KEY_CONC, _concurrency.value).apply()
    }

    fun setSaveTreeUri(uri: String?) {
        _saveTreeUri.value = uri
        prefs.edit().putString(KEY_TREE, uri).apply()
    }

    /** 启动时清掉上次进程死亡留下的 IS_PENDING 半成品。 */
    fun cleanupStalePending() {
        Thread {
            try {
                val resolver = ctx.contentResolver
                val sel = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND " +
                    "${MediaStore.MediaColumns.IS_PENDING}=1"
                val n = resolver.delete(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, sel, arrayOf("$RELATIVE_DIR/")) +
                    resolver.delete(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, sel, arrayOf("$VIDEO_DIR/"))
                if (n > 0) Log.i(TAG, "清理残留 IS_PENDING 条目 $n 个")
            } catch (e: Exception) {
                Log.w(TAG, "清理 IS_PENDING 失败: " + e.message)
            }
        }.start()
    }

    // ------------------------------------------------------------ 提交

    /** 把条目转成任务并入队（批次已确定）。返回被接收的数量。 */
    private fun submitInto(items: List<DlnaItem>, batchId: String): Int {
        val tasks = items.map { item ->
            ImportTask(
                id = item.id,
                title = saveName(item),
                totalBytes = item.originalSize.takeIf { it > 0 } ?: item.previewSize(),
                isPreview = !item.downloadIsOriginal,
                batchId = batchId,
            )
        }
        for (item in items) itemsById[item.id] = item
        rememberPending(batchId, items)
        val result = queue.submit(tasks)
        if (result.accepted > 0) {
            queue.start(performer)
            ContextCompat.startForegroundService(ctx, Intent(ctx, ImportService::class.java))
        }
        return result.accepted
    }

    // ------------------------------------------------------------ 执行器

    private val performer = ImportQueue.Performer { task, onProgress ->
        val r = repo
            ?: return@Performer fail(task, "未连接相机", retryable = false)
        val item = itemsById[task.id]
            ?: return@Performer fail(task, "条目已失效，请重新浏览", retryable = false)
        val url = item.bestDownloadUrl
            ?: return@Performer fail(task, "相机没有提供可下载的资源", retryable = false)

        val result = try {
            val tree = destinations[task.batchId]?.takeIf { it.isNotBlank() }
            if (tree != null) {
                downloadToTree(task, r, item, url, Uri.parse(tree), onProgress)
            } else {
                downloadToMediaStore(task, r, item, url, onProgress)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "写入失败: " + e.message)
            WriteResult.Failed("写入失败：" + (e.message ?: e.javaClass.simpleName), retryable = true)
        }

        when (result) {
            is WriteResult.Ok -> {
                val target = result.target
                history.add(
                    ImportRecord(
                        batchId = task.batchId,
                        ok = true,
                        title = target.displayName,
                        sourceKey = ImportHistory.sourceKey(item.title, indexKeySize(item)),
                        takenAt = parseDate(item.date) ?: 0L,
                        importedAt = System.currentTimeMillis(),
                        bytes = result.bytes,
                        uri = target.uri,
                        isPreview = target.displayName.contains(PREVIEW_SUFFIX),
                    ),
                )
                downloadedIndex.add(item.title, indexKeySize(item))
                forget(task.batchId, item)
                refreshBatches()
                val note = (if (item.downloadIsOriginal) "原文件 " else "预览图 ") +
                    ImportQueue.humanSize(result.bytes)
                ImportOutcome.Success(result.bytes, note)
            }
            is WriteResult.Failed -> fail(task, result.reason, result.retryable)
        }
    }

    private fun fail(
        task: ImportTask,
        reason: String,
        retryable: Boolean,
        item: DlnaItem? = itemsById[task.id],
    ): ImportOutcome {
        if (task.batchId.isNotEmpty()) {
            history.add(
                ImportRecord(
                    batchId = task.batchId,
                    ok = false,
                    title = task.title,
                    sourceKey = ImportHistory.sourceKey(
                        item?.title ?: task.title,
                        item?.let { indexKeySize(it) } ?: -1L,
                    ),
                    takenAt = item?.let { parseDate(it.date) } ?: 0L,
                    importedAt = System.currentTimeMillis(),
                    bytes = -1L,
                    uri = "",
                    isPreview = task.isPreview,
                    reason = reason,
                ),
            )
            refreshBatches()
        }
        return ImportOutcome.Failure(reason, retryable)
    }

    // ------------------------------------------------------------ 落盘

    private sealed interface WriteResult {
        data class Ok(val bytes: Long, val target: ImportTarget) : WriteResult
        data class Failed(val reason: String, val retryable: Boolean) : WriteResult
    }

    /** 落盘用的显示名。RAW 的转码 JPEG 重命名为 *_预览.jpg。 */
    private fun saveName(item: DlnaItem): String =
        if (item.downloadIsOriginal) item.title
        else item.title.substringBeforeLast('.') + PREVIEW_SUFFIX

    /** 索引键里的大小：原图用真实大小；RAW 预览没有原图大小，用 -1 保持稳定。 */
    private fun indexKeySize(item: DlnaItem): Long =
        if (item.originalSize > 0) item.originalSize else -1L

    private fun DlnaItem.previewSize(): Long =
        resources.firstOrNull { it.isPreviewLarge }?.sizeBytes ?: -1L

    /** 命中已校验的原图时直接复制；缓存被系统清理时回退到相机。 */
    private suspend fun writePhoto(
        r: DeviceRepository,
        item: DlnaItem,
        url: String,
        out: java.io.OutputStream,
        onProgress: (Long) -> Unit,
        onLength: (Long) -> Unit,
    ): Long {
        val cached = previews?.originalFile(item)?.takeIf { item.originalSize > 0 }
        val input = cached?.let {
            try { it.inputStream() } catch (_: java.io.FileNotFoundException) { null }
        }
        if (input == null) return r.downloadTo(url, out, onProgress, onLength)
        val context = currentCoroutineContext()
        val written = input.use {
            context.ensureActive()
            copyChunks(it, out) { done -> context.ensureActive(); onProgress(done) }
        }
        context.ensureActive()
        onLength(item.originalSize)
        onProgress(written)
        return written
    }

    private suspend fun downloadToMediaStore(
        task: ImportTask,
        r: DeviceRepository,
        item: DlnaItem,
        url: String,
        onProgress: (Long) -> Unit,
    ): WriteResult {
        val resolver = ctx.contentResolver
        val name = saveName(item)
        // 拍摄时间在 insert 时就带上：MediaStore 对 pending 条目的 datetaken
        // 更新在部分 ROM 上会被忽略，insert 时写入最稳。
        val directory = if (item.isVideo) VIDEO_DIR else RELATIVE_DIR
        val collection = if (item.isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val taken = parseDate(item.date)
        Log.i(TAG, "insert $name date=${item.date} taken=$taken kind=${currentKind()}")
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, item.mediaMime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, directory)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            if (taken != null && taken > 0) {
                put(MediaStore.MediaColumns.DATE_TAKEN, taken)
                put(MediaStore.MediaColumns.DATE_MODIFIED, taken / 1000)
            }
        }
        val uri = resolver.insert(collection, values)
            ?: return WriteResult.Failed("无法在相册里创建文件", retryable = false)

        var written = -1L
        var contentLength = -1L
        try {
            resolver.openOutputStream(uri)?.use { out ->
                val verified = com.sonnyapp.device.ValidatingOutputStream(out, item)
                written = writePhoto(r, item, url, verified, onProgress) {
                    contentLength = it
                    queue.declareLength(task, it)
                }
                if (written > 0) verified.verify()
            }
            if (written <= 0) {
                resolver.delete(uri, null, null)
                return WriteResult.Failed(
                    if (r.isReady) "下载中断（已写入 ${ImportQueue.humanSize(written)}）" else "连接已断开",
                    retryable = r.isReady,
                )
            }
            // 已知长度时必须核对 —— 进度 100% 不等于落盘完整。
            val expected = verifyLength(item, contentLength)
            if (expected > 0 && written != expected) {
                resolver.delete(uri, null, null)
                return WriteResult.Failed(
                    "文件不完整（$written / $expected 字节）",
                    retryable = true,
                )
            }
            // 先把条目发布出去，再单独写拍摄时间。
            // 实测：pending 期间写 datetaken 会被部分 ROM 的 MediaProvider 忽略，
            // 而「解除 pending -> 更新 datetaken」两步走是稳定的。
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            currentCoroutineContext().ensureActive()
            if (!queue.beginPublish(task)) throw CancellationException("已取消")
            if (resolver.update(uri, values, null, null) == 0) {
                resolver.delete(uri, null, null)
                return WriteResult.Failed("相册未能发布照片", retryable = true)
            }

            val takenMs = taken ?: if (item.isVideo) null else readDateTaken(uri).takeIf { it > 0 }
            if (takenMs != null && takenMs > 0) {
                val times = ContentValues().apply {
                    put(MediaStore.MediaColumns.DATE_TAKEN, takenMs)
                    put(MediaStore.MediaColumns.DATE_MODIFIED, takenMs / 1000)
                }
                val rows = resolver.update(uri, times, null, null)
                Log.i(TAG, "datetaken -> $takenMs rows=$rows")
            }
            return WriteResult.Ok(
                written,
                ImportTarget(
                    uri = uri.toString(),
                    displayName = name,
                    kind = TargetKind.MEDIASTORE,
                    containerLabel = "相册 · $directory",
                ),
            )
        } catch (e: Exception) {
            try { resolver.delete(uri, null, null) } catch (e2: Exception) { }
            if (e is CancellationException) throw e
            Log.w(TAG, "保存失败: " + e.message)
            return WriteResult.Failed("写入相册失败：" + (e.message ?: ""), retryable = true)
        }
    }

    private suspend fun downloadToTree(
        task: ImportTask,
        r: DeviceRepository,
        item: DlnaItem,
        url: String,
        tree: Uri,
        onProgress: (Long) -> Unit,
    ): WriteResult {
        val resolver = ctx.contentResolver
        val name = saveName(item)
        var created: Uri? = null
        return try {
            val parentDoc = DocumentsContract.buildDocumentUriUsingTree(
                tree, DocumentsContract.getTreeDocumentId(tree),
            )
            val finalName = uniqueName(tree, name)
            val fileUri = DocumentsContract.createDocument(resolver, parentDoc, item.mediaMime, finalName)
                ?: return WriteResult.Failed("目录不可写，请重新授权", retryable = false)
            created = fileUri
            var written = -1L
            var contentLength = -1L
            resolver.openOutputStream(fileUri, "wt")?.use { out ->
                val verified = com.sonnyapp.device.ValidatingOutputStream(out, item)
                written = writePhoto(r, item, url, verified, onProgress) {
                    contentLength = it
                    queue.declareLength(task, it)
                }
                if (written > 0) verified.verify()
            }
            if (written <= 0) {
                try { resolver.delete(fileUri, null, null) } catch (e: Exception) { }
                return WriteResult.Failed("下载中断，已清理半成品", retryable = r.isReady)
            }
            val expected = verifyLength(item, contentLength)
            if (expected > 0 && written != expected) {
                try { resolver.delete(fileUri, null, null) } catch (e: Exception) { }
                return WriteResult.Failed("文件不完整（$written / $expected 字节）", retryable = true)
            }
            currentCoroutineContext().ensureActive()
            if (!queue.beginPublish(task)) throw CancellationException("已取消")
            WriteResult.Ok(
                written,
                ImportTarget(
                    uri = fileUri.toString(),
                    displayName = finalName,
                    kind = TargetKind.SAF,
                    containerLabel = treeLabel(tree),
                ),
            )
        } catch (e: Exception) {
            created?.let { runCatching { resolver.delete(it, null, null) } }
            if (e is CancellationException) throw e
            if (e is SecurityException) {
                return WriteResult.Failed("目录访问权已失效，请重新授权此目录", retryable = false)
            }
            Log.w(TAG, "写入 SAF 目录失败: " + e.message)
            WriteResult.Failed("写入自选目录失败：" + (e.message ?: ""), retryable = true)
        }
    }

    /**
     * 应该用来校验的长度；-1 = 无法可靠校验。
     *
     *  1. 服务器给了 Content-Length：以它为准（HTTP 帧长度是可核实的"传完了"）
     *  2. 否则只用**原图**的 DLNA 长度（卡上文件字节精确）；
     *     转码预览的 <res size> 可能只是估计值，拿它严格比对会误伤正常导入
     */
    private fun verifyLength(item: DlnaItem, contentLength: Long): Long {
        if (contentLength > 0) return contentLength
        if (!item.downloadIsOriginal) return -1L
        val chosen = item.originalUrl
        return item.resources.firstOrNull { it.url == chosen }?.sizeBytes ?: -1L
    }

    /** DLNA 的 dc:date（ISO 8601）-> epoch 毫秒；解析失败返回 null。 */
    private fun parseDate(iso: String?): Long? {
        if (iso.isNullOrBlank()) return null
        return try {
            val fmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US)
            fmt.parse(iso.substringBefore('.'))?.time
        } catch (e: Exception) {
            null
        }
    }

    private fun readDateTaken(uri: Uri): Long = try {
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            val ex = ExifInterface(input)
            val d = ex.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                ?: ex.getAttribute(ExifInterface.TAG_DATETIME)
            if (d != null) {
                val fmt = java.text.SimpleDateFormat("yyyy:MM:dd HH:mm:ss", java.util.Locale.US)
                fmt.parse(d)?.time ?: 0L
            } else 0L
        } ?: 0L
    } catch (e: Exception) {
        0L
    }

    /** 目录里已有同名文件时生成不冲突的名字（a (1).jpg / a (2).jpg …）。 */
    private fun uniqueName(tree: Uri, name: String): String {
        val resolver = ctx.contentResolver
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            tree, DocumentsContract.getTreeDocumentId(tree),
        )
        val existing = HashSet<String>()
        try {
            resolver.query(
                childrenUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null, null, null,
            )?.use { cur ->
                while (cur.moveToNext()) existing.add(cur.getString(0) ?: "")
            }
        } catch (e: Exception) {
            // 查不到就当没有重名
        }
        if (!existing.contains(name)) return name
        val base = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.', "")
        var i = 1
        while (i < 10000) {
            val cand = "$base ($i)" + (if (ext.isEmpty()) "" else ".$ext")
            if (!existing.contains(cand)) return cand
            i++
        }
        return name
    }

    // ------------------------------------------------------------ 保存位置描述

    private fun currentKind(): TargetKind =
        if (_saveTreeUri.value != null) TargetKind.SAF else TargetKind.MEDIASTORE

    private fun currentLabel(): String =
        _saveTreeUri.value?.let { treeLabel(Uri.parse(it)) } ?: MEDIASTORE_LABEL

    /** 用户能核对的目录名：优先取 documentId 的 path 部分。 */
    fun treeLabel(tree: Uri): String = try {
        val docId = DocumentsContract.getTreeDocumentId(tree)
        val path = docId.substringAfter(':', "")
        if (path.isBlank()) "自选目录" else "自选目录 · " + path
    } catch (e: Exception) {
        "自选目录"
    }

    // ------------------------------------------------------------ 存储

    /** 文件级原子写：先写临时文件再改名，进程被杀不会留下半截索引。 */
    private class DownloadedIndexFile(private val file: File) : DownloadedIndex.Store {
        override fun read(): String =
            if (file.exists()) file.readText(Charsets.UTF_8) else ""

        override fun write(text: String) = atomicWrite(file, text)
    }

    private class ImportHistoryFile(private val file: File) : ImportHistory.Store {
        override fun read(): String =
            if (file.exists()) file.readText(Charsets.UTF_8) else ""

        override fun write(text: String) = atomicWrite(file, text)
    }

    companion object {
        private const val TAG = "ImportManager"
        private const val KEY_CONC = "downloadConcurrency"
        private const val KEY_TREE = "saveTreeUri"
        private const val DOWNLOADED_INDEX = "downloaded-index.txt"
        private const val IMPORT_HISTORY = "import-history.tsv"
        private const val PREVIEW_SUFFIX = "_预览.jpg"
        private const val VIDEO_DIR = "Movies/SonnyLink"
        private const val RELATIVE_DIR = "Pictures/SonnyLink"
        private const val MEDIASTORE_LABEL = "相册 · Pictures/SonnyLink"

        /** 临时文件 + 改名，避免半截文件。 */
        private fun atomicWrite(file: File, text: String) {
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(text, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(text, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }
}
