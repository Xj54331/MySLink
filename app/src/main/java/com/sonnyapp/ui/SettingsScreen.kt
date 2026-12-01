package com.sonnyapp.ui

import android.net.Uri
import android.widget.Toast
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.sonnyapp.device.DeviceViewModel
import com.sonnyapp.theme.Accent
import com.sonnyapp.theme.ErrorRed
import com.sonnyapp.theme.Ink0
import com.sonnyapp.theme.Ink1
import com.sonnyapp.theme.Ink2
import com.sonnyapp.theme.SonnyType
import com.sonnyapp.theme.TextHi
import com.sonnyapp.theme.TextLo
import com.sonnyapp.theme.TextMid

/**
 * 设置页：所有技术项收纳在这里，主界面零暴露。
 *
 * 文案按交接文档改过：「保存到」代替「落盘位置」，「同时导入的照片数」
 * 代替「并发路数」，并明确「对下一批生效」。
 */
@Composable
fun SettingsScreen(
    vm: DeviceViewModel,
    diag: String,
    onBack: () -> Unit,
) {
    val concurrency by vm.imports.concurrency.collectAsState()
    val saveTree by vm.imports.saveTreeUri.collectAsState()
    val context = LocalContext.current
    var logOpen by remember { mutableStateOf(false) }
    val pickTree = RememberSaveTreePicker { uri ->
        vm.imports.setSaveTreeUri(uri)
        Toast.makeText(context, "已改用自选目录", Toast.LENGTH_SHORT).show()
    }

    val saveLabel = saveTree?.let {
        runCatching { vm.imports.treeLabel(Uri.parse(it)) }.getOrDefault("自选目录")
    } ?: "相册 · Pictures/SonnyLink"

    Box(Modifier.fillMaxSize().background(Ink0)) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TopBarAction("返回", onClick = onBack)
                Spacer(Modifier.width(4.dp))
                Text("设置", style = SonnyType.pageTitle, color = TextHi)
            }

            SectionTitle("保存到")
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink1)
                    .padding(16.dp),
            ) {
                Text(saveLabel, style = SonnyType.body, color = TextHi)
                Spacer(Modifier.height(4.dp))
                Text(
                    if (saveTree == null) {
                        "系统相册目录，免存储权限；「已导入」按拍摄日期索引这里"
                    } else {
                        "自选目录里的照片不会进入「按拍摄日期」，但会在「最近一次导入」里列出"
                    },
                    style = SonnyType.meta, color = TextLo,
                )
                Spacer(Modifier.height(4.dp))
                Text("修改后对下一批导入生效。", style = SonnyType.meta, color = TextLo)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallChip("选择目录") { pickTree() }
                    if (saveTree != null) {
                        SmallChip("恢复默认") { vm.imports.setSaveTreeUri(null) }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            SectionTitle("导入")
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink1)
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("同时导入的照片数", style = SonnyType.body, color = TextHi)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "相机端是小 HTTP 服务，调太高只会互相抢带宽。对下一批生效。",
                        style = SonnyType.meta, color = TextLo,
                    )
                }
                Spacer(Modifier.height(0.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (n in listOf(1, 3, 6, 8)) {
                        Text(
                            n.toString(),
                            style = SonnyType.meta,
                            color = if (concurrency == n) Color(0xFF171204) else TextMid,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(if (concurrency == n) Accent else Ink2)
                                .clickable { vm.imports.setConcurrency(n) }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            SectionTitle("诊断")
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink1)
                    .padding(16.dp)
                    .clickable { logOpen = true },
            ) {
                Text("诊断日志", style = SonnyType.body, color = TextHi)
                Spacer(Modifier.height(4.dp))
                Text(
                    "连接过程、Wi-Fi 状态、缓存统计 —— 排查「连不上 / 传不了」时一键复制",
                    style = SonnyType.meta, color = TextLo,
                )
            }

            Spacer(Modifier.height(10.dp))

            SectionTitle("连接")
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink1)
                    .padding(16.dp)
                    .clickable {
                        vm.disconnect()
                        onBack()
                    },
            ) {
                Text("断开相机", style = SonnyType.body, color = ErrorRed)
                Spacer(Modifier.height(4.dp))
                Text(
                    "结束本次会话。仍在导入的任务会标记为未完成，重连后可重试；" +
                        "已保存的照片不受影响。",
                    style = SonnyType.meta, color = TextLo,
                )
            }

            Spacer(Modifier.height(28.dp))
            Text(
                "SonnyLink 2.0 · 照片导入版\n第三方非官方软件，与索尼公司无任何关联\n仅用于连接你自己拥有的相机",
                style = SonnyType.meta, color = TextLo.copy(alpha = 0.7f),
                modifier = Modifier.padding(bottom = 24.dp),
            )
        }

        if (logOpen) {
            LogPanel(diag) { logOpen = false }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = SonnyType.sectionTitle,
        color = TextMid,
        modifier = Modifier.padding(top = 14.dp, bottom = 8.dp, start = 2.dp),
    )
}

@Composable
private fun SmallChip(text: String, onClick: () -> Unit) {
    Text(
        text,
        style = SonnyType.aux,
        color = TextMid,
        modifier = Modifier.clip(RoundedCornerShape(50))
            .background(Ink2)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}
