package com.sonnyapp.core.importer

/**
 * 一条导入结果记录：成功项记住「到底存到哪」，失败项记住可读原因。
 *
 * 纯 Kotlin + 注入式存储，便于 JVM 单测；app 层落到 filesDir 的单文件。
 *
 * @param batchId    所属批次
 * @param ok         是否真正落盘成功（不是「进度到 100%」）
 * @param title      落盘显示名（RAW 预览为 xxx_预览.jpg）
 * @param sourceKey  相机来源稳定标识 = 原文件名 + 字节数（跨会话去重用）
 * @param takenAt    拍摄时间（相机 dc:date）；未知为 0
 * @param importedAt 导入完成时间（本地）
 * @param bytes      实际写入字节数
 * @param uri        目标 content URI（MediaStore 或 SAF）
 * @param isPreview  是否为 RAW 转码预览
 * @param reason     失败原因（成功为空）
 */
data class ImportRecord(
    val batchId: String,
    val ok: Boolean,
    val title: String,
    val sourceKey: String,
    val takenAt: Long,
    val importedAt: Long,
    val bytes: Long,
    val uri: String,
    val isPreview: Boolean,
    val reason: String = "",
)

/** 一个批次（用户一次提交）的完整结果。 */
data class ImportBatch(
    val id: String,
    val createdAt: Long,
    val targetKind: TargetKind,
    val containerLabel: String,
    val records: List<ImportRecord>,
) {
    val succeeded: List<ImportRecord> get() = records.filter { it.ok }
    val failed: List<ImportRecord> get() = records.filterNot { it.ok }
    val successCount: Int get() = succeeded.size
    val failedCount: Int get() = failed.size
    val totalBytes: Long get() = succeeded.sumOf { it.bytes.coerceAtLeast(0) }
    val isEmpty: Boolean get() = records.isEmpty()
}

/**
 * 批次历史：跨进程持久化「这次导了什么、存在哪、哪些失败」。
 *
 * ## 明文行式存储
 *
 * 每行以 `B\t`（批次头）或 `R\t`（结果记录）开头，字段用 TAB 分隔。
 * 标题/URI 里不会出现 TAB 或换行（出现就替换成空格），解析器对坏行宽容跳过。
 * 一个几千张的库大约几百 KB，全量重写可接受；每次成功即落盘，
 * 进程被杀也不会丢掉已完成部分。
 */
class ImportHistory(private val store: Store) {

    /** 持久化接口；实现方保证写入的整体性（临时文件 + 改名）。 */
    interface Store {
        fun read(): String
        fun write(text: String)
    }

    private val batches = LinkedHashMap<String, BatchRow>()
    private var loaded = false

    private data class BatchRow(
        val id: String,
        val createdAt: Long,
        val targetKind: TargetKind,
        val containerLabel: String,
        val records: MutableList<ImportRecord> = ArrayList(),
    )

    @Synchronized
    fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val text = try {
            store.read()
        } catch (e: Exception) {
            ""
        }
        if (text.isEmpty()) return
        for (line in text.lineSequence()) {
            if (line.isBlank()) continue
            val f = line.split('\t')
            try {
                when (f.getOrNull(0)) {
                    "B" -> {
                        if (f.size < 5) continue
                        val row = BatchRow(
                            id = f[1],
                            createdAt = f[2].toLongOrNull() ?: 0L,
                            targetKind = runCatching { TargetKind.valueOf(f[3]) }
                                .getOrDefault(TargetKind.MEDIASTORE),
                            containerLabel = f[4],
                        )
                        batches[row.id] = row
                    }
                    "R" -> {
                        if (f.size < 11) continue
                        val batchId = f[1]
                        val row = batches.getOrPut(batchId) {
                            BatchRow(batchId, 0L, TargetKind.MEDIASTORE, "")
                        }
                        row.records.add(
                            ImportRecord(
                                batchId = batchId,
                                ok = f[2] == "1",
                                title = f[3],
                                sourceKey = f[4],
                                takenAt = f[5].toLongOrNull() ?: 0L,
                                importedAt = f[6].toLongOrNull() ?: 0L,
                                bytes = f[7].toLongOrNull() ?: -1L,
                                uri = f[8],
                                isPreview = f[9] == "1",
                                reason = f[10],
                            ),
                        )
                    }
                }
            } catch (e: Exception) {
                // 单行损坏不影响其余记录
            }
        }
    }

    /** 登记一个新批次（提交时调用，先落盘，进程死掉也认得出「未完成」）。 */
    @Synchronized
    fun startBatch(id: String, createdAt: Long, kind: TargetKind, containerLabel: String) {
        ensureLoaded()
        if (batches.containsKey(id)) return
        batches[id] = BatchRow(id, createdAt, kind, containerLabel)
        prune()
        persist()
    }

    /** 记一条结果；同一批次里同一 sourceKey 成功记录只保留第一条。 */
    @Synchronized
    fun add(record: ImportRecord) {
        ensureLoaded()
        val row = batches.getOrPut(record.batchId) {
            BatchRow(record.batchId, record.importedAt, TargetKind.MEDIASTORE, "")
        }
        if (!record.ok && row.records.any { it.ok && it.sourceKey == record.sourceKey }) return
        if (record.ok) {
            // 成功记录唯一；同一来源先前的失败记录被这次成功取代
            val dup = row.records.any { it.ok && it.sourceKey == record.sourceKey }
            if (dup) return
            row.records.removeAll { !it.ok && it.sourceKey == record.sourceKey }
        } else {
            row.records.removeAll { !it.ok && it.sourceKey == record.sourceKey }
        }
        row.records.add(record)
        persist()
    }

    /** 某批次里已经成功的来源键集合（重试时只补失败项）。 */
    @Synchronized
    fun succeededSourceKeys(batchId: String): Set<String> {
        ensureLoaded()
        return batches[batchId]?.records?.filter { it.ok }?.map { it.sourceKey }?.toSet() ?: emptySet()
    }

    /** 是否导入过（按来源键）。用于网格 ✓ 与被删照片的标记回收。 */
    @Synchronized
    fun wasImported(sourceKey: String): Boolean {
        ensureLoaded()
        return batches.values.any { row -> row.records.any { it.ok && it.sourceKey == sourceKey } }
    }

    @Synchronized
    fun batch(id: String): ImportBatch? {
        ensureLoaded()
        return batches[id]?.let { row ->
            ImportBatch(row.id, row.createdAt, row.targetKind, row.containerLabel, row.records.toList())
        }
    }

    /** 全部批次，新 -> 旧。 */
    @Synchronized
    fun all(): List<ImportBatch> {
        ensureLoaded()
        return batches.values
            .filter { it.records.isNotEmpty() || it.createdAt > 0 }
            .sortedByDescending { it.createdAt }
            .map { row ->
                ImportBatch(row.id, row.createdAt, row.targetKind, row.containerLabel, row.records.toList())
            }
    }

    /** 最近一次**有结果**的批次（全空的提交不冒充「最近一次导入」）。 */
    @Synchronized
    fun latest(): ImportBatch? = all().firstOrNull { it.records.isNotEmpty() }

    /** 某张本地文件被删除后，回收对应成功记录（不动同名的其他记录）。 */
    @Synchronized
    fun removeByUri(uri: String) {
        ensureLoaded()
        var changed = false
        for (row in batches.values) {
            val before = row.records.size
            row.records.removeAll { it.ok && it.uri == uri }
            if (row.records.size != before) changed = true
        }
        if (changed) persist()
    }

    /** 只保留最近 [MAX_BATCHES] 个批次，避免文件无限增长。 */
    private fun prune() {
        if (batches.size <= MAX_BATCHES) return
        val keep = batches.values.sortedByDescending { it.createdAt }.take(MAX_BATCHES).map { it.id }.toSet()
        batches.keys.retainAll(keep)
    }

    private fun persist() {
        val sb = StringBuilder()
        for (row in batches.values) {
            sb.append("B\t").append(row.id).append('\t')
                .append(row.createdAt).append('\t')
                .append(row.targetKind.name).append('\t')
                .append(sanitize(row.containerLabel)).append('\n')
            for (r in row.records) {
                sb.append("R\t").append(r.batchId).append('\t')
                    .append(if (r.ok) "1" else "0").append('\t')
                    .append(sanitize(r.title)).append('\t')
                    .append(sanitize(r.sourceKey)).append('\t')
                    .append(r.takenAt).append('\t')
                    .append(r.importedAt).append('\t')
                    .append(r.bytes).append('\t')
                    .append(sanitize(r.uri)).append('\t')
                    .append(if (r.isPreview) "1" else "0").append('\t')
                    .append(sanitize(r.reason)).append('\n')
            }
        }
        try {
            store.write(sb.toString())
        } catch (e: Exception) {
            // 落盘失败不影响本次会话内存状态
        }
    }

    private fun sanitize(s: String): String =
        if (s.indexOf('\t') < 0 && s.indexOf('\n') < 0) s
        else s.replace('\t', ' ').replace('\n', ' ')

    companion object {
        private const val MAX_BATCHES = 50

        /** 相机来源键：文件名 + 大小。 */
        fun sourceKey(title: String, sizeBytes: Long): String = title + "|" + sizeBytes
    }
}
