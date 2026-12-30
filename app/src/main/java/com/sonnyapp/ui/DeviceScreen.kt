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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.geometry.Size
import com.sonnyapp.theme.OkGreen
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
    onMonitor: () -> Unit,
    onOpenBatch: (String) -> Unit,
) {
    val groups by vm.groups.collectAsState()
    val allFiles by vm.allFiles.collectAsState()
    val connected by vm.connected.collectAsState()
    val busy by vm.busy.collectAsState()
    val grid = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    val selected by vm.selected.collectAsState()
    val downloadedIds by vm.downloadedIds.collectAsState()
    val importProgress by vm.importProgress.collectAsState()
    val scan by vm.scan.collectAsState()

    val context = LocalContext.current

    val prefs = remember { context.getSharedPreferences("sonnyapp_ui", 0) }
    var columns by remember { mutableStateOf(prefs.getInt("camera_columns", 3).coerceIn(2, 5)) }
    var selectMode by remember { mutableStateOf(selected.isNotEmpty()) }
    var preview by remember { mutableStateOf<Pair<List<DlnaItem>, Int>?>(null) }

    LaunchedEffect(connected) {
        if (!connected) {
            selectMode = false
            preview = null
        }
    }
    val showPane = !connected

    if (showPane) {
        Column(Modifier.fillMaxSize().background(Ink0)) {
            TopBar(
                title = "SonnyLink",
                subtitle = null,
                onOpenSettings = onOpenSettings,
            )
            ConnectPane(vm = vm, onMonitor = onMonitor, onOpenBatch = onOpenBatch)
        }
        return
    }

    val gap = photoGap()
    val gutter = photoGutter()
    Column(Modifier.fillMaxSize().background(Ink0)) {
        TopBar(
            title = vm.deviceName.ifEmpty { "相机" },
            onSelect = if (!connected || groups.isEmpty() || selectMode) null else {
                {
                    selectMode = true
                }
            },
            subtitle = when {
                connected -> "已连接"
                else -> "相机已断开 · 已导入的照片仍可查看"
            },
            subtitleColor = if (connected) TextLo else ErrorRed,
            onOpenSettings = onOpenSettings,
        )

        CameraTools(vm, groups, grid, columns, {
            columns = it
            prefs.edit().putInt("camera_columns", it).apply()
        }, onOpenImportSheet)
        val visible = remember(groups) { groups.flatMap { it.items } }
        if (selectMode) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                TopBarAction("取消") {
                    selectMode = false
                    vm.clearSelection()
                }
                Spacer(Modifier.weight(1f))
                if (visible.isNotEmpty()) {
                    TopBarAction(if (visible.all { it.id in selected }) "取消全选" else "全选结果") {
                        vm.toggleRange(visible)
                    }
                    TopBarAction("选未导入", color = Accent, onClick = vm::selectNewPhotos)
                }
            }
        }

        ScanBanner(
            reading = scan.reading,
            found = allFiles.size,
            failed = if (connected) scan.failedDirs else 0,
            onRetry = vm::retryFailedDirs,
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

            groups.isEmpty() && allFiles.isNotEmpty() -> {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Button(onClick = { vm.search(""); vm.setFilter(FilterMode.ALL) }) {
                        Text("没有匹配项 · 清空筛选", style = SonnyType.body)
                    }
                }
            }

            groups.isEmpty() -> {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("没有可读取的影像", style = SonnyType.body, color = TextHi)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            if (vm.repository.wired) "请检查存储卡或选择包含照片、视频的文件夹" else "确认相机停留在「发送到智能手机」界面",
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
                    columns = GridCells.Fixed(columns),
                    state = grid,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(
                        start = gutter, end = gutter, top = 0.dp,
                        bottom = if (selectMode) 96.dp else 24.dp,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(gap),
                    verticalArrangement = Arrangement.spacedBy(gap),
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
                                    "${g.items.size} 项",
                                    style = SonnyType.meta, color = TextLo,
                                )
                                Spacer(Modifier.weight(1f))
                                val day = if (selectMode) g.items else g.items.filterNot { it.id in downloadedIds }
                                if (day.isNotEmpty()) {
                                    Text(if (!selectMode) "选择未导入" else if (day.all { it.id in selected }) "取消当天" else "全选当天",
                                        style = SonnyType.aux, color = Accent,
                                        modifier = Modifier.clickable {
                                            selectMode = true
                                            vm.toggleRange(day)
                                        }.padding(horizontal = 6.dp, vertical = 10.dp))
                                }
                            }
                        }
                        items(g.items, key = { it.id }) { item ->
                            DeviceCell(
                                item = item,
                                vm = vm,
                                selected = selectMode && item.id in selected,
                                downloaded = item.id in downloadedIds,
                                importTask = importProgress[item.id],
                                onClick = {
                                    if (!connected) return@DeviceCell
                                    if (selectMode) {
                                        vm.toggle(item.id)
                                    } else {
                                        val list = visible
                                        preview = list to list.indexOfFirst { it.id == item.id }
                                    }
                                },
                                onLongClick = {
                                    if (!connected) return@DeviceCell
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
    if (selectMode && connected) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        Row(
            Modifier.fillMaxWidth().background(Ink1)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                val selItems = vm.selectedItems()
                Text(
                    if (selItems.isEmpty()) "点按文件选择"
                    else "已选 ${selItems.size} 项 · " +
                        DeviceViewModel.humanSize(selItems.sumOf { it.originalSize.coerceAtLeast(0) }),
                    style = SonnyType.body, color = TextHi,
                )
                val hidden = selected.size - groups.sumOf { g -> g.items.count { it.id in selected } }
                if (hidden > 0) Text("含筛选外 $hidden 项", style = SonnyType.meta, color = Accent)
                if (selItems.any { it.isRaw && !it.canDownloadOriginal }) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "无原件的 RAW 仅保存 JPEG 预览",
                        style = SonnyType.meta, color = TextLo,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Button(
                onClick = {
                    val out = vm.enqueueSelected()
                    if (out.accepted == 0) {
                        Toast.makeText(context, "所选文件已导入或已在队列中", Toast.LENGTH_SHORT).show()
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
                    if (selected.isEmpty()) "导入" else "导入 ${selected.size} 项",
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
        if (subtitle == null) {
            ApertureMark()
            Spacer(Modifier.width(10.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = SonnyType.pageTitle, color = TextHi, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.size(9.dp).background(if (subtitleColor == ErrorRed) ErrorRed else OkGreen, CircleShape))
                    Spacer(Modifier.width(6.dp))
                    Text(subtitle, style = SonnyType.aux, color = subtitleColor,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (onSelect != null) {
            TopBarAction("选择", color = Accent, onClick = onSelect)
        }
        Box(
            Modifier.size(48.dp).clip(CircleShape).semantics { contentDescription = "设置" }.clickable { onOpenSettings() },
            contentAlignment = Alignment.Center,
        ) {
            SettingsIcon()
        }
    }
}

@Composable
private fun ApertureMark() {
    val tint = Accent
    Canvas(Modifier.size(36.dp)) {
        val w = size.width
        val pivot = Offset(w * 0.42f, w * 0.58f)
        val blade = Path().apply {
            moveTo(pivot.x - w * .33f, pivot.y - w * .19f)
            quadraticTo(pivot.x - w * .23f, pivot.y - w * .39f, pivot.x, pivot.y - w * .38f)
            lineTo(pivot.x - w * .16f, pivot.y - w * .025f)
            close()
        }
        repeat(6) { rotate(it * 60f, pivot) { drawPath(blade, tint) } }
        for (r in listOf(.15f, .26f)) {
            drawArc(tint, -78f, 66f, false, Offset(w * (.71f - r), w * (.29f - r)),
                Size(w * r * 2, w * r * 2), style = Stroke(w * .06f))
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
 * 网格单元：缩略图三级缓存 + RAW 角标 + 已导入标识 + 导入进度环 + 选中标记。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DeviceCell(
    item: DlnaItem,
    vm: DeviceViewModel,
    selected: Boolean,
    downloaded: Boolean,
    importTask: com.sonnyapp.core.importer.ImportTask?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    var bmp by remember(item) { mutableStateOf(vm.peekThumb(item.id)) }
    LaunchedEffect(item) {
        if (bmp != null) return@LaunchedEffect
        delay(90)
        bmp = vm.loadThumb(item)
    }

    Box(
        Modifier
            .aspectRatio(1f)
            .clip(photoShape())
            .background(Ink2)
            .border(
                if (selected) 2.dp else 0.dp,
                if (selected) Accent else Color.Transparent,
                photoShape(),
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

        if (b == null) {
            Text(item.title, style = SonnyType.cellMeta, color = TextMid, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.Center).padding(6.dp))
        }

        if (item.isRaw || item.isVideo) {
            Box(
                Modifier.align(Alignment.TopStart).padding(4.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(ViewerCanvas.copy(alpha = 0.8f))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            ) {
                Text(if (item.isVideo) "▶ " + item.extension else if (item.canDownloadOriginal) "RAW" else "RAW 预览", style = SonnyType.cellMeta, color = ViewerText)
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

        // 选中：勾选 + 描边；已导入：中性底 + 文字（两者绝不共用同一形状）
        when {
            selected -> Box(
                Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp).border(1.dp, Color.White, CircleShape)
                    .background(Accent, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.size(16.dp).semantics { contentDescription = "已选择" }) {
                    val w = size.width
                    drawLine(Color.White, Offset(.14f*w, .5f*w), Offset(.41f*w, .77f*w), 2.dp.toPx())
                    drawLine(Color.White, Offset(.38f*w, .77f*w), Offset(.87f*w, .21f*w), 2.dp.toPx())
                }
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
