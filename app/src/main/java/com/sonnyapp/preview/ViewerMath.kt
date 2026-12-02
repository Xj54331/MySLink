package com.sonnyapp.preview

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 查看器里所有「坐标换算」都放这里 —— 纯 Kotlin，没有 Android 依赖，
 * 可以在 JVM 单元测试里逐条钉死（EXIF 方向、适屏、平移上限、采样倍率）。
 *
 * 坐标有两套：
 *  - **原图坐标**：解码出来的像素坐标系（未旋转，JPEG 里存的那份）
 *  - **显示坐标**：应用了 EXIF 方向之后的坐标系（用户看到的朝向）
 */

/** 4×4 里的仿射部分：x' = a·x + b·y + tx，y' = c·x + d·y + ty。 */
data class Affine(
    val a: Float = 1f,
    val b: Float = 0f,
    val tx: Float = 0f,
    val c: Float = 0f,
    val d: Float = 1f,
    val ty: Float = 0f,
) {
    fun mapX(x: Float, y: Float): Float = a * x + b * y + tx
    fun mapY(x: Float, y: Float): Float = c * x + d * y + ty

    /** android.graphics.Matrix 的值数组（行优先，第三行固定 0,0,1）。 */
    fun matrixValues(): FloatArray = floatArrayOf(a, b, tx, c, d, ty, 0f, 0f, 1f)

    companion object {
        val IDENTITY = Affine()

        /**
         * EXIF 方向 → 原图到显示的变换。
         *
         * 公式按「把原图转多少度」直接写出：
         *  2 左右翻 · 3 转 180 · 4 上下翻 · 5 转置 · 6 顺时针 90 · 7 反转置 · 8 逆时针 90
         */
        fun forOrientation(orientation: Int, ow: Float, oh: Float): Affine = when (orientation) {
            2 -> Affine(-1f, 0f, ow, 0f, 1f, 0f)
            3 -> Affine(-1f, 0f, ow, 0f, -1f, oh)
            4 -> Affine(1f, 0f, 0f, 0f, -1f, oh)
            5 -> Affine(0f, 1f, 0f, 1f, 0f, 0f)
            6 -> Affine(0f, -1f, oh, 1f, 0f, 0f)
            7 -> Affine(0f, -1f, oh, -1f, 0f, ow)
            8 -> Affine(0f, 1f, 0f, -1f, 0f, ow)
            else -> IDENTITY
        }

        /** 5~8 这四种方向会交换宽高。 */
        fun swapsAxes(orientation: Int): Boolean = orientation in 5..8
    }
}

/** 浮点矩形（不依赖 android.graphics.RectF，方便单测）。 */
data class FRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val isEmpty: Boolean get() = width <= 0f || height <= 0f

    fun contains(o: FRect): Boolean =
        o.left >= left && o.top >= top && o.right <= right && o.bottom <= bottom

    fun clampTo(w: Float, h: Float): FRect = FRect(
        left.coerceIn(0f, w), top.coerceIn(0f, h),
        right.coerceIn(0f, w), bottom.coerceIn(0f, h),
    )
}

object ViewerMath {

    /** 显示坐标下的图片尺寸（EXIF 旋转会交换宽高）。 */
    fun displayWidth(ow: Int, oh: Int, orientation: Int): Int =
        if (Affine.swapsAxes(orientation)) oh else ow

    fun displayHeight(ow: Int, oh: Int, orientation: Int): Int =
        if (Affine.swapsAxes(orientation)) ow else oh

    /**
     * 适屏比例（contain）：整图完整放进视口，允许一侧留空。
     * 用**显示**坐标下的宽高算，横图上下留白、竖图左右留白。
     */
    fun fitScale(dw: Int, dh: Int, viewW: Float, viewH: Float): Float {
        if (dw <= 0 || dh <= 0 || viewW <= 0f || viewH <= 0f) return 0f
        return min(viewW / dw.toFloat(), viewH / dh.toFloat())
    }

    /**
     * 单轴最大平移量：缩放后超出视口的那一半。
     * 图片没有超出时（例如适屏时较短的那一边）返回 0 —— 不允许拖出空白。
     */
    fun panLimit(scaledSize: Float, viewSize: Float): Float =
        max(0f, (scaledSize - viewSize) / 2f)

    /** 把偏移夹进合法范围，保证图片边缘不会离开视口边缘。 */
    fun clampOffset(
        offsetX: Float,
        offsetY: Float,
        effScale: Float,
        dw: Int,
        dh: Int,
        viewW: Float,
        viewH: Float,
    ): Pair<Float, Float> {
        if (effScale <= 0f) return 0f to 0f
        val limX = panLimit(dw * effScale, viewW)
        val limY = panLimit(dh * effScale, viewH)
        return offsetX.coerceIn(-limX, limX) to offsetY.coerceIn(-limY, limY)
    }

    /**
     * 以 [anchor]（视口坐标）为中心缩放到 [targetScale] 后的偏移。
     *
     * 推导：图片中心在屏幕上是 `center + offset`，锚点到中心的向量为 v；
     * 缩放后该向量变成 v·k，要保持锚点下的像素不动，新中心 = anchor − v·k，
     * 于是新偏移 = offset + v·(1 − k)。
     */
    fun offsetForZoom(
        offsetX: Float,
        offsetY: Float,
        anchorX: Float,
        anchorY: Float,
        viewW: Float,
        viewH: Float,
        oldScale: Float,
        newScale: Float,
    ): Pair<Float, Float> {
        if (oldScale <= 0f) return 0f to 0f
        val k = newScale / oldScale
        val cx = viewW / 2f
        val cy = viewH / 2f
        val vx = anchorX - cx - offsetX
        val vy = anchorY - cy - offsetY
        return (offsetX + vx * (1f - k)) to (offsetY + vy * (1f - k))
    }

    /**
     * 当前视口对应的**显示坐标**矩形。
     * 中心是图片中心减去偏移（偏移为正代表内容向右/下移动）。
     */
    fun viewportInDisplay(
        dw: Int,
        dh: Int,
        viewW: Float,
        viewH: Float,
        effScale: Float,
        offsetX: Float,
        offsetY: Float,
        margin: Float = 1f,
    ): FRect? {
        if (dw <= 0 || dh <= 0 || effScale <= 0f || viewW <= 0f || viewH <= 0f) return null
        val halfW = viewW / effScale / 2f * margin
        val halfH = viewH / effScale / 2f * margin
        val cx = dw / 2f - offsetX / effScale
        val cy = dh / 2f - offsetY / effScale
        return FRect(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
    }

    /**
     * 显示坐标矩形 → 原图坐标矩形。
     *
     * 8 种方向都是「转 90° 的整数倍 + 可选的镜像」，矩形映射后仍是轴对齐矩形，
     * 所以只要把四个角映射过去取包围盒。
     */
    fun displayToOriginal(rect: FRect, affine: Affine): FRect {
        val xs = floatArrayOf(
            affine.mapX(rect.left, rect.top), affine.mapX(rect.right, rect.top),
            affine.mapX(rect.left, rect.bottom), affine.mapX(rect.right, rect.bottom),
        )
        val ys = floatArrayOf(
            affine.mapY(rect.left, rect.top), affine.mapY(rect.right, rect.top),
            affine.mapY(rect.left, rect.bottom), affine.mapY(rect.right, rect.bottom),
        )
        return FRect(xs.min(), ys.min(), xs.max(), ys.max())
    }

    /**
     * 解码采样倍率：让「区域的长边 / sample」落在屏幕像素的 [targetPx] 附近。
     * 只返回 2 的幂（BitmapFactory 的 inSampleSize 只认这个）。
     */
    fun sampleFor(regionLongEdge: Float, targetPx: Float): Int {
        if (regionLongEdge <= 0f || targetPx <= 0f) return 1
        var s = 1
        while (regionLongEdge / (s * 2) >= targetPx && s < 16) s *= 2
        return s
    }

    /** 解码分辨率的「够用」判断：放大越多，要求的采样倍率越小（图越清晰）。 */
    fun needsSharper(cachedSample: Int, wantedSample: Int): Boolean = wantedSample < cachedSample

    /** 量化：手势高频更新时用整数档位去抖，避免每帧都解码。 */
    fun quantize(value: Float, step: Float): Float =
        if (step <= 0f) value else (value / step).roundToInt() * step
}
