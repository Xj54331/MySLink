package com.sonnyapp.preview

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.sonnyapp.core.dlna.DlnaItem
import com.sonnyapp.device.DeviceViewModel
import com.sonnyapp.theme.Accent
import com.sonnyapp.theme.AccentSoft
import com.sonnyapp.theme.OnAccent
import com.sonnyapp.theme.ViewerCanvas
import com.sonnyapp.theme.ViewerChip
import com.sonnyapp.theme.ViewerText
import com.sonnyapp.theme.ViewerTextDim
import com.sonnyapp.theme.WarnAmber
import com.sonnyapp.video.VideoPlayerPage

/**
 * 全屏预览页（未下载状态的放大查看 + 一键导入）。
 *
 * ## 三级加载
 *
 *  1. TN：网格缩略图直接带过来当占位（内存缓存里有就瞬时显示）
 *  2. LRG：进入页面自动加载大预览（a6300 实测 1616×1080），双指缩放到 8x
 *  3. ORG：点「加载原图」后流式拉取完整 JPEG 落盘，切换到区域解码视图 ——
 *     这时是**原生分辨率像素级**查看，且内存占用与屏幕同阶而不是原图大小
 *
 * RAW 和视频仅加载封面，根据设备提供的原文件资源决定可用操作。
 *
 * 左右滑动切换同组照片；底部按钮随任务状态变化：下载 / 导入中 / 已在相册。
 */
@Composable
fun PreviewScreen(
    items: List<DlnaItem>,
    startIndex: Int,
    vm: DeviceViewModel,
    onBack: () -> Unit,
) {
    val pagerState = rememberPagerState(
        initialPage = startIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0)),
    ) { items.size }

    Box(Modifier.fillMaxSize().background(ViewerCanvas)) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            key = { items[it].id },
        ) { page ->
            PreviewPage(
                item = items[page],
                vm = vm,
                thumb = { vm.peekThumb(items[page].id) },
            )
        }

        // 顶栏
        Row(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().safeDrawingPadding()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(38.dp).clip(RoundedCornerShape(12.dp))
                    .background(ViewerChip)
                    .clickableNoIndication(onBack),
                contentAlignment = Alignment.Center,
            ) {
                Text("‹", color = ViewerText, fontSize = 22.sp)
            }
            Spacer(Modifier.size(12.dp))
            Column(Modifier.weight(1f)) {
                val item = items.getOrNull(pagerState.currentPage)
                Text(
                    item?.title ?: "",
                    color = ViewerText, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    when {
                        item == null -> ""
                        item.isVideo -> if (item.canDownloadOriginal) "视频 · 原片" else "视频 · 仅封面"
                        item.isRaw && item.canDownloadOriginal -> "RAW 原片 · 显示内嵌预览"
                        item.isRaw -> "RAW · 仅 JPEG 预览"
                        item.canDownloadOriginal -> "照片 · 原图"
                        else -> "照片 · 仅预览"
                    },
                    color = ViewerTextDim, fontSize = 10.sp,
                )
            }
            Text(
                (pagerState.currentPage + 1).toString() + " / " + items.size,
                color = ViewerTextDim, fontSize = 11.sp,
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
            )
        }
    }
}

@Composable
private fun PreviewPage(
    item: DlnaItem,
    vm: DeviceViewModel,
    thumb: () -> Bitmap?,
) {
    val loader = vm.previewLoader
    var lrg by remember(item.id) { mutableStateOf<Bitmap?>(null) }
    var fullFile by remember(item.id) { mutableStateOf<String?>(null) }
    var fullBytes by remember(item.id) { mutableLongStateOf(0L) }
    var fullLoading by remember(item.id) { mutableStateOf(false) }
    var fullFailed by remember(item.id) { mutableStateOf(false) }

    val importTasks by vm.imports.tasks.collectAsState()
    val downloadedIds by vm.downloadedIds.collectAsState()
    val task = importTasks.firstOrNull { it.id == item.id && !it.isFinished }
    val isDownloaded = item.id in downloadedIds
    val movie = if (item.isVideo) vm.repository.readerUri(item) else null
    var playing by remember(item.id) { mutableStateOf<Uri?>(null) }
    val canViewOriginal = !item.isVideo && !item.isRaw && item.canDownloadOriginal

    // LRG 自动加载
    var retry by remember(item.id) { mutableStateOf(0) }
    var previewFailed by remember(item.id) { mutableStateOf(false) }
    LaunchedEffect(item.id, retry) {
        previewFailed = false
        if (lrg == null) lrg = loader.loadLarge(item)
        previewFailed = lrg == null
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val file = fullFile
        when {
            file != null -> RegionZoomableImage(file, Modifier.fillMaxSize())
            lrg != null -> ZoomableImage(lrg!!, Modifier.fillMaxSize())
            else -> {
                // 占位：网格缩略图（内存缓存里有就立即显示，不闪黑）
                val t = thumb()
                if (t != null) {
                    ZoomableImage(t, Modifier.fillMaxSize())
                } else if (previewFailed && item.isVideo) {
                    Text("暂无视频封面", color = ViewerTextDim, fontSize = 13.sp)
                } else if (previewFailed) {
                    Button(onClick = { retry++ }) {
                        Text("预览加载失败 · 重试")
                    }
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(28.dp),
                            color = Accent, strokeWidth = 2.5.dp,
                        )
                        Spacer(Modifier.height(12.dp))
                        Text("加载预览…", color = ViewerTextDim, fontSize = 11.sp)
                    }
                }
            }
        }

        if (previewFailed && !item.isVideo && thumb() != null && file == null) {
            androidx.compose.material3.TextButton(
                onClick = { retry++ },
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 96.dp).background(ViewerChip),
            ) { Text("仅显示缩略图 · 重新加载", color = ViewerText) }
        }

        // 顶部加载态说明（原图渐进）
        if (fullLoading && item.originalSize > 0) {
            val pct = (fullBytes * 100 / item.originalSize).toInt().coerceIn(0, 99)
            Text(
                "加载原图 $pct%",
                color = ViewerText, fontSize = 11.sp,
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 96.dp)
                    .clip(RoundedCornerShape(50))
                    .background(ViewerChip)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        if (fullFailed) {
            Text(
                "原图加载失败（连接可能已断开）",
                color = WarnAmber, fontSize = 11.sp,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 96.dp)
                    .clip(RoundedCornerShape(50))
                    .background(ViewerChip)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }

        // 底部操作区
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(
                    androidx.compose.ui.graphics.Brush.verticalGradient(
                        listOf(Color.Transparent, ViewerCanvas.copy(alpha = 0.92f)),
                    ),
                )
                .safeDrawingPadding()
                .padding(horizontal = 18.dp, vertical = 16.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        item.title,
                        color = ViewerText, fontSize = 12.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    )
                    Text(
                        buildString {
                            append(when {
                                item.isVideo && !item.canDownloadOriginal -> "视频 · 未提供原片"
                                item.isVideo -> "视频 · "
                                item.isRaw && item.canDownloadOriginal -> "RAW 原片 · "
                                item.downloadIsOriginal -> "原图 · "
                                else -> "JPEG 预览 · "
                            })
                            if (item.isVideo && !item.canDownloadOriginal) return@buildString
                            val bytes = if (item.originalSize > 0) item.originalSize
                            else if (item.downloadIsOriginal) 0L
                            else item.resources.firstOrNull { it.isPreviewLarge }?.sizeBytes ?: 0L
                            append(if (bytes > 0) DeviceViewModel.humanSize(bytes) else "大小未知")
                        },
                        color = ViewerTextDim, fontSize = 10.sp,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    )
                }
                if (movie != null) {
                    Button(onClick = { playing = movie }) { Text("直接播放") }
                } else if (fullFile == null && canViewOriginal && !fullLoading) {
                    Text(
                        "查看原图",
                        color = Accent, fontSize = 11.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(AccentSoft)
                            .clickableNoIndication {
                                fullLoading = true
                                fullFailed = false
                                vm.fetchOriginal(item,
                                    onProgress = { fullBytes = it },
                                    onDone = { f ->
                                        fullLoading = false
                                        if (f != null) fullFile = f else fullFailed = true
                                    },
                                )
                            }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            val hint = when {
                item.isVideo && !item.canDownloadOriginal -> "相机未提供视频文件，请使用读卡器访问原片。"
                item.isVideo && movie == null && isDownloaded -> "可在「已导入」中播放和剪裁视频。"
                item.isVideo && movie == null -> "请先导入视频，再到「已导入」播放和剪裁。"
                item.isRaw && item.canDownloadOriginal -> "当前显示预览，导入时将保留 RAW 原片。"
                item.isRaw -> "相机仅提供 JPEG 预览，导入 RAW 原片请使用读卡器。"
                else -> null
            }
            if (hint != null) {
                Text(hint, color = ViewerText, fontSize = 12.sp, lineHeight = 16.sp)
                Spacer(Modifier.height(8.dp))
            }

            // 主操作按钮：下载 / 导入中 / 已在相册
            when {
                task != null -> {
                    Button(
                        onClick = { }, enabled = false,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                    ) {
                        val pct = if (task.fraction >= 0f) {
                            (task.fraction * 100).toInt().toString() + "%"
                        } else "…"
                        Text(
                            "导入中 $pct",
                            color = OnAccent, fontSize = 14.sp,
                        )
                    }
                }
                isDownloaded -> {
                    Button(
                        onClick = { }, enabled = false,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                    ) {
                        Text("✓ 已导入", color = Accent, fontSize = 14.sp)
                    }
                }
                item.bestDownloadUrl == null -> {
                    Text("没有可导入的文件", color = ViewerTextDim, fontSize = 12.sp)
                }
                else -> {
                    Button(
                        onClick = { vm.enqueueOne(item) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                    ) {
                        Text(
                            when {
                                item.isVideo -> "导入视频"
                                !item.canDownloadOriginal -> "导入 JPEG 预览"
                                item.isRaw -> "导入 RAW 原片"
                                else -> "导入原图"
                            },
                            color = OnAccent, fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
    }
    playing?.let { uri ->
        Dialog(
            onDismissRequest = { playing = null },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            VideoPlayerPage(uri, item.title, active = true, onBack = { playing = null })
        }
    }
}

/**
 * 无水波纹的点击（预览画面上的控件，水波纹会污染画面）。
 *
 * 写成 @Composable 扩展函数而不是 Modifier.composed ——
 * `composed` 在新版 Compose（1.10+）里已从 runtime 移除，且会引入重组开销。
 */
@Composable
private fun Modifier.clickableNoIndication(onClick: () -> Unit): Modifier {
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    return this.clickable(
        interactionSource = source,
        indication = null,
        onClick = onClick,
    )
}
