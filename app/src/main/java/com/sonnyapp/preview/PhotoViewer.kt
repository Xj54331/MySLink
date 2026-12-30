package com.sonnyapp.preview

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.util.Size
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.sonnyapp.theme.SonnyType
import com.sonnyapp.theme.ViewerCanvas
import com.sonnyapp.theme.ViewerChip
import com.sonnyapp.theme.ViewerText
import com.sonnyapp.theme.ViewerTextDim
import com.sonnyapp.video.VideoPlayerPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/** 整图底图的长边上限：够看清轮廓，又不至于滑两页就吃满内存。 */
private const val BASE_EDGE = 2048

/** 放大上限。超过 4× 对 24MP 原图已接近 1:1。 */
private const val MAX_SCALE = 8f

/** 双击放大的档位。 */
private const val DOUBLE_TAP_SCALE = 2.5f

/** 部分设备不能整图解码 RAW，但系统媒体提供方仍可读取内嵌预览。 */
internal fun rawThumbnail(context: Context, uri: Uri, edge: Int): Bitmap? = try {
    context.contentResolver.loadThumbnail(uri, Size(edge, edge), null)
} catch (_: Exception) {
    null
} catch (_: OutOfMemoryError) {
    null
}

/**
 * 单张照片的全屏查看：**适屏起步、双指缩放、单指平移、双击复位**。
 *
 * 手势归属是这里最要紧的一件事：
 *  - 适屏且单指 → **不消费**事件，横向滑动交给外层 Pager 翻页
 *  - 双指（捏合）或已放大 → 消费事件，由图片自己处理
 * 这样「放大后左右拖」不会误翻页，「适屏左右滑」也不会被图片吃掉。
 *
 * 绘制分两层：整图低清底图（任何缩放都在），放大后叠一块**区域解码**的高清图
 * （外扩 40% 容纳平移余量）。所以放大时既不会有一帧空白，也能看清细节。
 */
@Composable
fun ZoomablePhoto(
    source: PhotoSource,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    raw: Boolean = false,
) {
    val context = LocalContext.current
    var meta by remember(source.key) { mutableStateOf<PhotoMeta?>(null) }
    var base by remember(source.key) { mutableStateOf<Bitmap?>(null) }
    var thumbnailOnly by remember(source.key) { mutableStateOf(false) }
    var region by remember(source.key) { mutableStateOf<RegionBitmap?>(null) }
    var error by remember(source.key) { mutableStateOf<PhotoError?>(null) }
    var attempt by remember(source.key) { mutableIntStateOf(0) }
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    val scope = rememberCoroutineScope()
    // 手势限制在 AwaitPointerEventScope 里，不能调用任意挂起函数（Animatable.snapTo），
    // 所以缩放用普通 Float 状态；双击动画在页面作用域里逐帧写这个值。
    var scale by remember(source.key) { mutableFloatStateOf(1f) }
    var offset by remember(source.key) { mutableStateOf(Offset.Zero) }

    // 元信息 + 整图底图
    LaunchedEffect(source.key, attempt) {
        error = null
        meta = null
        base = null
        thumbnailOnly = false
        region = null
        scale = 1f
        offset = Offset.Zero
        try {
            val (m, b) = withContext(Dispatchers.IO) {
                val mm = PhotoStore.meta(context, source)
                mm to PhotoStore.base(context, source, BASE_EDGE)
            }
            meta = m
            base = b
            if (b == null) error = PhotoError.DECODE
        } catch (e: CancellationException) {
            throw e
        } catch (e: PhotoException) {
            error = e.kind
        } catch (e: Exception) {
            error = PhotoError.DECODE
        }
        if (raw && error == PhotoError.DECODE && source.uri != null) {
            val thumb = withContext(Dispatchers.IO) { rawThumbnail(context, source.uri, BASE_EDGE) }
            if (thumb != null) {
                thumbnailOnly = true
                meta = PhotoMeta(thumb.width, thumb.height, 1)
                base = thumb
                error = null
            }
        }
    }

    // 视口变化 → 区域解码。量化后去抖：手势抖动不触发重复解码。
    LaunchedEffect(source.key, meta, viewSize, thumbnailOnly) {
        if (thumbnailOnly) return@LaunchedEffect
        val m = meta ?: return@LaunchedEffect
        if (viewSize.width <= 0 || viewSize.height <= 0) return@LaunchedEffect
        val vw = viewSize.width.toFloat()
        val vh = viewSize.height.toFloat()
        snapshotFlow {
            Triple(
                ViewerMath.quantize(scale, 0.25f),
                ViewerMath.quantize(offset.x, 24f),
                ViewerMath.quantize(offset.y, 24f),
            )
        }.distinctUntilChanged().collectLatest { (scale, ox, oy) ->
            val fit = ViewerMath.fitScale(m.displayWidth, m.displayHeight, vw, vh)
            if (fit <= 0f) return@collectLatest
            // 适屏时整图底图就是最清晰的可用版本，不必再切区域
            if (scale <= 1.01f) {
                region = null
                return@collectLatest
            }
            val eff = fit * scale
            val dispRect = ViewerMath.viewportInDisplay(
                m.displayWidth, m.displayHeight, vw, vh, eff, ox, oy, margin = 1.4f,
            ) ?: return@collectLatest
            val orig = ViewerMath.displayToOriginal(dispRect, m.affine).clampTo(
                m.width.toFloat(), m.height.toFloat(),
            )
            if (orig.isEmpty) return@collectLatest
            val target = Rect(
                floor(orig.left).toInt().coerceAtLeast(0),
                floor(orig.top).toInt().coerceAtLeast(0),
                ceil(orig.right).toInt().coerceAtMost(m.width),
                ceil(orig.bottom).toInt().coerceAtMost(m.height),
            )
            if (target.width() <= 0 || target.height() <= 0) return@collectLatest
            val sample = ViewerMath.sampleFor(
                max(target.width(), target.height()).toFloat(),
                max(vw, vh) * 1.2f,
            )
            val cached = region
            if (cached != null && cached.rect.contains(target) &&
                !ViewerMath.needsSharper(cached.sample, sample)
            ) {
                return@collectLatest
            }
            val bmp = withContext(Dispatchers.IO) {
                PhotoStore.region(context, source, target, sample)
            }
            if (bmp != null) region = RegionBitmap(target, sample, bmp)
        }
    }

    fun clampFor(x: Float, y: Float, s: Float): Offset {
        val m = meta ?: return Offset.Zero
        val fit = ViewerMath.fitScale(
            m.displayWidth, m.displayHeight,
            viewSize.width.toFloat(), viewSize.height.toFloat(),
        )
        if (fit <= 0f) return Offset.Zero
        val (cx, cy) = ViewerMath.clampOffset(
            x, y, fit * s, m.displayWidth, m.displayHeight,
            viewSize.width.toFloat(), viewSize.height.toFloat(),
        )
        return Offset(cx, cy)
    }

    Box(
        modifier
            .clipToBounds()
            .onSizeChanged { size ->
                // Activity 自行处理旋转；旧方向的平移量可能让新视口完全看不到照片。
                if (viewSize != IntSize.Zero && viewSize != size) {
                    scale = 1f
                    offset = Offset.Zero
                    region = null
                }
                viewSize = size
            }
            .semantics { if (contentDescription != null) this.contentDescription = contentDescription }
            .pointerInput(source.key, meta, viewSize) {
                if (meta == null) return@pointerInput
                if (viewSize.width <= 0) return@pointerInput
                val vw = viewSize.width.toFloat()
                val vh = viewSize.height.toFloat()
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var ownsGesture = false
                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        if (pressed >= 2) ownsGesture = true

                        if (pressed >= 2) {
                            val z = event.calculateZoom()
                            val pan = event.calculatePan()
                            val target = (scale * z).coerceIn(1f, MAX_SCALE)
                            val c = event.calculateCentroid(useCurrent = false)
                            if (target != scale) {
                                val (nx, ny) = ViewerMath.offsetForZoom(
                                    offset.x, offset.y, c.x, c.y, vw, vh, scale, target,
                                )
                                scale = target
                                offset = clampFor(nx + pan.x, ny + pan.y, target)
                            } else if (pan != Offset.Zero) {
                                offset = clampFor(offset.x + pan.x, offset.y + pan.y, target)
                            }
                            event.changes.forEach { if (it.pressed) it.consume() }
                        } else if (ownsGesture) {
                            // 双指抬起一根后继续保持归属，避免 Pager 半路接管
                            event.changes.forEach { it.consume() }
                        } else if (scale > 1.01f) {
                            val pan = event.calculatePan()
                            if (pan != Offset.Zero) {
                                offset = clampFor(offset.x + pan.x, offset.y + pan.y, scale)
                                event.changes.forEach { if (it.pressed) it.consume() }
                            }
                        }
                        // 其余情况（适屏单指）刻意不消费：横向滑动留给外层翻页
                    } while (event.changes.any { it.pressed })
                }
            }
            .pointerInput(source.key, meta) {
                if (meta == null) return@pointerInput
                detectTapGestures(onDoubleTap = { tap ->
                    if (viewSize.width <= 0 || viewSize.height <= 0) return@detectTapGestures
                    val m = meta ?: return@detectTapGestures
                    val vw = viewSize.width.toFloat()
                    val vh = viewSize.height.toFloat()
                    val fit = ViewerMath.fitScale(m.displayWidth, m.displayHeight, vw, vh)
                    if (fit <= 0f) return@detectTapGestures
                    val from = scale
                    val to = if (from > 1.05f) 1f else DOUBLE_TAP_SCALE
                    val target = if (to == 1f) {
                        Offset.Zero
                    } else {
                        val (ox, oy) = ViewerMath.offsetForZoom(
                            offset.x, offset.y, tap.x, tap.y, vw, vh, from, to,
                        )
                        clampFor(ox, oy, to)
                    }
                    val start = offset
                    // detectTapGestures 的回调不是挂起函数，动画放到页面作用域里跑
                    scope.launch {
                        animate(0f, 1f, animationSpec = tween(200)) { t, _ ->
                            scale = from + (to - from) * t
                            offset = Offset(
                                start.x + (target.x - start.x) * t,
                                start.y + (target.y - start.y) * t,
                            )
                        }
                        // 复位后立刻丢掉高清区域，回到整图
                        if (to == 1f) region = null
                    }
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        val m = meta
        if (m != null && viewSize.width > 0) {
            Canvas(Modifier.fillMaxSize()) {
                val fit = ViewerMath.fitScale(
                    m.displayWidth, m.displayHeight, size.width, size.height,
                )
                if (fit <= 0f) return@Canvas
                val effScale = fit * scale
                val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
                val whole = RectF(0f, 0f, m.width.toFloat(), m.height.toFloat())
                drawIntoCanvas { canvas ->
                    val nc = canvas.nativeCanvas
                    val save = nc.save()
                    nc.translate(size.width / 2f + offset.x, size.height / 2f + offset.y)
                    nc.scale(effScale, effScale)
                    nc.translate(-m.displayWidth / 2f, -m.displayHeight / 2f)
                    val matrix = Matrix().apply { setValues(m.affine.matrixValues()) }
                    nc.concat(matrix)

                    base?.let { b ->
                        if (!b.isRecycled) {
                            nc.drawBitmap(b, Rect(0, 0, b.width, b.height), whole, paint)
                        }
                    }
                    region?.let { r ->
                        val rb = r.bitmap
                        if (!rb.isRecycled) {
                            nc.drawBitmap(
                                rb,
                                Rect(0, 0, rb.width, rb.height),
                                RectF(
                                    r.rect.left.toFloat(), r.rect.top.toFloat(),
                                    r.rect.right.toFloat(), r.rect.bottom.toFloat(),
                                ),
                                paint,
                            )
                        }
                    }
                    nc.restoreToCount(save)
                }
            }
        }

        val e = error
        when {
            e != null -> PhotoErrorState(error = e, onRetry = { attempt++ })
            base == null -> CircularProgressIndicator(
                modifier = Modifier.size(24.dp), color = ViewerTextDim, strokeWidth = 2.dp,
            )
        }
    }
}

/** 三种失败各给各的话，不用「加载失败」一句话糊过去。 */
@Composable
private fun PhotoErrorState(error: PhotoError, onRetry: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            when (error) {
                PhotoError.GONE -> "文件已移走或删除"
                PhotoError.DENIED -> "没有访问这张照片的权限"
                PhotoError.DECODE -> "这张照片读不出来"
            },
            style = SonnyType.body, color = ViewerText,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            when (error) {
                PhotoError.GONE -> "可能在文件管理器里被移动了"
                PhotoError.DENIED -> "重新选择保存目录后可以恢复访问"
                PhotoError.DECODE -> "格式可能不受支持，或文件已损坏"
            },
            style = SonnyType.meta, color = ViewerTextDim,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            "重试",
            style = SonnyType.body, color = ViewerText,
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(ViewerChip)
                .clickable(onClick = onRetry)
                .padding(horizontal = 16.dp, vertical = 10.dp),
        )
    }
}

/** 查看器里的一张：内容 URI / 文件路径 + 标题副标题。 */
data class ViewerItem(
    val key: String,
    val uri: Uri?,
    val filePath: String?,
    val title: String,
    val subtitle: String,
    val contentDescription: String,
    val video: Boolean = false,
    val raw: Boolean = false,
) {
    val source: PhotoSource get() = PhotoSource(key = key, uri = uri, filePath = filePath)
}

/**
 * 全屏照片浏览：横向翻页 + 顶部计数 + 底部说明/操作槽。
 *
 * 两个入口（最近批次、按拍摄日期）都用它 —— 同一张照片不论从哪进，
 * 手势与缩放行为完全一致。
 */
@Composable
fun PhotoViewer(
    items: List<ViewerItem>,
    startIndex: Int,
    onClose: () -> Unit,
    onVisible: (String) -> Unit = {},
    videoActions: @Composable (ViewerItem) -> Unit = {},
    footer: @Composable (ViewerItem?) -> Unit,
) {
    if (items.isEmpty()) return
    val pagerState = rememberPagerState(initialPage = startIndex.coerceIn(0, items.size - 1)) {
        items.size
    }
    val current = items.getOrNull(pagerState.currentPage)
    val settled = items.getOrNull(pagerState.settledPage)
    LaunchedEffect(settled?.key) { settled?.let { onVisible(it.key) } }

    Box(Modifier.fillMaxSize().background(ViewerCanvas)) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            key = { items[it].key },
        ) { page ->
            val item = items[page]
            if (item.video && item.uri != null) {
                VideoPlayerPage(
                    uri = item.uri,
                    title = item.title,
                    active = page == pagerState.settledPage && page == pagerState.currentPage,
                    onBack = onClose,
                    actions = { videoActions(item) },
                )
            } else {
                ZoomablePhoto(
                    source = item.source,
                    modifier = Modifier.fillMaxSize(),
                    contentDescription = item.contentDescription,
                    raw = item.raw,
                )
            }
        }

        if (current?.video == true) return@Box
        Row(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "关闭",
                style = SonnyType.body, color = ViewerText,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(ViewerChip)
                    .clickable(onClick = onClose)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            )
            Spacer(Modifier.weight(1f))
            Text(
                "${pagerState.currentPage + 1} / ${items.size}",
                style = SonnyType.meta, color = ViewerTextDim,
            )
        }

        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 16.dp),
        ) {
            footer(current)
        }
    }
}

/** 查看器底部的标题 + 一行元信息，两个入口共用。 */
@Composable
fun ViewerCaption(title: String, subtitle: String) {
    Text(
        title,
        style = SonnyType.body, color = ViewerText,
        maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
    Text(
        subtitle,
        style = SonnyType.meta, color = ViewerTextDim,
        maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
}

/** 查看器里的次级按钮（分享 / 删除这类压在照片上的操作）。 */
@Composable
fun ViewerAction(
    text: String,
    modifier: Modifier = Modifier,
    container: Color = ViewerChip,
    content: Color = ViewerText,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .height(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(container)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = SonnyType.body, color = content)
    }
}
