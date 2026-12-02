package com.sonnyapp.ui

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.sp
import com.sonnyapp.core.dlna.DlnaItem
import com.sonnyapp.core.importer.ImportState
import com.sonnyapp.device.DeviceViewModel
import com.sonnyapp.device.FilterMode
import com.sonnyapp.preview.PreviewScreen
import com.sonnyapp.theme.Accent
import com.sonnyapp.theme.ErrorRed
import com.sonnyapp.theme.Ink0
import com.sonnyapp.theme.Ink1
import com.sonnyapp.theme.Ink2
import com.sonnyapp.theme.Ink3
import com.sonnyapp.theme.SonnyType
import com.sonnyapp.theme.OnAccent
import com.sonnyapp.theme.ErrorSoft
import com.sonnyapp.theme.TextHi
import com.sonnyapp.theme.TextLo
import com.sonnyapp.theme.TextMid
import com.sonnyapp.theme.ViewerCanvas
import com.sonnyapp.theme.ViewerChip
import com.sonnyapp.theme.ViewerText
import com.sonnyapp.theme.ViewerTextDim
import kotlinx.coroutines.delay

/**
 * 相机页：同一个页面承载「连接引导 / 正在读卡 / 照片网格 / 断线提示」。
 *
 * 页面之间不再靠整页切换，所以「已导入」永远可达 —— 相机一断、本机照片也还在。
 */
@Composable
fun CameraScreen(
    vm: DeviceViewModel,
    onOpenSettings: () -> Unit = {},
    onOpenImportSheet: () -> Unit = {},
    onGotoImported: () -> Unit = {},
) {
    val groups by vm.groups.collectAsState()
    val allFiles by vm.allFiles.collectAsState()
    val connected by vm.connected.collectAsState()
    val busy by vm.busy.collectAsState()
    val filter by vm.filter.collectAsState()
    val selected by vm.selected.collectAsState()
    val downloadedIds by vm.downloadedIds.collectAsState()
    val importProgress by vm.importProgress.collectAsState()
    val scan by vm.scan.collectAsState()
    val failedDirs by vm.failedDirs.collectAsState()
    val status by vm.status.collectAsState()
    val context = LocalContext.current

    var selectMode by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<Pair<List<DlnaItem>, Int>?>(null) }

    val showPane = !connected && groups.isEmpty()

    if (showPane) {
        Column(Modifier.fillMaxSize().background(Ink0)) {
            TopBar(
                title = "相机",
                subtitle = null,
                onOpenSettings = onOpenSettings,
            )
            ConnectPane(vm = vm, onGotoImported = onGotoImported)
        }
        return
    }

    Column(Modifier.fillMaxSize().background(Ink0)) {
        TopBar(
            title = "相机",
            onSelect = if (groups.isEmpty()) null else {
                {
                    selectMode = true
                }
            },
            subtitle = when {
                connected -> vm.deviceName.ifEmpty { status }
                else -> "相机已断开 · 已导入的照片仍可查看"
            },
            subtitleColor = if (connected) TextLo else ErrorRed,
            onOpenSettings = onOpenSettings,
        )

        if (selectMode) {
            SelectionHeader(
                count = selected.size,
                hidden = selected.count { id -> groups.none { g -> g.items.any { it.id == id } } },
                onCancel = {
                    selectMode = false
                    vm.clearSelection()
                },
            )
        } else {
            FilterRow(
                filter = filter,
                count = groups.sumOf { it.items.size },
                onToggleFilter = {
                    vm.setFilter(
                        if (filter == FilterMode.ORIGINALS_ONLY) FilterMode.ALL
                        else FilterMode.ORIGINALS_ONLY,
                    )
                },
            )
        }

        if (!connected) {
            DisconnectedBanner(onReconnect = { vm.detectOnCurrentNetwork() })
        }

        ScanBanner(
            reading = scan.reading,
            found = allFiles.size,
            failed = scan.failedDirs,
            onRetry = { if (failedDirs.isEmpty()) vm.retryFailedDirs() else vm.retryDir(failedDirs.first().id) },
        )

        when {
            groups.isEmpty() && scan.reading -> {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(26.dp),
                            color = Accent, strokeWidth = 2.5.dp,
                        )
                        Spacer(Modifier.height(12.dp))
                        Text("正在读取相机存储卡…", style = SonnyType.aux, color = TextLo)
                    }
                }
            }

            groups.isEmpty() && !scan.complete -> {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("部分照片尚未读取", style = SonnyType.body, color = TextHi)
                        Spacer(Modifier.height(6.dp))
                        Text("相机连接可能中断了", style = SonnyType.aux, color = TextLo)
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = { vm.retryFailedDirs() }) {
                            Text("重试", style = SonnyType.body)
                        }
                    }
                }
            }

            groups.isEmpty() -> {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("卡内没有照片", style = SonnyType.body, color = TextHi)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "确认相机停留在「发送到智能手机」界面",
                            style = SonnyType.aux, color = TextLo,
                        )
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = { vm.loadAll() }) {
                            Text("重新读取", style = SonnyType.body)
                        }
                    }
                }
            }

            else -> {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 104.dp),
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(
                        start = 16.dp, end = 16.dp, top = 4.dp,
                        bottom = if (selectMode) 96.dp else 24.dp,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    for (g in groups) {
                        item(span = { GridItemSpan(maxLineSpan) }, key = "h" + g.date) {
                            Row(
                                Modifier.fillMaxWidth()
                                    .padding(start = 2.dp, top = 16.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(g.label, style = SonnyType.sectionTitle, color = TextHi)
                                Spacer(Modifier.size(8.dp))
                                Text(
                                    "${g.items.size} 张",
                                    style = SonnyType.meta, color = TextLo,
                                )
                            }
                        }
                        items(g.items, key = { it.id }) { item ->
                            DeviceCell(
                                item = item,
                                vm = vm,
                                selected = selectMode && item.id in selected,
                                selectOrder = selected.indexOf(item.id) + 1,
                                downloaded = item.id in downloadedIds,
                                importTask = importProgress[item.id],
                                onClick = {
                                    if (selectMode) {
                                        vm.toggle(item.id)
                                    } else {
                                        val list = groups.flatMap { it.items }
                                        preview = list to list.indexOfFirst { it.id == item.id }
                                    }
                                },
                                onLongClick = {
                                    if (!selectMode) {
                                        selectMode = true
                                        vm.toggle(item.id)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    // 多选底栏：CameraScreen 的根是 Box 的子节点，必须自己对齐到底部
    if (selectMode) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        Row(
            Modifier.fillMaxWidth().background(Ink1)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                val selItems = vm.selectedItems()
                Text(
                    if (selItems.isEmpty()) "点按照片选择"
                    else "已选 ${selItems.size} 张 · " +
                        DeviceViewModel.humanSize(selItems.sumOf { it.originalSize.coerceAtLeast(0) }),
                    style = SonnyType.body, color = TextHi,
                )
                if (selItems.any { it.isRaw }) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "RAW 会保存为 JPEG 预览（_预览.jpg）",
                        style = SonnyType.meta, color = TextLo,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Button(
                onClick = {
                    val out = vm.enqueueSelected()
                    if (out.accepted == 0) {
                        Toast.makeText(context, "所选照片均已导入过", Toast.LENGTH_SHORT).show()
                    } else {
                        selectMode = false
                        onOpenImportSheet()
                    }
                },
                enabled = selected.isNotEmpty(),
                shape = RoundedCornerShape(13.dp),
                modifier = Modifier.height(48.dp),
            ) {
                Text(
                    if (selected.isEmpty()) "导入" else "导入 ${selected.size} 张",
                    style = SonnyType.body,
                )
            }
        }
        }
    }

    // 全屏预览：Dialog 才能盖住底部导航
    preview?.let { (list, index) ->
        if (index in list.indices) {
            Dialog(
                onDismissRequest = { preview = null },
                properties = DialogProperties(
                    usePlatformDefaultWidth = false,
                    decorFitsSystemWindows = false,
                ),
            ) {
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    PreviewScreen(
                        items = list,
                        startIndex = index,
                        vm = vm,
                        onBack = { preview = null },
                    )
                }
            }
        } else {
            preview = null
        }
    }

    // 手势返回先退出选择模式（预览/抽屉各有自己的 BackHandler）
    androidx.activity.compose.BackHandler(enabled = selectMode) {
        selectMode = false
        vm.clearSelection()
    }
}

@Composable
private fun TopBar(
    title: String,
    subtitle: String?,
    subtitleColor: Color = TextLo,
    onOpenSettings: () -> Unit,
    onSelect: (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = SonnyType.pageTitle, color = TextHi)
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    subtitle, style = SonnyType.meta, color = subtitleColor,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (onSelect != null) {
            TopBarAction("选择", color = Accent, onClick = onSelect)
        }
        Box(
            Modifier.size(48.dp).clip(CircleShape).clickable { onOpenSettings() },
            contentAlignment = Alignment.Center,
        ) {
            SettingsIcon()
        }
    }
}

@Composable
private fun SettingsIcon() {
    val color = TextMid
    Canvas(Modifier.size(22.dp)) {
        val stroke = Stroke(width = size.width * 0.09f)
        drawCircle(color, radius = size.width * 0.32f, style = stroke)
        drawCircle(color, radius = size.width * 0.12f, style = Stroke(width = size.width * 0.09f))
        // 六个齿
        for (i in 0 until 6) {
            val a = Math.toRadians(i * 60.0)
            val cx = center.x + (size.width * 0.38f) * kotlin.math.cos(a).toFloat()
            val cy = center.y + (size.width * 0.38f) * kotlin.math.sin(a).toFloat()
            drawCircle(color, radius = size.width * 0.045f, center = Offset(cx, cy))
        }
    }
}

@Composable
private fun SelectionHeader(count: Int, hidden: Int, onCancel: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TopBarAction("取消", onClick = onCancel)
        Spacer(Modifier.weight(1f))
        Text(
            if (hidden > 0) "已选 $count 张（含筛选外 $hidden 张）" else "已选 $count 张",
            style = SonnyType.body, color = Accent,
        )
    }
}

@Composable
private fun FilterRow(filter: FilterMode, count: Int, onToggleFilter: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (filter == FilterMode.ORIGINALS_ONLY) "仅原图" else "全部（含 RAW 预览）",
            style = SonnyType.meta,
            color = if (filter == FilterMode.ORIGINALS_ONLY) OnAccent else TextMid,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(if (filter == FilterMode.ORIGINALS_ONLY) Accent else Ink1)
                .clickable { onToggleFilter() }
                .padding(horizontal = 12.dp, vertical = 6.dp),
        )
        Spacer(Modifier.weight(1f))
        Text("$count 张", style = SonnyType.meta, color = TextLo)
    }
}

@Composable
private fun DisconnectedBanner(onReconnect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp)).background(Ink1)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("相机已断开", style = SonnyType.body, color = TextHi)
            Text(
                "当前网格来自已缓存的缩略图",
                style = SonnyType.meta, color = TextLo,
            )
        }
        TopBarAction("重新连接", color = Accent, onClick = onReconnect)
    }
}

@Composable
private fun ScanBanner(
    reading: Boolean,
    found: Int,
    failed: Int,
    onRetry: () -> Unit,
) {
    if (!reading && failed == 0) return
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (failed > 0) ErrorSoft else Ink1)
            .clickable(enabled = failed > 0) { onRetry() }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (reading) {
            CircularProgressIndicator(
                modifier = Modifier.size(14.dp), color = Accent, strokeWidth = 2.dp,
            )
            Spacer(Modifier.size(8.dp))
            Text(
                "正在读取其他文件夹 · 已找到 $found 张",
                style = SonnyType.meta, color = TextMid,
            )
        } else {
            Text(
                "部分照片尚未读取 · 重试",
                style = SonnyType.meta, color = ErrorRed,
            )
        }
    }
}

/**
 * 网格单元：缩略图三级缓存 + RAW 角标 + 已导入标识 + 导入进度环 + 选中序号。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DeviceCell(
    item: DlnaItem,
    vm: DeviceViewModel,
    selected: Boolean,
    selectOrder: Int,
    downloaded: Boolean,
    importTask: com.sonnyapp.core.importer.ImportTask?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    var bmp by remember(item.id) { mutableStateOf(vm.peekThumb(item.id)) }
    LaunchedEffect(item.id) {
        if (bmp != null) return@LaunchedEffect
        delay(90)
        bmp = vm.loadThumb(item)
    }

    Box(
        Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(6.dp))
            .background(Ink2)
            .border(
                if (selected) 2.dp else 0.dp,
                if (selected) Accent else Color.Transparent,
                RoundedCornerShape(6.dp),
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        val b = bmp
        if (b != null) {
            androidx.compose.foundation.Image(
                bitmap = b.asImageBitmap(),
                contentDescription = item.title,
                modifier = Modifier.fillMaxSize(),
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            )
        }

        // 底部信息：只有文件名与规格，图本身是主角
        Column(
            Modifier.align(Alignment.BottomStart).fillMaxWidth()
                .background(ViewerCanvas.copy(alpha = 0.62f))
                .padding(horizontal = 5.dp, vertical = 3.dp),
        ) {
            Text(
                item.title,
                style = SonnyType.cellMeta, color = ViewerText, maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                if (item.canDownloadOriginal) {
                    DeviceViewModel.humanSize(item.originalSize)
                } else {
                    "RAW · JPEG 预览"
                },
                style = SonnyType.cellMeta, color = ViewerTextDim, maxLines = 1,
            )
        }

        if (item.isRaw) {
            Box(
                Modifier.align(Alignment.TopStart).padding(4.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(ViewerCanvas.copy(alpha = 0.8f))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            ) {
                Text("RAW", style = SonnyType.cellMeta, color = ViewerText)
            }
        }

        val task = importTask
        if (task != null && !task.isFinished) {
            Box(
                Modifier.fillMaxSize().background(ViewerCanvas.copy(alpha = 0.62f)),
                contentAlignment = Alignment.Center,
            ) {
                if (task.state == ImportState.RUNNING && task.fraction >= 0f) {
                    CircularProgressIndicator(
                        progress = { task.fraction },
                        modifier = Modifier.size(28.dp),
                        color = Accent,
                        strokeWidth = 3.dp,
                        trackColor = Ink3,
                    )
                } else {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = Accent, strokeWidth = 2.5.dp,
                    )
                }
            }
        }

        // 选中：序号 + 描边；已导入：中性底 + 勾（两者绝不共用同一形状）
        when {
            selected -> Box(
                Modifier.align(Alignment.TopEnd).padding(4.dp).size(20.dp)
                    .background(Accent, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "$selectOrder",
                    style = SonnyType.cellMeta,
                    color = OnAccent,
                )
            }

            downloaded -> Box(
                Modifier.align(Alignment.TopEnd).padding(4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(ViewerChip)
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            ) {
                Text("已导入", style = SonnyType.cellMeta, color = ViewerText)
            }
        }
    }
}

/** 悬浮导入进度胶囊。 */
@Composable
fun ImportPill(
    done: Int,
    total: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(Ink2)
            .border(1.dp, Accent.copy(alpha = 0.4f), RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(14.dp),
            color = Accent, strokeWidth = 2.dp,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            "导入中 $done/$total",
            style = SonnyType.body, color = Accent,
        )
    }
}

/** SAF 目录选择结果处理（设置页用）。 */
@Composable
fun RememberSaveTreePicker(onPicked: (String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            } catch (e: Exception) {
                // 有些 provider 不支持持久权限，忽略
            }
            onPicked(uri.toString())
        }
    }
    return { picker.launch(null) }
}
