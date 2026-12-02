package com.sonnyapp.preview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 查看器的坐标数学：这些数字一旦错了，表现是「照片被裁掉一角」或者
 * 「拖到边上突然跳回来」，在真机上很难复现定位。所以逐条钉死。
 */
class ViewerMathTest {

    private val eps = 0.001f

    private fun assertNear(expected: Float, actual: Float, msg: String) {
        assertTrue("$msg: expected $expected, got $actual", kotlin.math.abs(expected - actual) < 0.01f)
    }

    /* ---------------- EXIF 方向 ---------------- */

    @Test
    fun `EXIF 1 保持原样`() {
        val a = Affine.forOrientation(1, 400f, 300f)
        assertNear(10f, a.mapX(10f, 20f), "x")
        assertNear(20f, a.mapY(10f, 20f), "y")
        assertEquals(400, ViewerMath.displayWidth(400, 300, 1))
        assertEquals(300, ViewerMath.displayHeight(400, 300, 1))
    }

    @Test
    fun `EXIF 3 旋转 180 度`() {
        val a = Affine.forOrientation(3, 400f, 300f)
        // 左上角跑到右下角
        assertNear(400f, a.mapX(0f, 0f), "x")
        assertNear(300f, a.mapY(0f, 0f), "y")
    }

    @Test
    fun `EXIF 6 顺时针 90 度 宽高交换`() {
        val a = Affine.forOrientation(6, 400f, 300f)
        // 原图左上 (0,0) -> 显示右上 (300, 0)
        assertNear(300f, a.mapX(0f, 0f), "x")
        assertNear(0f, a.mapY(0f, 0f), "y")
        // 原图左下 (0,300) -> 显示左上 (0,0)
        assertNear(0f, a.mapX(0f, 300f), "x")
        assertNear(0f, a.mapY(0f, 300f), "y")
        assertEquals(300, ViewerMath.displayWidth(400, 300, 6))
        assertEquals(400, ViewerMath.displayHeight(400, 300, 6))
    }

    @Test
    fun `EXIF 8 逆时针 90 度 宽高交换`() {
        val a = Affine.forOrientation(8, 400f, 300f)
        // 原图左上 (0,0) -> 显示左下 (0, 400)
        assertNear(0f, a.mapX(0f, 0f), "x")
        assertNear(400f, a.mapY(0f, 0f), "y")
        assertEquals(300, ViewerMath.displayWidth(400, 300, 8))
        assertEquals(400, ViewerMath.displayHeight(400, 300, 8))
    }

    @Test
    fun `八种方向的四个角都落在显示矩形内`() {
        val ow = 400f
        val oh = 300f
        for (o in 1..8) {
            val a = Affine.forOrientation(o, ow, oh)
            val dw = ViewerMath.displayWidth(ow.toInt(), oh.toInt(), o).toFloat()
            val dh = ViewerMath.displayHeight(ow.toInt(), oh.toInt(), o).toFloat()
            for (x in listOf(0f, ow)) {
                for (y in listOf(0f, oh)) {
                    val mx = a.mapX(x, y)
                    val my = a.mapY(x, y)
                    assertTrue("方向 $o 角点越界 ($mx,$my) 不在 ${dw}x$dh", mx in -0.01f..dw + 0.01f)
                    assertTrue("方向 $o 角点越界 ($mx,$my) 不在 ${dw}x$dh", my in -0.01f..dh + 0.01f)
                }
            }
        }
    }

    @Test
    fun `方向 5 到 8 才交换宽高`() {
        for (o in 1..8) {
            assertEquals("方向 $o", o in 5..8, Affine.swapsAxes(o))
        }
    }

    /* ---------------- 适屏与平移 ---------------- */

    @Test
    fun `横图适屏取宽的比值 上下留白`() {
        // 图 4000x3000（4:3 横），视口 1080x2000（竖屏）
        val fit = ViewerMath.fitScale(4000, 3000, 1080f, 2000f)
        assertNear(0.27f, fit, "fit")
        // 高度方向没占满：允许上下留白，且不允许平移
        assertEquals(0f, ViewerMath.panLimit(3000 * fit, 2000f), eps)
    }

    @Test
    fun `竖图适屏取高的比值 左右留白`() {
        // 2000x4000 竖图放进 1080x2000：高度先到顶，宽度留白
        val fit = ViewerMath.fitScale(2000, 4000, 1080f, 2000f)
        assertNear(0.5f, fit, "fit")
        assertEquals(0f, ViewerMath.panLimit(2000 * fit, 1080f), eps)
    }

    @Test
    fun `平移上限是超出视口的一半`() {
        // 缩放后 2000 宽，视口 1080 -> 只能各方向拖 460
        assertNear(460f, ViewerMath.panLimit(2000f, 1080f), "limit")
        // 小于视口时为 0（不出现拖出空白）
        assertEquals(0f, ViewerMath.panLimit(800f, 1080f), eps)
    }

    @Test
    fun `偏移会被夹在合法范围内`() {
        val (x, y) = ViewerMath.clampOffset(
            offsetX = 9999f, offsetY = -9999f,
            effScale = 0.5f, dw = 4000, dh = 3000, viewW = 1080f, viewH = 2000f,
        )
        // 缩放后 2000x1500：x 上限 (2000-1080)/2=460，y 上限 0（比视口矮）
        assertNear(460f, x, "x")
        assertEquals(0f, y, eps)
    }

    @Test
    fun `缩放锚点下的像素保持不动`() {
        val vw = 1080f
        val vh = 2000f
        val fit = 0.27f
        val oldScale = 1f
        val newScale = 2.5f
        val ox = 0f
        val oy = 0f
        val ax = 800f
        val ay = 600f

        // 锚点对应的图片像素（以图片中心为原点）
        fun imgPoint(scale: Float, offsetX: Float, offsetY: Float): Pair<Float, Float> {
            val px = (ax - vw / 2f - offsetX) / (fit * scale)
            val py = (ay - vh / 2f - offsetY) / (fit * scale)
            return px to py
        }

        val (beforeX, beforeY) = imgPoint(oldScale, ox, oy)
        val (nx, ny) = ViewerMath.offsetForZoom(ox, oy, ax, ay, vw, vh, oldScale, newScale)
        val (afterX, afterY) = imgPoint(newScale, nx, ny)

        assertNear(beforeX, afterX, "锚点像素 x")
        assertNear(beforeY, afterY, "锚点像素 y")
    }

    /* ---------------- 视口 -> 原图 ---------------- */

    @Test
    fun `适屏时视口覆盖整张图`() {
        val rect = ViewerMath.viewportInDisplay(
            dw = 4000, dh = 3000, viewW = 1080f, viewH = 2000f,
            effScale = 0.27f, offsetX = 0f, offsetY = 0f,
        )!!
        assertTrue("左", rect.left <= 0.01f)
        assertTrue("上", rect.top <= 0.01f)
        assertTrue("右", rect.right >= 3999f)
        assertTrue("下", rect.bottom >= 2999f)
    }

    @Test
    fun `放大 4 倍后视口只覆盖四分之一宽`() {
        val fit = ViewerMath.fitScale(4000, 3000, 1080f, 2000f)
        val rect = ViewerMath.viewportInDisplay(
            dw = 4000, dh = 3000, viewW = 1080f, viewH = 2000f,
            effScale = fit * 4f, offsetX = 0f, offsetY = 0f,
        )!!
        assertNear(1000f, rect.width, "宽")
    }

    @Test
    fun `显示坐标矩形按 EXIF 6 映射回原图`() {
        // 原图 400x300，方向 6 -> 显示 300x400
        val a = Affine.forOrientation(6, 400f, 300f)
        // 显示左上角 100x100 的区域，对应原图的右上角区域
        val orig = ViewerMath.displayToOriginal(FRect(0f, 0f, 100f, 100f), a)
        assertNear(200f, orig.left, "left")
        assertNear(0f, orig.top, "top")
        assertNear(300f, orig.right, "right")
        assertNear(100f, orig.bottom, "bottom")
    }

    /* ---------------- 采样 ---------------- */

    @Test
    fun `采样倍率是 2 的幂且不小于需要`() {
        // 区域 4000px 长边，屏幕 1000px -> 4 倍采样（1000px 刚好）
        val s = ViewerMath.sampleFor(4000f, 1000f)
        assertTrue("2 的幂", s == 1 || s == 2 || s == 4 || s == 8 || s == 16)
        assertTrue("不能低于屏幕像素", 4000f / s >= 1000f)
        assertEquals(4, s)
    }

    @Test
    fun `放大后要求更清晰的采样`() {
        assertTrue(ViewerMath.needsSharper(cachedSample = 4, wantedSample = 2))
        assertTrue(!ViewerMath.needsSharper(cachedSample = 2, wantedSample = 4))
        assertTrue(!ViewerMath.needsSharper(cachedSample = 2, wantedSample = 2))
    }

    @Test
    fun `量化按档位取整`() {
        assertNear(1.25f, ViewerMath.quantize(1.3f, 0.25f), "scale")
        assertNear(48f, ViewerMath.quantize(55f, 24f), "offset")
    }
}
