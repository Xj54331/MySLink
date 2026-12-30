package com.sonnyapp.album

import android.app.PendingIntent
import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import com.sonnyapp.core.importer.ImportBatch
import com.sonnyapp.core.importer.ImportRecord
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** 可浏览条目。拍摄时间优先用相机记录，防止系统在导入时重写 DATE_TAKEN。 */
internal data class LocalPhoto(
    val key: String,
    val name: String,
    val dateMillis: Long,
    val importedAt: Long,
    val size: Long,
    val mime: String,
    val width: Int = 0,
    val height: Int = 0,
    val isPreview: Boolean = false,
    val document: Boolean = false,
    val duration: Long = 0,
) {
    val uri: Uri get() = Uri.parse(key)
    val video = mime.startsWith("video/")
    val raw = !isPreview && mime.startsWith("image/x-")
    val proxy = video && name.contains("_proxy_", ignoreCase = true)

    fun matches(filter: AlbumFilter) = when (filter) {
        AlbumFilter.ALL -> true
        AlbumFilter.PHOTO -> !raw && !video
        AlbumFilter.RAW -> raw
        AlbumFilter.VIDEO -> video
        AlbumFilter.PREVIEW -> isPreview
        AlbumFilter.PROXY -> proxy
    }
}

internal fun ImportRecord.asLocalPhoto() = LocalPhoto(
    key = uri,
    name = title,
    dateMillis = takenAt.takeIf { it > 0 } ?: importedAt,
    importedAt = importedAt,
    size = bytes.coerceAtLeast(0),
    mime = if (isPreview) "image/jpeg" else mediaMime(title, null),
    isPreview = isPreview,
    document = !uri.startsWith("content://media/"),
)

/** 只以保存 URI 关联记录。缺失文件保留在批次详情以提示用户，不能借同名文件补齐。 */
internal fun ImportBatch.localItems(available: Map<String, LocalPhoto>): List<LocalPhoto> =
    records.asSequence().filter { it.ok && it.uri.startsWith("content://") }.distinctBy { it.uri }
        .map { available[it.uri] ?: it.asLocalPhoto() }.toList()

internal data class AlbumSnapshot(
    val photos: List<LocalPhoto> = emptyList(),
    val warning: String? = null,
)

internal class AlbumRepository(private val context: Context) {
    private val resolver = context.contentResolver
    private val images = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    private val videos = MediaStore.Video.Media.EXTERNAL_CONTENT_URI

    // 每个源独立刷新。单个提供方暂时不可用时保留它的缓存，不影响其他目录。
    private val lastGood = mutableMapOf<Uri, List<LocalPhoto>>()

    fun query(batches: List<ImportBatch>): AlbumSnapshot {
        val records = batches.asSequence().flatMap { it.records.asSequence() }
            .filter { it.ok && it.uri.startsWith("content://") }.distinctBy { it.uri }
            .associateBy { it.uri }
        val failed = mutableSetOf<String>()
        val all = LinkedHashMap<String, LocalPhoto>()
        val active = mutableSetOf<Uri>()
        fun load(source: Uri, label: String, reader: () -> List<LocalPhoto>) {
            active.add(source)
            try {
                lastGood[source] = reader()
            } catch (e: Exception) {
                Log.w("AlbumRepository", "$label 读取失败：${e.javaClass.simpleName}")
                failed.add(label)
            }
            for (photo in lastGood[source].orEmpty()) {
                if (!photo.document || photo.key in records) all[photo.key] = photo
            }
        }
        load(images, "图片") { queryMedia(images, "Pictures/SonnyLink", records) }
        load(videos, "视频") { queryMedia(videos, "Movies/SonnyLink", records) }

        // 只扫描有成功记录的树，按文档 ID 白名单读取。一次批量查询代替 N 个跨进程调用。
        val documents = records.values.filterNot { it.uri.startsWith("content://media/") }
        val trees = documents.groupBy { record ->
            runCatching {
                val uri = Uri.parse(record.uri)
                DocumentsContract.buildChildDocumentsUriUsingTree(
                    uri, DocumentsContract.getTreeDocumentId(uri),
                )
            }.getOrNull()
        }
        for ((tree, members) in trees) {
            if (tree == null) {
                failed.add("自选目录")
                continue
            }
            load(tree, "自选目录") { queryDocuments(tree, members) }
        }
        lastGood.keys.retainAll(active)
        val warning = if (failed.isEmpty()) null
        else failed.joinToString("、") + "读取失败，请检查目录授权后重试"
        return AlbumSnapshot(all.values.toList(), warning)
    }

    private fun queryMedia(
        collection: Uri,
        folder: String,
        records: Map<String, ImportRecord>,
    ): List<LocalPhoto> {
        val projection = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT, MediaStore.MediaColumns.MIME_TYPE,
        ) + (if (collection == videos) arrayOf(MediaStore.MediaColumns.DURATION) else emptyArray())
        val path = MediaStore.MediaColumns.RELATIVE_PATH
        val selection = "($path = ? OR $path LIKE ?) AND ${MediaStore.MediaColumns.IS_PENDING}=0"
        val out = ArrayList<LocalPhoto>()
        val cursor = checkNotNull(resolver.query(
            collection, projection, selection, arrayOf(folder, "$folder/%"), null,
        ))
        cursor.use { c ->
            while (c.moveToNext()) {
                val key = ContentUris.withAppendedId(collection, c.getLong(0)).toString()
                val record = records[key]
                val name = c.getString(1) ?: continue
                val saved = record?.importedAt?.takeIf { it > 0 } ?: c.getLong(3) * 1000
                val taken = record?.takenAt?.takeIf { it > 0 } ?: c.getLong(2).takeIf { it > 0 } ?: saved
                out += LocalPhoto(
                    key = key, name = name, dateMillis = taken, importedAt = saved,
                    size = c.getLong(4).coerceAtLeast(0), width = c.getInt(5), height = c.getInt(6),
                    mime = mediaMime(name, c.getString(7)),
                    isPreview = record?.isPreview == true || name.contains("_预览"),
                    duration = if (collection == videos) c.getLong(8) else 0,
                )
            }
        }
        return out
    }

    private fun queryDocuments(tree: Uri, records: List<ImportRecord>): List<LocalPhoto> {
        val expected = records.associateBy { DocumentsContract.getDocumentId(Uri.parse(it.uri)) }
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        val out = ArrayList<LocalPhoto>()
        checkNotNull(resolver.query(tree, columns, null, null, null)).use { c ->
            while (c.moveToNext()) {
                val record = expected[c.getString(0)] ?: continue
                val name = c.getString(1) ?: record.title
                out += record.asLocalPhoto().copy(
                    name = name, size = if (c.isNull(2)) record.bytes.coerceAtLeast(0) else c.getLong(2),
                    mime = mediaMime(name, c.getString(3)),
                )
            }
        }
        return out
    }

    fun observe(): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { trySend(Unit) }
        }
        for (source in listOf(images, videos)) {
            runCatching { resolver.registerContentObserver(source, true, observer) }
        }
        awaitClose { runCatching { resolver.unregisterContentObserver(observer) } }
    }

    fun trashRequest(photo: LocalPhoto): PendingIntent? {
        if (Build.VERSION.SDK_INT < 30 || photo.document) return null
        return runCatching { MediaStore.createTrashRequest(resolver, listOf(photo.uri), true) }.getOrNull()
    }

    /** 系统回收站确认后再次核实，查询失败保留记录，不擅自升级为永久删除。 */
    fun isTrashed(photo: LocalPhoto): Boolean = runCatching {
        if (Build.VERSION.SDK_INT < 30 || photo.document) return false
        resolver.query(photo.uri, arrayOf(MediaStore.MediaColumns.IS_TRASHED), null, null, null)
            ?.use { !it.moveToFirst() || it.getInt(0) == 1 } == true
    }.getOrDefault(false)

    /** 仅在明确确认“永久删除”后调用。 */
    fun delete(photo: LocalPhoto): Boolean = runCatching {
        if (photo.document) DocumentsContract.deleteDocument(resolver, photo.uri)
        else resolver.delete(photo.uri, null, null) > 0
    }.getOrDefault(false)
}
