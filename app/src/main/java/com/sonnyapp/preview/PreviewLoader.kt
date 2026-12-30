package com.sonnyapp.preview

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.sonnyapp.core.dlna.DlnaItem
import com.sonnyapp.device.DeviceRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * 预览加载器：TN -> LRG（默认） -> ORG（显式渐进） 三级。
 *
 * ## 与下载共享缓存（ADR-2）
 *
 *  原图预览与导入复用已完成的缓存。已知原图长度时先校验字节数，
 *  未知长度时依赖 HTTP 响应校验；导入仅复用可核对长度的缓存。
 *
 * ## 内存与解码
 *
 *  - LRG（a6300 实测 1616x1080）解码到 ARGB_8888 约 7MB，直接进 32MB 内存 LRU；
 *    缩放观感需要全色深，这里**不用** RGB_565。
 *  - 先 inJustDecodeBounds 探尺寸，超过 2048 的按 2 的幂降采样。
 *  - 磁盘缓存 `cacheDir/previews`：LRU 256MB（原图很大，但看完就下是常态，
 *    留 256MB 能覆盖绝大多数「回看」场景；系统紧张时 cacheDir 本身可被清理）。
 */
class PreviewLoader(
    private val repo: DeviceRepository,
    cacheRoot: File,
    /** 相机身份：换机 / 换卡后同一文件名的缓存不得互相命中。 */
    private val deviceKey: () -> String = { "" },
) {

    private val mem = object : LruCache<String, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private val dir = File(cacheRoot, "previews")

    /** LRG 大预览（缩放上限即它的分辨率）。 */
    suspend fun loadLarge(item: DlnaItem): Bitmap? {
        val key = "L|" + key(item)
        mem.get(key)?.let { return it }
        // Only fetch an actual image preview for movies and RAW. A camera can list video
        // ORG first, and a reader can expose the full RAW stream via a content URI.
        val candidates = if (item.isVideo || item.isRaw) {
            listOfNotNull(item.previewUrl, item.thumbnailUrl).distinct().filter { it != item.originalUrl }
        } else listOfNotNull(item.previewUrl ?: item.thumbnailUrl)
        for (url in candidates) {
            val bmp = try {
                withContext(Dispatchers.IO) { decodeStream(url, MAX_PREVIEW_PX) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } ?: continue
            mem.put(key, bmp)
            return bmp
        }
        return null
    }

    /** 原图缓存文件；没有完成缓存返回 null。 */
    fun originalFile(item: DlnaItem): File? {
        if (!item.downloadIsOriginal || item.isRaw || item.isVideo) return null
        val f = File(dir, key(item) + ".jpg")
        val length = f.length()
        if (length <= 0 || (item.originalSize > 0 && length != item.originalSize)) return null
        return f.takeIf { validImage(it) }
    }

    /**
     * 流式拉取原图到缓存文件，边拉边报进度。返回完成的文件；失败返回 null。
     *
     * 大文件（10~20MB）直接进内存会 OOM，这里始终落盘 —— 后续区域解码（RegionZoomableImage）
     * 也只认文件路径。
     */
    suspend fun fetchOriginal(item: DlnaItem, onProgress: (Long) -> Unit): File? {
        if (item.isRaw || item.isVideo) return null
        val url = item.originalUrl ?: return null
        return withContext(Dispatchers.IO) {
            originalFile(item)?.let { return@withContext it }
            if (!dir.isDirectory && !dir.mkdirs()) return@withContext null
            val cacheKey = key(item)
            val tmp = try { File.createTempFile(cacheKey, ".part", dir) }
            catch (_: java.io.IOException) { return@withContext null }
            try {
                var contentLength = -1L
                val written = FileOutputStream(tmp).use { out ->
                    repo.downloadTo(url, out, onProgress) { contentLength = it }
                }
                if (written <= 0 || (contentLength > 0 && written != contentLength) ||
                    (item.originalSize > 0 && written != item.originalSize)) {
                    return@withContext null
                }
                if (!validImage(tmp) || key(item) != cacheKey) return@withContext null
                ensureActive()
                val fin = File(dir, "$cacheKey.jpg")
                if (!tmp.renameTo(fin)) return@withContext null
                trimDir()
                fin
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            } finally {
                tmp.delete()
            }
        }
    }

    /** 丢弃某条目的原图缓存（空间紧张 / 内容过期）。 */
    fun evictOriginal(item: DlnaItem) {
        File(dir, key(item) + ".jpg").delete()
    }

    fun evictAll() {
        mem.evictAll()
        dir.listFiles()?.forEach { it.delete() }
    }

    private fun key(item: DlnaItem): String =
        java.util.UUID.nameUUIDFromBytes(
            "${deviceKey()}|${item.id}|${item.title}|${item.date}|${item.originalSize}".toByteArray(),
        ).toString()

    private fun validImage(file: File): Boolean {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        return bounds.outWidth > 0 && bounds.outHeight > 0
    }

    private suspend fun decodeStream(url: String, maxPx: Int): Bitmap? {
        // Some cameras return the entire file when LRG is absent. Spool once for a bounds
        // pass instead of holding the compressed bytes and a full bitmap on the heap.
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) return null
        val tmp = File.createTempFile("large-", ".part", dir)
        try {
            val context = currentCoroutineContext()
            val stream = repo.openStream(url) ?: return null
            stream.use { input ->
                tmp.outputStream().use { output ->
                    val chunk = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        context.ensureActive()
                        val n = input.read(chunk)
                        if (n < 0) break
                        total += n
                        if (total > 64L * 1024 * 1024) return null
                        output.write(chunk, 0, n)
                    }
                }
            }
            context.ensureActive()
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(tmp.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleFor(bounds.outWidth, bounds.outHeight, maxPx)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            return BitmapFactory.decodeFile(tmp.absolutePath, opts)
        } finally {
            tmp.delete()
        }
    }

    private fun sampleFor(w: Int, h: Int, target: Int): Int {
        if (w <= 0 || h <= 0) return 1
        var s = 1
        val edge = maxOf(w, h)
        while (edge.toLong() > target.toLong() * s) s *= 2
        return s
    }

    /** 原图缓存裁剪到 256MB，按最后修改时间淘汰。 */
    private fun trimDir(maxBytes: Long = 256L * 1024 * 1024) {
        val files = dir.listFiles { f -> f.name.endsWith(".jpg") } ?: return
        var total = files.sumOf { it.length() }
        if (total <= maxBytes) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= maxBytes) break
            total -= f.length()
            f.delete()
        }
    }

    companion object {
        /** LRG 解码上限边长：2048 覆盖 1616x1080 全尺寸，再大就是浪费。 */
        private const val MAX_PREVIEW_PX = 2048
    }
}
