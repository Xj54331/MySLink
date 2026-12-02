package com.sonnyapp.preview

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.media.ExifInterface
import android.net.Uri
import android.util.Log
import android.util.LruCache
import java.io.File
import java.io.FileNotFoundException

/** 一张待显示的照片：优先用 URI（SAF / 媒体库），有可读文件路径时顺带给出。 */
data class PhotoSource(
    val key: String,
    val uri: Uri? = null,
    val filePath: String? = null,
) {
    companion object {
        fun ofUri(uri: Uri, stableKey: String = uri.toString()) =
            PhotoSource(key = stableKey, uri = uri)

        fun ofFile(path: String) = PhotoSource(key = "file:$path", filePath = path)
    }
}

/** 读不出来的三种原因 —— 页面上要给不同的话。 */
enum class PhotoError { GONE, DENIED, DECODE }

class PhotoException(val kind: PhotoError) : Exception(kind.name)

/** 图片元信息：原图像素尺寸 + EXIF 方向。 */
data class PhotoMeta(val width: Int, val height: Int, val orientation: Int) {
    val displayWidth: Int get() = ViewerMath.displayWidth(width, height, orientation)
    val displayHeight: Int get() = ViewerMath.displayHeight(width, height, orientation)
    val affine: Affine get() = Affine.forOrientation(orientation, width.toFloat(), height.toFloat())
}

/** 一块已解码的区域 + 它对应的原图矩形与采样倍率。 */
data class RegionBitmap(val rect: Rect, val sample: Int, val bitmap: Bitmap)

/**
 * 本地照片的解码入口。
 *
 * 三条路径，按可靠性从高到低：
 *  1. 可读文件路径 —— 直接用 BitmapRegionDecoder
 *  2. content URI 的随机访问描述符 —— 大多数媒体库 / MediaStore 都支持
 *  3. 限量复制到私有缓存后再区域解码 —— 少数只给顺序流的提供方（云盘、某些 SAF 实现）
 *
 * 所有解码都**不**应用 EXIF 旋转：方向交给绘制阶段的仿射矩阵统一处理，
 * 这样「区域解码」的坐标和「整图」的坐标系始终一致。
 */
object PhotoStore {

    private const val TAG = "PhotoStore"

    /** 整图（低清）缓存：滑动来回时不重复解码。上限按字节计约 4 张 2048px。 */
    private val baseCache = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    /** 已经复制到私有缓存的 URI，避免每帧重复复制。 */
    private val materialized = HashMap<String, File>()

    /** 读尺寸与方向。失败时按原因抛 [PhotoException]。 */
    fun meta(context: Context, src: PhotoSource): PhotoMeta {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        var orientation = ExifInterface.ORIENTATION_NORMAL
        try {
            val path = src.filePath
            if (path != null) {
                BitmapFactory.decodeFile(path, opts)
                orientation = readOrientation { ExifInterface(path) }
            } else {
                val uri = src.uri ?: throw PhotoException(PhotoError.GONE)
                // 注意：inJustDecodeBounds 时 decodeStream 按设计返回 null，
                // 所以「流打开成功」必须单独判断，不能拿解码返回值当判据 ——
                // 否则每张只有 URI 的照片都会被误判成「文件已删除」。
                val ins = openStream(context, uri) ?: throw PhotoException(PhotoError.GONE)
                ins.use { BitmapFactory.decodeStream(it, null, opts) }
                orientation = readOrientation {
                    openStream(context, uri)?.use { ExifInterface(it) }
                        ?: throw FileNotFoundException()
                }
            }
        } catch (e: PhotoException) {
            throw e
        } catch (e: SecurityException) {
            throw PhotoException(PhotoError.DENIED)
        } catch (e: FileNotFoundException) {
            throw PhotoException(PhotoError.GONE)
        } catch (e: Exception) {
            Log.w(TAG, "meta failed ${src.key}: ${e.javaClass.simpleName} ${e.message}")
            throw PhotoException(PhotoError.DECODE)
        }
        if (opts.outWidth <= 0 || opts.outHeight <= 0) throw PhotoException(PhotoError.DECODE)
        return PhotoMeta(opts.outWidth, opts.outHeight, orientation)
    }

    private inline fun readOrientation(block: () -> ExifInterface): Int = try {
        block().getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    } catch (e: Exception) {
        ExifInterface.ORIENTATION_NORMAL
    }

    /** 整图低清版（长边不超过 [maxEdge]），用于首帧占位和放大时的底图。 */
    fun base(context: Context, src: PhotoSource, maxEdge: Int): Bitmap? {
        baseCache.get(src.key)?.let { if (!it.isRecycled) return it }
        val bmp = try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            // 同上：边界解码返回 null 是正常的，这里只看流能不能打开
            val probe = openInput(context, src) ?: return null
            probe.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val sample = ViewerMath.sampleFor(
                maxOf(bounds.outWidth, bounds.outHeight).toFloat(), maxEdge.toFloat(),
            )
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            openInput(context, src)?.use { BitmapFactory.decodeStream(it, null, opts) }
        } catch (e: SecurityException) {
            null
        } catch (e: FileNotFoundException) {
            null
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "base OOM for ${src.key}")
            null
        } catch (e: Exception) {
            null
        }
        if (bmp != null) baseCache.put(src.key, bmp)
        return bmp
    }

    /**
     * 只解码 [rect]（原图坐标），按 [sample] 降采样。
     *
     * 返回的位图尺寸 ≈ rect/sample —— 绘制时源矩形必须是位图自身边界，
     * 不能拿原图坐标当源矩形（那会把整张图压缩进小位图里）。
     */
    fun region(context: Context, src: PhotoSource, rect: Rect, sample: Int): Bitmap? {
        if (rect.width() <= 0 || rect.height() <= 0) return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample.coerceAtLeast(1)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return try {
            withDecoder(context, src) { dec ->
                val bounds = Rect(rect)
                val safe = Rect(
                    bounds.left.coerceIn(0, dec.width - 1),
                    bounds.top.coerceIn(0, dec.height - 1),
                    bounds.right.coerceIn(1, dec.width),
                    bounds.bottom.coerceIn(1, dec.height),
                )
                if (safe.width() <= 0 || safe.height() <= 0) null else dec.decodeRegion(safe, opts)
            }
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "region OOM ${rect.width()}x${rect.height()} sample=$sample")
            null
        } catch (e: Exception) {
            null
        }
    }

    private inline fun <T> withDecoder(
        context: Context,
        src: PhotoSource,
        block: (BitmapRegionDecoder) -> T?,
    ): T? {
        src.filePath?.let { path ->
            runCatching { BitmapRegionDecoder.newInstance(path, false) }.getOrNull()?.let { dec ->
                try {
                    return block(dec)
                } finally {
                    dec.recycle()
                }
            }
        }
        val uri = src.uri ?: return null

        // 1) 随机访问描述符：解码期间必须保持打开，所以不用 use{}
        runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.let { pfd ->
                try {
                    val dec = BitmapRegionDecoder.newInstance(pfd.fileDescriptor, false)
                        ?: return@let null
                    try {
                        return block(dec)
                    } finally {
                        dec.recycle()
                    }
                } finally {
                    pfd.close()
                }
            }
        }

        // 2) 顺序流提供方：复制一份到私有缓存，之后复用
        val copy = materialize(context, uri) ?: return null
        return runCatching { BitmapRegionDecoder.newInstance(copy.absolutePath, false) }
            .getOrNull()
            ?.let { dec ->
                try {
                    block(dec)
                } finally {
                    dec.recycle()
                }
            }
    }

    private fun materialize(context: Context, uri: Uri): File? {
        materialized[uri.toString()]?.let { if (it.length() > 0) return it }
        return try {
            val dir = File(context.cacheDir, "photo-region").apply { mkdirs() }
            val name = Integer.toHexString(uri.toString().hashCode()) + ".img"
            val out = File(dir, name)
            if (out.length() > 0) {
                materialized[uri.toString()] = out
                return out
            }
            val tmp = File(dir, "$name.part")
            openStream(context, uri)?.use { ins ->
                tmp.outputStream().use { os -> ins.copyTo(os, 256 * 1024) }
            } ?: return null
            if (!tmp.renameTo(out)) {
                tmp.delete()
                return null
            }
            materialized[uri.toString()] = out
            out
        } catch (e: Exception) {
            Log.w(TAG, "materialize failed: ${e.javaClass.simpleName}")
            null
        }
    }

    private fun openStream(context: Context, uri: Uri) =
        context.contentResolver.openInputStream(uri)

    private fun openInput(context: Context, src: PhotoSource) =
        src.filePath?.let { File(it).inputStream() } ?: src.uri?.let { openStream(context, it) }

    /** 清掉某张图的整图缓存（删除照片后调用）。 */
    fun forget(key: String) {
        baseCache.remove(key)
    }
}
