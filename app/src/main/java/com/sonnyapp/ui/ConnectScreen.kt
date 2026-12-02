package com.sonnyapp.ui

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import com.sonnyapp.theme.ErrorRed
import com.sonnyapp.theme.Ink1
import com.sonnyapp.theme.Ink2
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
    onGotoImported: () -> Unit,
) {
    val context = LocalContext.current
    val phase by vm.phase.collectAsState()
    val busy by vm.busy.collectAsState()
    val status by vm.status.collectAsState()
    val wifi by vm.wifiState.collectAsState()
    var helpOpen by remember { mutableStateOf(false) }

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

    Box(Modifier.fillMaxSize()) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        Text("连接相机", style = SonnyType.pageTitle, color = TextHi)
        Spacer(Modifier.height(6.dp))
        Text(
            "相机一次只能跑一种模式。先在相机上打开「发送到智能手机」，手机再连它的热点。",
            style = SonnyType.aux, color = TextLo,
        )

        Spacer(Modifier.height(18.dp))
        WifiStatusCard(
            ssid = wifi.ssid,
            connected = wifi.connected,
            looksLikeCamera = wifi.looksLikeCamera,
        )

        Spacer(Modifier.height(16.dp))

        when (phase) {
            CameraPhase.DISCOVERING, CameraPhase.CHECKING -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = Accent, strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.size(10.dp))
                    Text(
                        if (phase == CameraPhase.CHECKING) "正在检查网络…" else "正在查找相机…",
                        style = SonnyType.body, color = TextHi,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "保持相机停留在「发送到智能手机」界面。查找通常需要几秒。",
                    style = SonnyType.aux, color = TextLo,
                )
                Spacer(Modifier.height(14.dp))
                OutlinedAction("打开 Wi-Fi 设置") { openWifiWithPermission() }
            }

            CameraPhase.NO_SERVICE -> {
                Text(
                    "已连接 Wi-Fi，暂未找到相机",
                    style = SonnyType.sectionTitle, color = TextHi,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "请让相机停留在「发送到智能手机」画面，然后点「再试一次」。",
                    style = SonnyType.aux, color = TextLo,
                )
                Spacer(Modifier.height(14.dp))
                PrimaryAction("再试一次") { vm.detectOnCurrentNetwork() }
                Spacer(Modifier.height(8.dp))
                OutlinedAction("打开 Wi-Fi 设置") { openWifiWithPermission() }
            }

            CameraPhase.DISCONNECTED -> {
                Text("相机已断开", style = SonnyType.sectionTitle, color = TextHi)
                Spacer(Modifier.height(6.dp))
                Text(
                    "已经导入的照片仍在「已导入」里，随时可以查看。",
                    style = SonnyType.aux, color = TextLo,
                )
                Spacer(Modifier.height(14.dp))
                PrimaryAction(if (busy) "正在重连…" else "重新连接", enabled = !busy) {
                    vm.detectOnCurrentNetwork()
                }
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onGotoImported) {
                    Text("去「已导入」看本机照片", style = SonnyType.body, color = TextMid)
                }
            }

            else -> {
                StepGuide()
                Spacer(Modifier.height(16.dp))
                PrimaryAction("打开 Wi-Fi 设置") { openWifiWithPermission() }
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = { vm.detectOnCurrentNetwork() }, enabled = !busy) {
                    Text(
                        "已连好，检测当前网络",
                        style = SonnyType.body, color = TextMid,
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        Text(
            "Android 13 起读取热点名需要「附近的设备」权限。拒绝也不影响检测 —— " +
                "点「已连好，检测当前网络」照样能连。",
            style = SonnyType.meta, color = TextLo.copy(alpha = 0.8f),
        )

        Spacer(Modifier.height(14.dp))
        Text(
            "连接帮助 · 手动输入 SSID / 地址 · 诊断日志",
            style = SonnyType.meta, color = TextMid,
            modifier = Modifier.clip(RoundedCornerShape(50))
                .background(Ink1)
                .clickable { helpOpen = true }
                .padding(horizontal = 14.dp, vertical = 8.dp),
        )

        // 状态行只补充「上面没说过」的信息。
        // 未找到 / 已断开这几种状态，标题和说明已经把话说完了，
        // 再重复一遍只会让人以为出了第二个问题。
        val statusAddsInfo = status.isNotBlank() &&
            phase != CameraPhase.NO_SERVICE &&
            phase != CameraPhase.DISCONNECTED &&
            phase != CameraPhase.CHECKING &&
            phase != CameraPhase.DISCOVERING
        if (statusAddsInfo) {
            Spacer(Modifier.height(10.dp))
            Text(
                status,
                style = SonnyType.meta,
                color = if (phase == CameraPhase.NO_SERVICE) ErrorRed else TextLo,
                maxLines = 3, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(24.dp))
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
}

@Composable
private fun WifiStatusCard(
    ssid: String?,
    connected: Boolean,
    looksLikeCamera: Boolean,
) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Ink1)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                ssid?.let { "当前 Wi-Fi：$it" }
                    ?: if (connected) "已连接 Wi-Fi（系统未提供名称）" else "未连接 Wi-Fi",
                style = SonnyType.body, color = TextHi,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                when {
                    looksLikeCamera -> "看起来是相机热点"
                    connected -> "如果这就是相机热点，直接检测即可"
                    else -> "请先在系统设置里连上相机的 DIRECT-… 热点"
                },
                style = SonnyType.meta,
                color = if (looksLikeCamera) Accent else TextLo,
            )
        }
    }
}

@Composable
private fun StepGuide() {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink1)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        GuideRow("1", "相机菜单 → 应用程序 → 发送到智能手机")
        GuideRow("2", "手机 Wi-Fi 设置里连上相机的 DIRECT-… 热点")
        GuideRow("3", "回到 App，自动检测")
    }
}

@Composable
private fun GuideRow(n: String, text: String) {
    Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(
            Modifier.size(22.dp).clip(CircleShape).background(Ink2),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(n, style = SonnyType.meta, color = Accent)
        }
        Spacer(Modifier.size(12.dp))
        Text(text, style = SonnyType.aux, color = TextMid)
    }
}

@Composable
private fun PrimaryAction(
    text: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().height(52.dp),
    ) {
        Text(text, style = SonnyType.body)
    }
}

@Composable
private fun OutlinedAction(text: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Ink2, contentColor = TextHi,
        ),
        modifier = Modifier.fillMaxWidth().height(52.dp),
    ) {
        Text(text, style = SonnyType.body)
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
