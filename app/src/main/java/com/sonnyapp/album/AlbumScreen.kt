package com.sonnyapp.album

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.sonnyapp.core.importer.ImportBatch
import com.sonnyapp.core.importer.ImportRecord
import com.sonnyapp.preview.PhotoViewer
import com.sonnyapp.preview.ViewerAction
import com.sonnyapp.preview.ViewerCaption
import com.sonnyapp.preview.ViewerItem
import com.sonnyapp.theme.Accent
import com.sonnyapp.theme.OnAccent
import com.sonnyapp.theme.ErrorRed
import com.sonnyapp.theme.Ink0
import com.sonnyapp.theme.Ink1
import com.sonnyapp.theme.Ink2
import com.sonnyapp.theme.SonnyType
import com.sonnyapp.theme.TextHi
import com.sonnyapp.theme.TextLo
import com.sonnyapp.theme.TextMid
import com.sonnyapp.ui.AlbumThumb
import com.sonnyapp.ui.CellFrame
import com.sonnyapp.ui.TopBarAction
import com.sonnyapp.util.Dates

/**
 * 已导入页：最近一次导入 + 按拍摄日期浏览。
 *
 * 两条路径刻意分开：
 *  - 「最近一次导入」按**导入完成时间**，只含该批成功项 —— 刚导入的旧照片
 *    也能一次点开，不用翻到两年前。
 *  - 「按拍摄日期」按拍摄时间，是本机媒体库的完整视图。
 */
@Composable
fun ImportedScreen(
    vm: AlbumViewModel,
    batchId: String? = null,
    onOpenBatch: (String) -> Unit = {},
    onCloseBatch: () -> Unit = {},
    onGotoCamera: () -> Unit = {},
    onOpenImportSheet: () -> Unit = {},
) {
    val days by vm.days.collectAsState()
    val photos by vm.photos.collectAsState()
    val totalSize by vm.totalSize.collectAsState()
    val busy by vm.busy.collectAsState()
    val batches by vm.batches.collectAsState()
    val context = LocalContext.current

    val recent = remember(batches) { batches.firstOrNull { b -> b.records.any { it.ok } } }

    var viewerIndex by remember { mutableIntStateOf(-1) }
    var pendingTrash by remember { mutableStateOf<AlbumRepository.LocalPhoto?>(null) }
    var pendingPermanent by remember { mutableStateOf<AlbumRepository.LocalPhoto?>(null) }

    // 系统回收站：只有收到 RESULT_OK 才更新列表与索引；取消则原样保留
    val trashLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val photo = pendingTrash
        pendingTrash = null
        if (photo == null) return@rememberLauncherForActivityResult
        if (result.resultCode == Activity.RESULT_OK) {
            when (vm.onTrashConfirmed(photo)) {
                AlbumViewModel.TrashOutcome.TRASHED ->
                    Toast.makeText(context, "已移至系统回收站", Toast.LENGTH_SHORT).show()
                AlbumViewModel.TrashOutcome.DELETED ->
                    Toast.makeText(context, "系统未把文件移入回收站，已直接删除", Toast.LENGTH_LONG).show()
                AlbumViewModel.TrashOutcome.FAILED ->
                    Toast.makeText(context, "删除失败，文件仍保留", Toast.LENGTH_SHORT).show()
            }
        } else {
            Toast.makeText(context, "已取消，照片仍在", Toast.LENGTH_SHORT).show()
        }
    }

    fun requestDelete(photo: AlbumRepository.LocalPhoto) {
        val pending = vm.trashRequest(photo)
        if (pending != null) {
            pendingTrash = photo
            try {
                trashLauncher.launch(
                    IntentSenderRequest.Builder(pending.intentSender).build(),
                )
            } catch (e: Exception) {
                pendingTrash = null
                pendingPermanent = photo
            }
        } else {
            // 没有回收站（API 29）或提供方不支持：必须走显式「永久删除」确认
            pendingPermanent = photo
        }
    }

    // 批次详情页
    if (batchId != null) {
        val batch = batches.firstOrNull { it.id == batchId }
        if (batch != null) {
            BatchPage(batch = batch, onBack = onCloseBatch)
        } else {
            LaunchedEffect(batchId) { onCloseBatch() }
        }
        return
    }

    Column(Modifier.fillMaxSize().background(Ink0)) {
        // 顶栏
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("已导入", style = SonnyType.pageTitle, color = TextHi)
                Spacer(Modifier.height(2.dp))
                Text(
                    "${photos.size} 张 · ${humanSize(totalSize)} · 手机本地",
                    style = SonnyType.meta, color = TextLo,
                )
            }
            TopBarAction("刷新") { vm.refresh() }
        }

        if (busy && photos.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    modifier = Modifier.size(26.dp), color = Accent, strokeWidth = 2.5.dp,
                )
            }
            return@Column
        }

        if (photos.isEmpty() && recent == null) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("还没有导入的照片", style = SonnyType.sectionTitle, color = TextHi)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "在相机页选中照片导入后，会出现在这里",
                        style = SonnyType.aux, color = TextLo,
                    )
                    Spacer(Modifier.height(14.dp))
                    Button(onClick = onGotoCamera, shape = RoundedCornerShape(12.dp)) {
                        Text("去连接相机", style = SonnyType.body)
                    }
                }
            }
            return@Column
        }

        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 104.dp),
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            if (recent != null) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "recent") {
                    RecentBatchCard(
                        batch = recent,
                        onOpen = { onOpenBatch(recent.id) },
                    )
                }
            }

            if (photos.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "dateHeader") {
                    Text(
                        "按拍摄日期",
                        style = SonnyType.sectionTitle, color = TextHi,
                        modifier = Modifier.padding(top = 18.dp, bottom = 4.dp),
                    )
                }
                for (day in days) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "h" + day.date) {
                        Row(
                            Modifier.fillMaxWidth()
                                .padding(start = 2.dp, top = 14.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(day.label, style = SonnyType.body, color = TextMid)
                            Spacer(Modifier.size(8.dp))
                            Text("${day.items.size} 张", style = SonnyType.meta, color = TextLo)
                        }
                    }
                    items(day.items, key = { "p" + it.id }) { photo ->
                        Box {
                            CellFrame(selected = false, onClick = {
                                viewerIndex = photos.indexOfFirst { it.id == photo.id }
                            }) {
                                AlbumThumb(photo.uri, Modifier.fillMaxSize())
                            }
                            if (photo.isPreview) {
                                Text(
                                    "JPEG 预览",
                                    style = SonnyType.cellMeta,
                                    color = OnAccent,
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(4.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(Accent)
                                        .padding(horizontal = 4.dp, vertical = 1.dp),
                                )
                            }
                        }
                    }
                }
            } else {
                item(span = { GridItemSpan(maxLineSpan) }, key = "batchOnly") {
                    Text(
                        "更早的照片未记录批次信息，会按拍摄日期显示在下面。",
                        style = SonnyType.meta, color = TextLo,
                        modifier = Modifier.padding(top = 16.dp),
                    )
                }
            }
        }
    }

    // 查看器：用全屏 Dialog，才能盖住底部一级导航
    if (viewerIndex in photos.indices) {
        Dialog(
            onDismissRequest = { viewerIndex = -1 },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
        AlbumViewer(
            photos = photos,
            startIndex = viewerIndex,
            onClose = { viewerIndex = -1 },
            onShare = { photo ->
                val intent = vm.shareIntent(listOf(photo.uri))
                if (intent != null) {
                    try {
                        context.startActivity(Intent.createChooser(intent, "分享到"))
                    } catch (e: Exception) {
                        Toast.makeText(context, "没有可用的分享应用", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onDelete = { photo ->
                requestDelete(photo)
                viewerIndex = -1
            },
        )
        }
    }

    pendingPermanent?.let { photo ->
        AlertDialog(
            onDismissRequest = { pendingPermanent = null },
            title = { Text("永久删除这张照片？", style = SonnyType.sectionTitle) },
            text = {
                Text(
                    "当前系统没有可用的回收站，删除后无法恢复。",
                    style = SonnyType.aux,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val ok = vm.deletePermanently(photo)
                    if (!ok) Toast.makeText(context, "删除失败，可能没有权限", Toast.LENGTH_SHORT).show()
                    pendingPermanent = null
                }) { Text("永久删除", color = ErrorRed) }
            },
            dismissButton = {
                TextButton(onClick = { pendingPermanent = null }) { Text("取消") }
            },
        )
    }
}

/** 「最近一次导入」卡片：一次点击进入该批成功项。 */
@Composable
private fun RecentBatchCard(batch: ImportBatch, onOpen: () -> Unit) {
    val whenText = Dates.prettyTime(
        batch.records.maxOfOrNull { it.importedAt } ?: batch.createdAt,
    )
    Column(
        Modifier.fillMaxWidth().padding(top = 12.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Ink1)
            .clickable(onClick = onOpen)
            .padding(16.dp),
    ) {
        Text("最近一次导入", style = SonnyType.meta, color = TextLo)
        Spacer(Modifier.height(6.dp))
        Text(
            "${batch.successCount} 张" + (whenText.takeIf { it.isNotEmpty() }?.let { " · $it" } ?: ""),
            style = SonnyType.sectionTitle, color = TextHi,
        )
        if (batch.containerLabel.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                "保存在 ${batch.containerLabel}",
                style = SonnyType.meta, color = TextLo,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (batch.failedCount > 0) {
            Spacer(Modifier.height(4.dp))
            Text(
                "另有 ${batch.failedCount} 张未完成",
                style = SonnyType.meta, color = ErrorRed,
            )
        }
        Spacer(Modifier.height(10.dp))
        Text("查看这一批", style = SonnyType.body, color = Accent)
    }
}

/** 批次详情：只含该批成功项，点图直接按目标 URI 打开。 */
@Composable
private fun BatchPage(batch: ImportBatch, onBack: () -> Unit) {
    val items = batch.succeeded
    var viewerIndex by remember { mutableIntStateOf(-1) }

    Column(Modifier.fillMaxSize().background(Ink0)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TopBarAction("返回", onClick = onBack)
            Spacer(Modifier.width(4.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "${batch.successCount} 张",
                    style = SonnyType.pageTitle, color = TextHi,
                )
                Text(
                    Dates.prettyTime(
                        batch.records.maxOfOrNull { it.importedAt } ?: batch.createdAt,
                    ) + (if (batch.containerLabel.isNotEmpty()) " · ${batch.containerLabel}" else ""),
                    style = SonnyType.meta, color = TextLo,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (items.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("这一批没有成功保存的照片", style = SonnyType.aux, color = TextLo)
            }
            return@Column
        }

        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 104.dp),
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            items(items, key = { it.uri }) { record ->
                CellFrame(selected = false, onClick = {
                    viewerIndex = items.indexOfFirst { it.uri == record.uri }
                }) {
                    RecordThumb(record)
                }
            }
        }

        if (batch.failedCount > 0) {
            Text(
                "另有 ${batch.failedCount} 张未完成，可在导入面板里重试",
                style = SonnyType.meta, color = ErrorRed,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }

    if (viewerIndex in items.indices) {
        Dialog(
            onDismissRequest = { viewerIndex = -1 },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            RecordViewer(
                records = items,
                startIndex = viewerIndex,
                onClose = { viewerIndex = -1 },
            )
        }
    }
}

@Composable
private fun RecordThumb(record: ImportRecord) {
    var missing by remember(record.uri) { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        AlbumThumb(Uri.parse(record.uri), Modifier.fillMaxSize()) { missing = true }
        if (missing) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "文件已移走\n或已删除",
                    style = SonnyType.cellMeta, color = TextLo,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun RecordViewer(
    records: List<ImportRecord>,
    startIndex: Int,
    onClose: () -> Unit,
) {
    // 批次记录里存的是**实际写入后的目标 URI** —— 直接按它打开，
    // 不再经过「按文件名猜路径」那一层。
    val items = remember(records) {
        records.map { r ->
            ViewerItem(
                key = "record:" + r.uri,
                uri = Uri.parse(r.uri),
                filePath = null,
                title = r.title.ifBlank { "照片" },
                subtitle = buildString {
                    append(if (r.bytes > 0) humanSize(r.bytes) else "大小未知")
                    if (r.takenAt > 0) append(" · 拍摄于 " + Dates.prettyTime(r.takenAt))
                    if (r.isPreview) append(" · JPEG 预览")
                },
                contentDescription = r.title.ifBlank { "照片" },
            )
        }
    }
    PhotoViewer(items = items, startIndex = startIndex, onClose = onClose) { item ->
        ViewerCaption(item?.title ?: "", item?.subtitle ?: "")
    }
}

/**
 * 按拍摄日期浏览的查看器：与批次入口共用同一个全屏组件。
 *
 * 照片可能只有 content URI（自选目录、媒体库重建）也可能有真实文件路径，
 * [ViewerItem] 把两者都给出去，解码端自己挑更好的那条路 —— 手势不再因入口而异。
 */
@Composable
private fun AlbumViewer(
    photos: List<AlbumRepository.LocalPhoto>,
    startIndex: Int,
    onClose: () -> Unit,
    onShare: (AlbumRepository.LocalPhoto) -> Unit,
    onDelete: (AlbumRepository.LocalPhoto) -> Unit,
) {
    val items = remember(photos) {
        photos.map { p ->
            ViewerItem(
                key = "album:" + p.id,
                uri = p.uri,
                filePath = p.filePath,
                title = p.name,
                subtitle = buildString {
                    if (p.width > 0) append("${p.width}×${p.height} · ")
                    append(humanSize(p.size))
                    if (p.isPreview) append(" · JPEG 预览")
                },
                contentDescription = p.name + if (p.isPreview) "，JPEG 预览" else "",
            )
        }
    }
    val byKey = remember(photos) { photos.associateBy { "album:" + it.id } }

    PhotoViewer(items = items, startIndex = startIndex, onClose = onClose) { item ->
        val photo = item?.let { byKey[it.key] }
        ViewerCaption(item?.title ?: "", item?.subtitle ?: "")
        if (photo != null) {
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ViewerAction("分享", Modifier.weight(1f)) { onShare(photo) }
                ViewerAction(
                    "删除",
                    Modifier.weight(1f),
                    container = ErrorRed.copy(alpha = 0.20f),
                    content = ErrorRed,
                ) { onDelete(photo) }
            }
        }
    }
}

private fun humanSize(bytes: Long): String = when {
    bytes <= 0 -> "大小未知"
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    bytes < 1024L * 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)
    else -> String.format(java.util.Locale.US, "%.2f GB", bytes / 1073741824.0)
}
