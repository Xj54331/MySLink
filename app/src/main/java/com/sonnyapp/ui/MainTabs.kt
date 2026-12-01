package com.sonnyapp.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sonnyapp.album.AlbumViewModel
import com.sonnyapp.album.ImportedScreen
import com.sonnyapp.core.importer.ImportState
import com.sonnyapp.device.DeviceViewModel
import com.sonnyapp.theme.Accent
import com.sonnyapp.theme.Ink1
import com.sonnyapp.theme.SonnyType
import com.sonnyapp.theme.TextLo

private enum class Tab(val label: String) { CAMERA("相机"), IMPORTED("已导入") }

/**
 * 主骨架：相机 / 已导入 两个一级入口（都带文字标签）。
 *
 * 技术项（并发、保存位置、日志）仍收在设置页 —— 主界面只留照片。
 * 图标全部用 Canvas 自绘并继承内容色，当前目的地有明确的选中形状。
 */
@Composable
fun MainTabs(
    deviceVm: DeviceViewModel = viewModel(),
    albumVm: AlbumViewModel = viewModel(),
) {
    // 再次打开恢复上次的一级页（冷启动也生效）
    val context = androidx.compose.ui.platform.LocalContext.current
    val uiPrefs = remember { context.getSharedPreferences("sonnyapp_ui", 0) }
    var tab by rememberSaveable {
        mutableStateOf(
            runCatching { Tab.valueOf(uiPrefs.getString("lastTab", "CAMERA") ?: "CAMERA") }
                .getOrDefault(Tab.CAMERA),
        )
    }
    LaunchedEffect(tab) { uiPrefs.edit().putString("lastTab", tab.name).apply() }
    var settingsOpen by remember { mutableStateOf(false) }
    var settingsDiag by remember { mutableStateOf("") }
    var sheetOpen by rememberSaveable { mutableStateOf(false) }

    // 从导入结果页跳「查看本次」时，带上批次 ID
    var openBatchId by rememberSaveable { mutableStateOf<String?>(null) }

    val tasks by deviceVm.imports.tasks.collectAsState()
    val hasUnfinished = tasks.any { !it.isFinished }

    // 只在「从无到有」时自动弹抽屉：用户点过「后台继续」后不再反复弹回
    var wasActive by remember { mutableStateOf(false) }
    LaunchedEffect(hasUnfinished) {
        if (hasUnfinished && !wasActive) sheetOpen = true
        wasActive = hasUnfinished
    }

    // 回到前台（含从系统 Wi-Fi 设置返回、旋转后重新可见）都走一次统一检测
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) deviceVm.onAppResume()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Scaffold(
        containerColor = com.sonnyapp.theme.Ink0,
        bottomBar = {
            NavigationBar(containerColor = Ink1) {
                NavigationBarItem(
                    selected = tab == Tab.CAMERA,
                    onClick = { tab = Tab.CAMERA },
                    icon = { CameraIcon(selected = tab == Tab.CAMERA) },
                    label = { Text("相机", style = SonnyType.meta) },
                    colors = tabColors(),
                )
                NavigationBarItem(
                    selected = tab == Tab.IMPORTED,
                    onClick = {
                        tab = Tab.IMPORTED
                        albumVm.refresh()
                    },
                    icon = { AlbumIcon(selected = tab == Tab.IMPORTED) },
                    label = { Text("已导入", style = SonnyType.meta) },
                    colors = tabColors(),
                )
            }
        },
    ) { inner ->
        Box(Modifier.fillMaxSize().padding(inner)) {
            when (tab) {
                Tab.CAMERA -> CameraScreen(
                    vm = deviceVm,
                    onOpenSettings = {
                        settingsDiag = deviceVm.buildDiag()
                        settingsOpen = true
                    },
                    onOpenImportSheet = { sheetOpen = true },
                    onGotoImported = {
                        tab = Tab.IMPORTED
                        albumVm.refresh()
                    },
                )

                Tab.IMPORTED -> ImportedScreen(
                    vm = albumVm,
                    batchId = openBatchId,
                    onOpenBatch = { id -> openBatchId = id },
                    onCloseBatch = { openBatchId = null },
                    onGotoCamera = { tab = Tab.CAMERA },
                    onOpenImportSheet = { sheetOpen = true },
                )
            }

            if (sheetOpen) {
                ImportSheet(
                    vm = deviceVm,
                    onViewBatch = { batchId ->
                        openBatchId = batchId
                        tab = Tab.IMPORTED
                        albumVm.refresh()
                        sheetOpen = false
                    },
                    onGotoImported = {
                        tab = Tab.IMPORTED
                        albumVm.refresh()
                        sheetOpen = false
                    },
                    onDismiss = { sheetOpen = false },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }

            // 抽屉收起时的悬浮进度胶囊（两个一级页都能再唤起）
            val visibleTasks = tasks.filter { !it.isFinished }
            if (visibleTasks.isNotEmpty() && !sheetOpen) {
                ImportPill(
                    done = tasks.count { it.state == ImportState.DONE },
                    total = tasks.size,
                    onClick = { sheetOpen = true },
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp),
                )
            }
        }
    }

    if (settingsOpen) {
        SettingsScreen(
            vm = deviceVm,
            diag = settingsDiag,
            onBack = { settingsOpen = false },
        )
    }
}

@Composable
private fun tabColors() = NavigationBarItemDefaults.colors(
    selectedIconColor = Accent,
    selectedTextColor = Accent,
    unselectedIconColor = TextLo,
    unselectedTextColor = TextLo,
    indicatorColor = Color.Transparent,
)

/** 相机轮廓 + 镜头。选中时镜头实心。 */
@Composable
private fun CameraIcon(selected: Boolean) {
    val tint = LocalContentColor.current
    Canvas(Modifier.size(24.dp)) {
        val stroke = Stroke(width = size.width * 0.075f)
        val r = size.width * 0.14f
        drawRoundRect(
            color = tint,
            topLeft = Offset(size.width * 0.05f, size.height * 0.26f),
            size = Size(size.width * 0.9f, size.height * 0.58f),
            cornerRadius = CornerRadius(r, r),
            style = if (selected) Stroke(width = size.width * 0.13f) else stroke,
        )
        drawLine(
            color = tint,
            start = Offset(size.width * 0.33f, size.height * 0.26f),
            end = Offset(size.width * 0.37f, size.height * 0.15f),
            strokeWidth = size.width * 0.075f,
        )
        drawLine(
            color = tint,
            start = Offset(size.width * 0.63f, size.height * 0.26f),
            end = Offset(size.width * 0.59f, size.height * 0.15f),
            strokeWidth = size.width * 0.075f,
        )
        drawCircle(
            color = tint,
            radius = size.width * 0.17f,
            center = Offset(size.width * 0.5f, size.height * 0.55f),
            style = if (selected) androidx.compose.ui.graphics.drawscope.Fill else stroke,
        )
    }
}

/** 2x2 网格；选中时加一圈轮廓，明确「当前目的地」。 */
@Composable
private fun AlbumIcon(selected: Boolean) {
    val tint = LocalContentColor.current
    Canvas(Modifier.size(24.dp)) {
        val s = size.width * 0.34f
        val gap = size.width * 0.1f
        val startX = (size.width - s * 2 - gap) / 2
        val startY = (size.height - s * 2 - gap) / 2
        val r = CornerRadius(size.width * 0.06f, size.width * 0.06f)
        if (selected) {
            drawRoundRect(
                tint, Offset(startX - 2.dp.toPx(), startY - 2.dp.toPx()),
                Size(s * 2 + gap + 4.dp.toPx(), s * 2 + gap + 4.dp.toPx()),
                CornerRadius(r.x + 2.dp.toPx(), r.y + 2.dp.toPx()),
                style = Stroke(width = 1.5.dp.toPx()),
            )
        }
        drawRoundRect(tint, Offset(startX, startY), Size(s, s), r)
        drawRoundRect(tint, Offset(startX + s + gap, startY), Size(s, s), r)
        drawRoundRect(tint, Offset(startX, startY + s + gap), Size(s, s), r)
        drawRoundRect(tint, Offset(startX + s + gap, startY + s + gap), Size(s, s), r)
    }
}
