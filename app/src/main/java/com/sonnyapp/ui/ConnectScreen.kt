package com.sonnyapp.ui

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import com.sonnyapp.R
import com.sonnyapp.theme.LocalSonnyPalette
import com.sonnyapp.theme.AccentSoft
import com.sonnyapp.theme.Ink3
import com.sonnyapp.core.importer.ImportBatch
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sonnyapp.device.CameraPhase
import com.sonnyapp.device.DeviceViewModel
import com.sonnyapp.theme.Accent
import com.sonnyapp.theme.Ink1
import com.sonnyapp.theme.SonnyType
import com.sonnyapp.theme.TextHi
import com.sonnyapp.theme.TextLo
import com.sonnyapp.theme.TextMid

/**
 * 相机页的连接引导（**不是**整页，而是相机页里的一块内容）。
 *
 * 只放当前动作、原因和救援入口：
 *  - 主按钮永远只有一个，且随阶段变化
 *  - 手输 SSID / 地址 / 诊断日志全部收进「连接帮助」
 *  - 不同失败原因给不同文案，不把四种情况糊成一句「连接失败」
 */
@Composable
fun ConnectPane(
    vm: DeviceViewModel,
    onMonitor: () -> Unit,
    onOpenBatch: (String) -> Unit,
) {
    val context = LocalContext.current
    val phase by vm.phase.collectAsState()
    val busy by vm.busy.collectAsState()
    val status by vm.status.collectAsState()
    val wifi by vm.wifiState.collectAsState()
    var helpOpen by remember { mutableStateOf(false) }
    var showReport by remember { mutableStateOf(false) }
    val localPermission = "android.permission.ACCESS_LOCAL_NETWORK"
    val localBlocked = android.os.Build.VERSION.SDK_INT >= 37 &&
        context.checkSelfPermission(localPermission) != android.content.pm.PackageManager.PERMISSION_GRANTED
    val reader = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) vm.openSource(tree)
    }
    var forMonitor by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val localLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) { if (forMonitor) onMonitor() else vm.detectOnCurrentNetwork() }
        else Toast.makeText(context, "可在系统设置中检查本地网络权限", Toast.LENGTH_LONG).show()
    }

    fun connectWifi(monitor: Boolean = false) {
        forMonitor = monitor
        if (localBlocked) localLauncher.launch(localPermission)
        else if (monitor) onMonitor() else vm.detectOnCurrentNetwork()
    }

    // Android 13+ 读热点名需要「附近的设备」权限。第一次真正要用时再要，
    // 并且拒绝后什么都不影响 —— 仍可直接在当前网络上检测。
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        openWifiSettings(context)
    }

    fun openWifiWithPermission() {
        val needNearby = android.os.Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission("android.permission.NEARBY_WIFI_DEVICES") !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (needNearby) {
            permissionLauncher.launch("android.permission.NEARBY_WIFI_DEVICES")
        } else {
            openWifiSettings(context)
        }
    }

    val batches by vm.batches.collectAsState()
    val recent = remember(batches) { batches.firstOrNull { b -> b.records.any { it.ok } } }
    val dark = LocalSonnyPalette.current.dark
    val looking = phase == CameraPhase.DISCOVERING || phase == CameraPhase.CHECKING
    val retry = phase == CameraPhase.NO_SERVICE || phase == CameraPhase.DISCONNECTED
    val primaryWifi = !wifi.connected
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val artHeight = (maxHeight * 0.31f).coerceIn(116.dp, 246.dp)
        Column(
            Modifier.widthIn(max = 500.dp).fillMaxSize()
                .verticalScroll(rememberScrollState()).padding(horizontal = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CameraArt(Modifier.fillMaxWidth().height(artHeight))
            Spacer(Modifier.height(12.dp))
            Text(
                when {
                    looking -> "正在查找相机"
                    phase == CameraPhase.NO_SERVICE -> "连接 A7R2"
                    phase == CameraPhase.DISCONNECTED -> "相机已断开"
                    else -> "连接 A7R2"
                },
                style = SonnyType.pageTitle.copy(fontSize = 30.sp, lineHeight = 40.sp), color = TextHi,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                when {
                    looking -> "请让相机停留在「发送到智能手机」界面"
                    retry && !wifi.connected -> "手机已断开 Wi-Fi，请重新连接相机的 DIRECT- 热点"
                    retry -> "请在相机上选「发送到智能手机 → 在智能手机上选择」，保持连接 DIRECT- 热点"
                    primaryWifi -> "在相机上选择「发送到智能手机」，再连接相机热点"
                    else -> "在相机上选择「发送到智能手机」"
                },
                style = SonnyType.body, color = TextMid, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(14.dp))
            Row(
                Modifier.fillMaxWidth().clip(CircleShape)
                    .background(if (dark) androidx.compose.ui.graphics.Color.Transparent else AccentSoft)
                    .clickable(enabled = !busy) { openWifiWithPermission() }
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
            ) {
                WifiGlyph(Modifier.size(22.dp))
                Spacer(Modifier.width(10.dp))
                Text(
                    wifi.ssid?.takeIf { it.isNotBlank() }
                        ?: when {
                            !wifi.connected -> "尚未连接 Wi-Fi"
                            wifi.gateway != null -> "Wi-Fi 网关 · ${wifi.gateway}"
                            else -> "Wi-Fi 已连接 · 热点名不可见"
                        },
                    style = SonnyType.bodyStrong, color = TextHi, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(14.dp))
            Button(
                onClick = { if (primaryWifi) openWifiWithPermission() else connectWifi() },
                enabled = !busy,
                shape = if (dark) RoundedCornerShape(12.dp) else CircleShape,
                modifier = Modifier.fillMaxWidth().height(54.dp),
            ) {
                if (looking) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = Accent, strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                }
                Text(when {
                    looking -> "正在检测…"
                    busy -> "正在打开设备…"
                    primaryWifi -> "打开 Wi-Fi 设置"
                    localBlocked -> "允许本地网络并检测"
                    retry -> "重新检测"
                    else -> "检测当前 Wi-Fi"
                }, style = SonnyType.sectionTitle)
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                listOf("USB 相机", "读卡器", "监视器").forEachIndexed { i, label ->
                    androidx.compose.material3.Surface(
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(if (dark) 12.dp else 24.dp),
                        color = if (dark) Ink1 else com.sonnyapp.theme.AccentSoft,
                        enabled = !busy,
                        onClick = {
                            when (i) {
                                0 -> vm.openSource()
                                1 -> reader.launch(null)
                                else -> connectWifi(monitor = true)
                            }
                        },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(label, color = if (busy) TextMid else Accent, style = SonnyType.bodyStrong)
                        }
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (primaryWifi || retry || !wifi.looksLikeCamera) {
                    TextButton(
                        enabled = !busy,
                        onClick = { if (primaryWifi) connectWifi() else openWifiWithPermission() },
                    ) {
                        Text(if (primaryWifi) "检测当前 Wi-Fi" else "切换 Wi-Fi", style = SonnyType.aux)
                    }
                }
                TextButton(onClick = { helpOpen = true }) { Text("连接帮助", style = SonnyType.aux) }
            }
            if (phase == CameraPhase.IDLE && status.isNotBlank()) {
                Text(status, style = SonnyType.aux, color = TextMid, textAlign = TextAlign.Center)
            }
            if (!busy && (retry || status.isNotBlank()) && wifi.connected) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (localBlocked) {
                        TextButton(onClick = { connectWifi() }) {
                            Text("允许本地网络", style = SonnyType.aux)
                        }
                    }
                    TextButton(onClick = { showReport = true }) {
                        Text("查看连接诊断", style = SonnyType.aux)
                    }
                }
            }
            if (recent != null) {
                Spacer(Modifier.height(10.dp))
                Spacer(Modifier.fillMaxWidth().height(1.dp).background(Ink3))
                RecentShortcut(recent) { onOpenBatch(recent.id) }
            }
            Spacer(Modifier.height(12.dp))
        }
        if (showReport) {
            LogPanel(vm.buildDiag()) { showReport = false }
        }
    }
    if (helpOpen) {
        // 用 Dialog 而不是就地叠加：连接帮助要覆盖底部导航与顶栏，
        // 否则最后一块内容会被导航栏压住。
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { helpOpen = false },
            properties = androidx.compose.ui.window.DialogProperties(
                usePlatformDefaultWidth = false,
                // 这一页全是输入框，键盘一定会弹。让窗口跟随系统栏与输入法缩放
                // （不手动处理 inset），输入框聚焦时 Compose 会自动把它滚进可视区，
                // 「按地址直连」也就不会被键盘压在下面。
                decorFitsSystemWindows = true,
            ),
        ) {
            Box(Modifier.fillMaxSize()) {
                ConnectHelpSheet(vm = vm, onClose = { helpOpen = false })
            }
        }
    }
}

@Composable
private fun CameraArt(modifier: Modifier) {
    val dark = LocalSonnyPalette.current.dark
    val accent = Accent
    val line = TextLo
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            if (dark) {
                val halfWidth = minOf(size.width * 0.47f, size.height * 0.73f)
                for (x in listOf(-1, 1)) for (y in listOf(-1, 1)) {
                    val corner = center + Offset(x * halfWidth, y * size.height * 0.42f)
                    drawLine(line, corner, corner - Offset(x * 16.dp.toPx(), 0f), 1.5.dp.toPx())
                    drawLine(line, corner, corner - Offset(0f, y * 16.dp.toPx()), 1.5.dp.toPx())
                }
            } else {
                for (r in listOf(0.47f, 0.37f, 0.27f)) {
                    drawCircle(accent.copy(alpha = 0.065f), size.height * r)
                }
            }
        }
        if (!dark) WifiGlyph(Modifier.align(Alignment.TopCenter).padding(top = 12.dp).size(32.dp))
        Image(
            painterResource(if (dark) R.drawable.connect_dark else R.drawable.connect_light),
            contentDescription = "A7R2",
            modifier = Modifier.align(if (dark) Alignment.Center else Alignment.BottomCenter)
                .fillMaxWidth(if (dark) 0.82f else 0.94f).fillMaxSize(if (dark) 0.84f else 0.78f),
        )
    }
}

@Composable
private fun WifiGlyph(modifier: Modifier) {
    val tint = Accent
    Canvas(modifier) {
        val w = size.minDimension
        val origin = Offset(center.x, size.height * 0.81f)
        for (r in listOf(w * 0.34f, w * 0.60f)) {
            drawArc(tint, 225f, 90f, false, origin - Offset(r, r), Size(r * 2, r * 2),
                style = Stroke(w * 0.115f, cap = StrokeCap.Round))
        }
        drawCircle(tint, w * 0.09f, origin)
    }
}

@Composable
private fun RecentShortcut(batch: ImportBatch, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(90.dp).height(58.dp), contentAlignment = Alignment.Center) {
            val covers = remember(batch) { batch.succeeded.take(3) }
            covers.forEachIndexed { i, record ->
                val offset = i - (covers.size - 1) / 2f
                Box(Modifier.padding(start = (offset.coerceAtLeast(0f) * 32).dp,
                    end = ((-offset).coerceAtLeast(0f) * 32).dp)
                    .size(52.dp).rotate(10f * offset).background(Ink1).padding(2.dp)) {
                    val uri = Uri.parse(record.uri)
                    if (com.sonnyapp.core.dlna.DlnaItem("", title = record.title).isVideo)
                        com.sonnyapp.video.VideoThumb(uri, Modifier.fillMaxSize())
                    else AlbumThumb(uri)
                }
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text("最近导入", style = SonnyType.bodyStrong, color = TextHi)
            Text("${batch.successCount} 项", style = SonnyType.aux, color = TextMid)
        }
        Text("查看本次 ›", style = SonnyType.aux, color = Accent)
    }
}

/** 打开系统 Wi-Fi 设置；各家 ROM 的入口不同，失败时退回无线设置总入口。 */
private fun openWifiSettings(context: Context) {
    val candidates = listOf(
        Intent(Settings.ACTION_WIFI_SETTINGS),
        Intent(Settings.ACTION_WIRELESS_SETTINGS),
    )
    for (intent in candidates) {
        try {
            context.startActivity(intent)
            return
        } catch (e: Exception) {
            // 试下一个
        }
    }
    Toast.makeText(context, "无法打开系统 Wi-Fi 设置", Toast.LENGTH_SHORT).show()
}
