package com.sonnyapp.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.sonnyapp.device.DeviceViewModel
import com.sonnyapp.theme.ErrorRed
import com.sonnyapp.theme.Ink0
import com.sonnyapp.theme.Ink1
import com.sonnyapp.theme.SonnyType
import com.sonnyapp.theme.TextHi
import com.sonnyapp.theme.TextLo
import com.sonnyapp.theme.TextMid

/**
 * 连接帮助：手动 SSID / 密码、按地址直连、诊断日志。
 *
 * 这些是「救援入口」，不该占着首屏 —— 主界面只留当前动作与原因。
 */
@Composable
fun ConnectHelpSheet(vm: DeviceViewModel, onClose: () -> Unit) {
    // 弹层内容是「SSID / 密码 / 地址」几个输入框，键盘一定会弹。
    // Dialog 默认窗口不跟随输入法缩放，必须显式要求 ADJUST_RESIZE，
    // 否则 insets 里根本拿不到 IME 高度，imePadding() 也无从生效。
    val rootView = LocalView.current
    androidx.compose.runtime.SideEffect {
        (rootView.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
            ?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
    var ssid by remember { mutableStateOf(vm.savedSsid) }
    var pass by remember { mutableStateOf("") }
    var addr by remember { mutableStateOf("") }
    var logOpen by remember { mutableStateOf(false) }
    val status by vm.status.collectAsState()

    BackHandler { onClose() }

    Column(
        // inset 交给 Dialog 窗口处理（decorFitsSystemWindows = true），
        // 这里只负责滚动；输入框聚焦时 Compose 会把它带进可视区。
        Modifier.fillMaxSize().background(Ink0)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "关闭",
                style = SonnyType.body, color = TextMid,
                modifier = Modifier.clip(RoundedCornerShape(10.dp))
                    .clickable { onClose() }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
            Spacer(Modifier.size(8.dp))
            Text("连接帮助", style = SonnyType.sectionTitle, color = TextHi)
        }

        Text(
            "相机热点一般不需要在这里手动输入 —— 先在系统设置里连好，再回相机页检测即可。",
            style = SonnyType.aux, color = TextLo,
        )

        Spacer(Modifier.height(20.dp))
        Text("用 SSID / 密码连接", style = SonnyType.body, color = TextHi)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = ssid,
            onValueChange = { ssid = it },
            label = { Text("相机 SSID", style = SonnyType.meta) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = pass,
            onValueChange = { pass = it },
            label = { Text("密码", style = SonnyType.meta) },
            singleLine = true,
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = { vm.connect(ssid.trim(), pass.trim()) },
            enabled = ssid.isNotBlank(),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) { Text("用 SSID / 密码连接", style = SonnyType.body) }

        Spacer(Modifier.height(20.dp))
        Text("按设备描述地址直连", style = SonnyType.body, color = TextHi)
        Spacer(Modifier.height(4.dp))
        Text(
            "组播被屏蔽时用这条：地址形如 http://192.168.122.1:64321/dd.xml",
            style = SonnyType.meta, color = TextLo,
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = addr,
            onValueChange = { addr = it },
            label = { Text("设备描述 URL", style = SonnyType.meta) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = { vm.connectManual(addr.trim()) },
            enabled = addr.isNotBlank(),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) { Text("按地址直连", style = SonnyType.body) }

        Spacer(Modifier.height(20.dp))
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Ink1)
                .clickable { logOpen = true }
                .padding(16.dp),
        ) {
            Text("诊断日志", style = SonnyType.body, color = TextHi)
            Spacer(Modifier.height(4.dp))
            Text(
                "连接过程、Wi-Fi 状态、缓存统计 —— 排查「连不上 / 传不了」时一键复制",
                style = SonnyType.meta, color = TextLo,
            )
        }

        Spacer(Modifier.height(16.dp))
        Text(
            status,
            style = SonnyType.meta, color = ErrorRed,
        )
        Spacer(Modifier.height(24.dp))
    }

    if (logOpen) {
        LogPanel(vm.buildDiag()) { logOpen = false }
    }
}
