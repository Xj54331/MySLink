package com.sonnyapp.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.ui.platform.LocalConfiguration
import com.sonnyapp.theme.LocalSonnyPalette
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.sonnyapp.theme.Accent
import com.sonnyapp.theme.ErrorSoft
import com.sonnyapp.theme.Ink2
import com.sonnyapp.theme.Ink3
import com.sonnyapp.theme.SonnyType
import com.sonnyapp.theme.TextMid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 网格单元格框架：设备页与已导入页共用同一套外观。
 *
 * 深色紧凑直角，浅色留白圆角 —— 把屏幕空间还给照片，装饰性边框只在选中时出现。
 */
@Composable
fun CellFrame(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier
            .aspectRatio(1f)
            .clip(photoShape())
            .background(Ink2)
            .border(
                if (selected) 2.dp else 0.dp,
                if (selected) Accent else Color.Transparent,
                photoShape(),
            )
            .clickable(onClick = onClick),
        content = content,
    )
}

/**
 * 相册缩略图：从 MediaStore / SAF 的 content uri 解码。
 *
 * 与设备页同款策略：先探尺寸再 inSampleSize 降采样 + RGB_565；
 * 内存 LRU 16MB 挂在文件级单例上（跨页面滚动复用）。
 */
@Composable
fun AlbumThumb(
    uri: Uri,
    modifier: Modifier = Modifier,
    onError: () -> Unit = {},
) {
    val resolver = LocalContext.current.contentResolver
    var bmp by remember(uri) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(uri) { mutableStateOf(false) }
    LaunchedEffect(uri) {
        thumbCache.get(uri.toString())?.let { bmp = it; return@LaunchedEffect }
        val decoded = withContext(Dispatchers.IO) { decodeThumb(resolver, uri) }
        if (decoded != null) {
            thumbCache.put(uri.toString(), decoded)
            bmp = decoded
        } else {
            failed = true
            onError()
        }
    }
    val b = bmp
    if (b != null) {
        Image(
            bitmap = b.asImageBitmap(),
            contentDescription = null,
            modifier = modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
    } else {
        Box(modifier.fillMaxSize().background(if (failed) ErrorSoft else Ink3))
    }
}

private val thumbCache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
}

private fun decodeThumb(resolver: android.content.ContentResolver, uri: Uri): Bitmap? = try {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val opts = BitmapFactory.Options().apply {
        inSampleSize = sampleFor(bounds.outWidth, bounds.outHeight, 320)
        inPreferredConfig = Bitmap.Config.RGB_565
    }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
} catch (e: Exception) {
    null
}

private fun sampleFor(w: Int, h: Int, target: Int): Int {
    if (w <= 0 || h <= 0) return 1
    var s = 1
    var ww = w
    var hh = h
    while (ww / 2 >= target && hh / 2 >= target) {
        ww /= 2
        hh /= 2
        s *= 2
    }
    return s
}

/**
 * 顶栏文字动作：点击区域至少 48×48dp，字号统一走字级表。
 * （原实现用 6dp 内边距的 Text，实际热区只有 ~30dp，小屏上很难点。）
 */
@Composable
fun TopBarAction(
    text: String,
    color: Color = TextMid,
    onClick: () -> Unit,
) {
    Box(
        Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = SonnyType.body, color = color)
    }
}

@Composable
internal fun photoShape() = RoundedCornerShape(if (LocalSonnyPalette.current.dark) 0.dp else 10.dp)

@Composable
internal fun photoGap() = if (LocalSonnyPalette.current.dark) 2.dp else 6.dp

@Composable
internal fun photoGutter() = if (LocalSonnyPalette.current.dark) 8.dp else 12.dp

@Composable
internal fun photoColumns(): GridCells =
    if (LocalConfiguration.current.screenWidthDp < 540) GridCells.Fixed(3) else GridCells.Adaptive(130.dp)
