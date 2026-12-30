package com.sonnyapp.device

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.mtp.MtpConstants
import android.mtp.MtpDevice
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Size
import com.sonnyapp.core.dlna.DidlResult
import com.sonnyapp.core.dlna.DlnaItem
import kotlinx.coroutines.*
import java.io.*
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** An opened source owns its resource namespace. Only source metadata survives reconnection. */
internal abstract class WiredSource(val name: String, val key: String, val usbId: Int? = null) {
    protected val session = UUID.randomUUID().toString()
    protected val entries = ConcurrentHashMap<String, Entry>()
    protected data class Entry(val item: DlnaItem, val handle: Int = 0, val uri: Uri? = null)
    @Volatile protected var closed = false
    protected fun checkOpen() = check(!closed) { "设备已断开" }
    protected abstract suspend fun list(folder: String, rows: MutableList<DlnaItem>): Int
    protected abstract fun thumbnail(file: Entry, large: Boolean): ByteArray?
    protected abstract fun copy(file: Entry, output: OutputStream, progress: (Long) -> Unit): Long

    suspend fun browse(folder: String): DidlResult {
        val rows = ArrayList<DlnaItem>()
        return try {
            checkOpen()
            val missing = list(folder, rows)
            DidlResult(rows, rows.size, rows.size, failed = missing > 0,
                error = if (missing > 0) "$missing 个对象暂不可读" else null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DidlResult(rows, rows.size, rows.size, failed = true, error = e.message)
        }
    }

    private fun file(url: String): Entry {
        checkOpen()
        require(url.startsWith("wired://$session/")) { "请重新读取相机" }
        return entries[url.substringAfterLast('_')] ?: error("文件已失效")
    }

    fun readerUri(item: DlnaItem): Uri? = entries[item.id]?.takeIf { !closed && it.item == item }?.uri
    fun preview(url: String): InputStream? = thumbnail(file(url), url.contains("/LRG_"))?.inputStream()

    suspend fun download(url: String, out: OutputStream, progress: (Long) -> Unit, length: (Long) -> Unit): Long {
        val entry = file(url)
        require(entry.item.originalUrl == url)
        length(entry.item.originalSize)
        val job = currentCoroutineContext()
        return copy(entry, out) {
            job.ensureActive()
            checkOpen()
            progress(it)
        }
    }

    open fun close() { closed = true }

    protected fun Bitmap.jpeg(): ByteArray = ByteArrayOutputStream().use {
        check(compress(Bitmap.CompressFormat.JPEG, 90, it))
        it.toByteArray()
    }
}

/** A user-picked directory, never a destination unless configured separately. */
internal class ReaderSource(private val context: Context, private val tree: Uri) :
    WiredSource("读卡器 · " + DocumentsContract.getTreeDocumentId(tree).substringAfterLast('/').substringAfterLast(':')
        .ifBlank { "存储卡" }, sourceKey(tree.toString())) {
    private val resolver = context.contentResolver
    override suspend fun list(folder: String, rows: MutableList<DlnaItem>): Int {
        val doc = if (folder == "0") DocumentsContract.getTreeDocumentId(tree) else folder.removePrefix("doc:")
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, doc)
        val projection = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
        val job = currentCoroutineContext()
        val cursor = resolver.query(uri, projection, null, null, null) ?: error("目录无法读取，请重新选择")
        cursor.use {
            while (it.moveToNext()) {
                job.ensureActive()
                checkOpen()
                val id = it.getString(0) ?: continue
                val title = it.getString(1) ?: continue
                if (title.startsWith('.')) continue
                if (it.getString(2) == Document.MIME_TYPE_DIR) {
                    rows += DlnaItem("doc:$id", title = title, isContainer = true)
                } else {
                    val item = wiredItem(session, id, title, it.getLong(3).takeIf { n -> n > 0 } ?: -1L,
                        it.getLong(4)) ?: continue
                    entries[item.id] = Entry(item, uri = DocumentsContract.buildDocumentUriUsingTree(tree, id))
                    rows += item
                }
            }
        }
        return 0
    }

    override fun thumbnail(file: Entry, large: Boolean): ByteArray? {
        val uri = requireNotNull(file.uri)
        val target = if (large) 2304 else 400
        if (!large || file.item.isRaw || file.item.isVideo) {
            runCatching { resolver.loadThumbnail(uri, Size(target, target), null).jpeg() }.getOrNull()?.let { return it }
        }
        if (file.item.isVideo) {
            val reader = android.media.MediaMetadataRetriever()
            return try {
                reader.setDataSource(context, uri)
                reader.getScaledFrameAtTime(0, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC, target, target)?.jpeg()
            } finally { runCatching { reader.release() } }
        }
        if (file.item.isRaw) {
            return resolver.openInputStream(uri)?.use { androidx.exifinterface.media.ExifInterface(it).thumbnailBytes }
        }
        val src = android.graphics.ImageDecoder.createSource(resolver, uri)
        return android.graphics.ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
            val edge = maxOf(info.size.width, info.size.height)
            decoder.setTargetSampleSize(((edge + target - 1) / target).coerceAtLeast(1))
            decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
        }.jpeg()
    }

    override fun copy(file: Entry, output: OutputStream, progress: (Long) -> Unit): Long =
        resolver.openInputStream(requireNotNull(file.uri))?.use { copyChunks(it, output, progress) }
            ?: error("读卡器已拔出或文件不可读")
}

/** One MTP transaction at a time. No USB write, delete or vendor-specific command. */
internal class CameraUsbSource private constructor(
    private val mtp: MtpDevice, private val cache: File, private val stores: IntArray,
    device: UsbDevice, model: String, serial: String,
) : WiredSource("USB · " + cameraDisplayName(model, model).ifBlank { "相机" },
    sourceKey("usb|${device.vendorId}|${device.productId}|$model|$serial"), device.deviceId) {
    private val io = java.util.concurrent.locks.ReentrantLock(true)
    private inline fun <T> transaction(block: () -> T): T {
        io.lock()
        return try { checkOpen(); block() } finally { io.unlock() }
    }

    override suspend fun list(folder: String, rows: MutableList<DlnaItem>): Int {
        if (folder == "0") {
            stores.forEach { rows += DlnaItem("$it:-1", isContainer = true) }
            return 0
        }
        val storage = folder.substringBefore(':').toInt()
        val parent = folder.substringAfter(':').toInt()
        val handles = transaction {
            val ids = mtp.getObjectHandles(storage, 0, parent)
            if (parent == -1 && ids?.isNotEmpty() != true) mtp.getObjectHandles(storage, 0, 0) ?: ids else ids
        } ?: error("存储卡未就绪，请在相机上选择 MTP")
        var missing = 0
        val job = currentCoroutineContext()
        for (handle in handles) {
            job.ensureActive()
            val info = transaction { mtp.getObjectInfo(handle) }
            if (info == null) { missing++; continue }
            val title = info.name.orEmpty()
            if (info.format == MtpConstants.FORMAT_ASSOCIATION) {
                rows += DlnaItem("$storage:$handle", title = title, isContainer = true)
            } else {
                val bytes = info.compressedSizeLong.takeIf { it > 0 && it != 0xffffffffL } ?: -1L
                val time = info.dateCreated.takeIf { it > 0 } ?: info.dateModified
                val item = wiredItem(session, "$storage:$handle", title, bytes, time) ?: continue
                entries[item.id] = Entry(item, handle)
                rows += item
            }
        }
        return missing
    }

    override fun thumbnail(file: Entry, large: Boolean): ByteArray? {
        val thumb = { transaction { mtp.getThumbnail(file.handle)?.takeIf { it.isNotEmpty() } } }
        if (!large) runCatching { thumb() }.getOrNull()?.let { return it }
        if (file.item.isRaw || file.item.isVideo || file.item.originalSize !in 1L..(48L shl 20)) return thumb()
        val bytes = transaction { mtp.getObject(file.handle, file.item.originalSize.toInt()) } ?: return thumb()
        if (large) return bytes
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val options = BitmapFactory.Options().apply { inSampleSize = maxOf(bounds.outWidth, bounds.outHeight, 400) / 400 }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.jpeg()
    }

    override fun copy(file: Entry, output: OutputStream, progress: (Long) -> Unit): Long {
        val size = file.item.originalSize
        val buffer = ByteArray(512 * 1024)
        var done = 0L
        while (done < size) {
            val want = minOf(size - done, buffer.size.toLong())
            val read = try {
                transaction {
                    if (done + want > 0xffffffffL) mtp.getPartialObject64(file.handle, done, want, buffer)
                    else mtp.getPartialObject(file.handle, done, want, buffer)
                }
            } catch (_: IOException) { -1L }
            if (read !in 1..want) {
                if (done > 0) error("USB 读取中断，请重试")
                break
            }
            output.write(buffer, 0, read.toInt())
            done += read
            progress(done)
        }
        if (done > 0) return done
        // Older bodies only implement GetObject. Never allocate an entire video on the heap.
        if (size > 0) check(cache.usableSpace > size + 32L * 1024 * 1024) { "USB 临时文件空间不足" }
        val temp = File.createTempFile("mtp-", ".part", cache)
        try {
            val ok = ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_WRITE).use { fd ->
                transaction { mtp.importFile(file.handle, fd) }
            }
            check(ok) { "相机未提供完整文件" }
            return temp.inputStream().use { copyChunks(it, output, progress) }
        } finally { temp.delete() }
    }

    override fun close() {
        super.close()
        kotlin.concurrent.thread(name = "sonny-mtp-close", isDaemon = true) {
            io.lock()
            try { mtp.close() } finally { io.unlock() }
        }
    }

    companion object {
        suspend fun open(context: Context, device: UsbDevice): CameraUsbSource {
            val manager = context.getSystemService(UsbManager::class.java)
            check(manager.hasPermission(device)) { "请允许 SonnyLink 访问 USB 相机" }
            val conn = manager.openDevice(device) ?: error("USB 设备正在使用或已拔出")
            val mtp = MtpDevice(device)
            try {
                check(mtp.open(conn)) { "无法打开相机，请将 USB 连接设为 MTP，关闭其他传图应用" }
                var stores = mtp.storageIds
                for (i in 1..5) {
                    if (stores?.isNotEmpty() == true) break
                    delay(400)
                    stores = mtp.storageIds
                }
                val info = mtp.deviceInfo
                return CameraUsbSource(mtp, context.cacheDir,
                    stores?.takeIf { it.isNotEmpty() } ?: error("没有可读取的存储卡，请在相机上选择 MTP"),
                    device, info?.model ?: device.productName.orEmpty(), info?.serialNumber.orEmpty())
            } catch (e: Throwable) {
                mtp.close()
                conn.close()
                throw e
            }
        }
    }
}
