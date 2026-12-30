package com.sonnyapp.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.material3.LinearProgressIndicator
import com.sonnyapp.theme.Ink0
import com.sonnyapp.theme.Ink3
import com.sonnyapp.theme.TextHi
import com.sonnyapp.theme.TextMid
import com.sonnyapp.theme.AccentSoft
import com.sonnyapp.theme.LocalSonnyPalette
import com.sonnyapp.core.importer.ImportTask
import com.sonnyapp.core.importer.RateSampler
import com.sonnyapp.core.importer.transferProgress
import kotlinx.coroutines.delay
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
import com.sonnyapp.device.DeviceViewModel
import com.sonnyapp.theme.Accent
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
    var monitorOpen by rememberSaveable { mutableStateOf(false) }
    if (monitorOpen) {
        com.sonnyapp.monitor.MonitorScreen {
            deviceVm.monitoring = false
            monitorOpen = false
        }
        return
    }
    var settingsOpen by remember { mutableStateOf(false) }
    var settingsDiag by remember { mutableStateOf("") }
    var sheetOpen by rememberSaveable { mutableStateOf(false) }

    // 从导入结果页跳「查看本次」时，带上批次 ID
    var openBatchId by rememberSaveable { mutableStateOf<String?>(null) }

    val tasks by deviceVm.imports.tasks.collectAsState()
    val selection by deviceVm.selected.collectAsState()
    val hasUnfinished = tasks.any { !it.isFinished }

    // 只在「从无到有」时自动弹抽屉：用户点过「后台继续」后不再反复弹回
    var wasActive by remember { mutableStateOf(false) }
    LaunchedEffect(hasUnfinished) {
        if (hasUnfinished && !wasActive) sheetOpen = true
        wasActive = hasUnfinished
    }

    // 回到前台（含从系统 Wi-Fi 设置返回、旋转后重新可见）都走一次统一检测
    androidx.activity.compose.BackHandler(enabled = settingsOpen || sheetOpen) {
        if (settingsOpen) settingsOpen = false else sheetOpen = false
    }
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
            Column(Modifier.background(Ink0)) {
                if (tasks.isNotEmpty() && !sheetOpen &&
                    (if (tab == Tab.CAMERA) selection.isEmpty() else openBatchId == null)
                ) {
                    TransferBar(deviceVm, tasks, onClick = { sheetOpen = true })
                }
                Spacer(Modifier.fillMaxWidth().height(1.dp).background(Ink3))
                NavigationBar(containerColor = Ink0) {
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
            }
        },
    ) { inner ->
        Box(Modifier.fillMaxSize().padding(inner)) {
            when (tab) {
                Tab.CAMERA -> CameraScreen(
                    vm = deviceVm,
                    onMonitor = {
                        if (!deviceVm.imports.isActive) {
                            deviceVm.monitoring = true
                            deviceVm.disconnect()
                            monitorOpen = true
                        }
                    },
                    onOpenSettings = {
                        settingsDiag = deviceVm.buildDiag()
                        settingsOpen = true
                    },
                    onOpenImportSheet = { sheetOpen = true },
                    onOpenBatch = { id ->
                        openBatchId = id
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
                        deviceVm.imports.clearFinished(batchId)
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
            style = stroke,
        )
    }
}


@Composable
private fun AlbumIcon(selected: Boolean) {
    val tint = LocalContentColor.current
    Canvas(Modifier.size(24.dp)) {
        val w = size.width
        val line = w * if (selected) .095f else .075f
        drawRoundRect(tint, Offset(.07f*w, .1f*w), Size(.86f*w, .8f*w),
            CornerRadius(w*.12f), style = Stroke(line))
        drawCircle(tint, w*.085f, Offset(.32f*w, .34f*w))
        drawLine(tint, Offset(.09f*w,.76f*w), Offset(.36f*w,.51f*w), line)
        drawLine(tint, Offset(.33f*w,.51f*w), Offset(.54f*w,.68f*w), line)
        drawLine(tint, Offset(.49f*w,.68f*w), Offset(.92f*w,.32f*w), line)
    }
}

/** 在导航栏上方保留独立空间，避免挡住网格最后一行。 */
@Composable
private fun TransferBar(vm: DeviceViewModel, tasks: List<ImportTask>, onClick: () -> Unit) {
    val dark = LocalSonnyPalette.current.dark
    val progress = tasks.transferProgress()
    val paused by vm.imports.paused.collectAsState()
    val finished = tasks.all { it.isFinished }
    var speed by remember { mutableLongStateOf(0L) }
    LaunchedEffect(finished) {
        if (!finished) {
            val sampler = RateSampler(now = android.os.SystemClock::elapsedRealtime)
            while (true) {
                speed = sampler.update(vm.imports.tasks.value.sumOf { it.doneBytes })
                delay(500)
            }
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = if (dark) 8.dp else 10.dp, vertical = 6.dp)
        .clip(RoundedCornerShape(if (dark) 0.dp else 18.dp))
        .background(if (dark) Ink0 else AccentSoft).clickable(onClick = onClick)
        .padding(horizontal = 14.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!finished) {
                Text("↓", style = SonnyType.sectionTitle, color = if (dark) TextHi else Accent)
                Spacer(Modifier.width(10.dp))
            }
            Text(
                when {
                    paused && !finished -> "队列暂停 · ${progress.saved}/${progress.count}"
                    !finished -> "正在导入 ${progress.saved}/${progress.count}"
                    progress.failed > 0 -> "已保存 ${progress.saved} 项 · ${progress.failed} 项未完成"
                    else -> "已保存 ${progress.saved} 项 · 查看结果"
                },
                style = SonnyType.bodyStrong, color = TextHi, modifier = Modifier.weight(1f),
            )
            if (!finished && speed > 0) {
                Text(RateSampler.humanRate(speed), style = SonnyType.aux, color = TextMid)
            }
            Spacer(Modifier.width(16.dp))
            val color = TextHi
            Canvas(Modifier.size(16.dp)) {
                drawLine(color, Offset(0f, size.height*.7f), Offset(center.x, size.height*.25f), 2.dp.toPx())
                drawLine(color, Offset(center.x, size.height*.25f), Offset(size.width, size.height*.7f), 2.dp.toPx())
            }
        }
        if (!finished) {
            Spacer(Modifier.height(8.dp))
            val bar = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(6.dp))
            if (progress.total == null) LinearProgressIndicator(bar, color = Accent, trackColor = Ink3)
            else LinearProgressIndicator(progress = { progress.fraction }, modifier = bar, color = Accent, trackColor = Ink3)
        }
    }
}
