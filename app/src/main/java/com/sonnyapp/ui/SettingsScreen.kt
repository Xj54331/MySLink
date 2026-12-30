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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import com.sonnyapp.device.DeviceViewModel
import com.sonnyapp.theme.AccentSoft
import com.sonnyapp.theme.AccentTheme
import com.sonnyapp.theme.Appearance
import com.sonnyapp.theme.LocalSonnyPalette
import com.sonnyapp.theme.ThemeMode
import com.sonnyapp.theme.ViewerText
import com.sonnyapp.theme.Accent
import com.sonnyapp.theme.ErrorRed
import com.sonnyapp.theme.Ink0
import com.sonnyapp.theme.Ink1
import com.sonnyapp.theme.Ink2
import com.sonnyapp.theme.Ink3
import com.sonnyapp.theme.OnAccent
import com.sonnyapp.theme.SonnyType
import com.sonnyapp.theme.TextHi
import com.sonnyapp.theme.TextLo
import com.sonnyapp.theme.TextMid

/**
 * 设置页：所有技术项收纳在这里，主界面零暴露。
 *
 * 文案按交接文档改过：「保存到」代替「落盘位置」，「同时导入的文件数」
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
    } ?: "系统相册 · Pictures 或 Movies 下的 SonnyLink"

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

            SectionTitle("外观")
            AppearanceCard()

            Spacer(Modifier.height(10.dp))

            SectionTitle("保存到")
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink1)
                    .padding(16.dp),
            ) {
                Text(saveLabel, style = SonnyType.body, color = TextHi)
                Spacer(Modifier.height(4.dp))
                Text(
                    if (saveTree == null) {
                        "照片和 RAW 保存到 Pictures，视频保存到 Movies。可在「已导入」查看。"
                    } else {
                        "自选目录按最近 50 个批次关联。撤销目录权限后，部分项目可能无法打开。"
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
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink1)
                    .padding(16.dp),
            ) {
                Text("同时导入的文件数", style = SonnyType.body, color = TextHi)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Wi-Fi 默认 3 项，连接不稳定时可改为 1 项。USB 相机逐次读取。",
                    style = SonnyType.aux, color = TextMid,
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (n in listOf(1, 3, 6, 8)) {
                        val selected = concurrency == n
                        androidx.compose.material3.FilterChip(
                            selected = selected,
                            onClick = { vm.imports.setConcurrency(n) },
                            label = { Text("$n 项", style = SonnyType.aux) },
                            modifier = Modifier.weight(1f).height(48.dp),
                            colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Accent, selectedLabelColor = OnAccent,
                                labelColor = TextHi,
                            ),
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            val notification = "android.permission.POST_NOTIFICATIONS"
            val allowNotices = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
            ) { granted ->
                Toast.makeText(context, if (granted) "后台导入时可在通知栏暂停或继续" else "导入进度仍可在应用内查看",
                    Toast.LENGTH_SHORT).show()
            }
            SmallChip("后台导入通知") {
                if (android.os.Build.VERSION.SDK_INT >= 33 &&
                    context.checkSelfPermission(notification) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    allowNotices.launch(notification)
                } else {
                    runCatching {
                        context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName))
                    }
                }
            }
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
                "SonnyLink 3.0 · 影像导入与监看\n第三方非官方软件，与索尼公司无任何关联\n仅用于连接你自己拥有的相机",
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


/* ------------------------------------------------------------------ *
 * 外观：显示模式 + 强调色
 * ------------------------------------------------------------------ */

@Composable
private fun AppearanceCard() {
    val mode = Appearance.mode
    val accent = Appearance.accent
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink1)
            .padding(16.dp),
    ) {
        Text("显示模式", style = SonnyType.body, color = TextHi)
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (m in ThemeMode.entries) {
                ModeChip(m, selected = m == mode, modifier = Modifier.weight(1f))
            }
        }

        Spacer(Modifier.height(18.dp))

        Text("强调色", style = SonnyType.body, color = TextHi)
        Text("默认配色随模式切换，浅色用蓝色，深色用橙色。", style = SonnyType.meta, color = TextLo)
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (a in AccentTheme.entries) {
                AccentChoice(a, selected = a == accent, modifier = Modifier.weight(1f))
            }
        }

        Spacer(Modifier.height(18.dp))

        AppearancePreview(accent)
    }
}

/** 三选一：用 selectable + RadioButton 角色，TalkBack 会读「已选中」。 */
@Composable
private fun ModeChip(mode: ThemeMode, selected: Boolean, modifier: Modifier = Modifier) {
    val accent = Accent
    Box(
        modifier
            .height(44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) AccentSoft else Ink2)
            .border(
                width = if (selected) 1.5.dp else 0.dp,
                color = if (selected) accent else Color.Transparent,
                shape = RoundedCornerShape(10.dp),
            )
            .selectable(selected = selected, role = Role.RadioButton) {
                Appearance.updateMode(mode)
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            mode.label,
            style = SonnyType.aux,
            color = if (selected) accent else TextMid,
        )
    }
}

/** 五个色块：选中时加描边 + 勾，色块本身显示的就是该主题下的实色。 */
@Composable
private fun AccentChoice(
    accentTheme: AccentTheme,
    selected: Boolean,
    modifier: Modifier = Modifier,
) {
    val swatch = if (LocalSonnyPalette.current.dark) accentTheme.dark else accentTheme.light
    val onSwatch = if (LocalSonnyPalette.current.dark) Color(0xFF0D0D10) else Color.White
    Column(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .selectable(selected = selected, role = Role.RadioButton) {
                Appearance.updateAccent(accentTheme)
            }
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(swatch)
                .border(
                    width = if (selected) 2.dp else 1.dp,
                    color = if (selected) TextHi else Ink3,
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Canvas(Modifier.size(16.dp)) {
                    val w = size.width
                    val p = Path().apply {
                        moveTo(w * 0.18f, w * 0.52f)
                        lineTo(w * 0.42f, w * 0.76f)
                        lineTo(w * 0.84f, w * 0.26f)
                    }
                    drawPath(p, color = onSwatch, style = Stroke(width = w * 0.16f))
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            accentTheme.label,
            style = SonnyType.meta,
            color = if (selected) TextHi else TextLo,
            maxLines = 1,
        )
    }
}

/** 效果预览：一张缩略图 + 已选数量 + 主操作按钮，用的就是当前配色。 */
@Composable
private fun AppearancePreview(accent: AccentTheme) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Ink2)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(52.dp).clip(RoundedCornerShape(8.dp))
                .background(
                    Brush.linearGradient(
                        listOf(Accent.copy(alpha = 0.85f), Accent.copy(alpha = 0.30f)),
                    ),
                ),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("已选 1 张", style = SonnyType.body, color = TextHi)
            Spacer(Modifier.height(2.dp))
            Text("导入按钮与选中态用这个颜色", style = SonnyType.meta, color = TextLo)
        }
        Box(
            Modifier.clip(RoundedCornerShape(10.dp)).background(Accent)
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Text("导入", style = SonnyType.aux, color = OnAccent)
        }
    }
}
