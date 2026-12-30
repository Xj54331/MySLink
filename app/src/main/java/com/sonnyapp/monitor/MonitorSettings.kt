package com.sonnyapp.monitor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider

private val charcoal = Color(0xff17191b)
private val amber = Color(0xffff8743)
private val muted = Color(0xffb9bec2)
private val hairline = Color(0xff34373a)
private val control = Color(0xff25282b)
private val monitorColors = darkColorScheme(
    surface = charcoal, onSurface = Color.White, primary = amber, onPrimary = charcoal,
    primaryContainer = Color(0xff4c3023), onPrimaryContainer = amber,
    surfaceVariant = control, onSurfaceVariant = muted, outline = hairline,
)
private val pages = listOf("帧率", "曝光", "构图", "色彩", "布局", "纯净")

@Composable
internal fun MonitorSettings(
    o: MonitorOptions, onChange: (MonitorOptions) -> Unit, onClose: () -> Unit,
    initialPerformance: Boolean = false, stats: FrameStats?, streamSize: String?, wifiPriority: Boolean, frozen: Boolean,
    hasReference: Boolean, chooseReference: () -> Unit, holdReference: (() -> Unit)?,
    clearReference: () -> Unit, chooseLut: () -> Unit,
    initialTab: Int = if (initialPerformance) 0 else 1,
    signal: Feed = Feed(),
) {
    var tab by remember(initialTab) { mutableIntStateOf(initialTab.coerceIn(pages.indices)) }
    val a = o.assist
    val layout = o.layout
    fun set(value: Assist) = onChange(o.copy(assist = value))
    fun place(value: MonitorLayout) = onChange(o.copy(layout = value))
    MonitorDrawer(
        tab, select = { tab = it }, close = onClose,
        reset = { onChange(MonitorOptions()); clearReference() },
    ) {
        when (tab) {
            0 -> {
                Performance(o, onChange, stats, streamSize, wifiPriority, frozen)
                if (signal.width > 0) {
                    Label("取景信号")
                    Hint("${signal.name}   ·   ${signal.width} × ${signal.height}")
                    if(o.telemetry) {
                        val extra = listOfNotNull(signal.info["exposureMode"], signal.info["focusMode"],
                            signal.info["batteryInfo"]).joinToString("   ·   ")
                        if(extra.isNotEmpty()) Hint(extra)
                    }
                }
            }
            1 -> {
                Choices("示波器", scopeTitles, a.scope) { set(a.copy(scope = it)) }
                Choices("峰值颜色", listOf("关", "红", "绿", "蓝", "黄"), peakColors.indexOf(a.peak)) {
                    set(a.copy(peak = peakColors[it]))
                }
                val sensitivity = listOf(75, 45, 25)
                Choices("峰值灵敏度", listOf("低", "中", "高"), sensitivity.indexOf(a.threshold)) {
                    set(a.copy(threshold = sensitivity[it]))
                }
                Choices("斑马纹阈值", zebraLimits.map { if (it == 0) "关" else "$it%" }, zebraLimits.indexOf(a.zebra)) {
                    set(a.copy(zebra = zebraLimits[it]))
                }
                Toggle("点测亮度与 RGB", o.probe) { onChange(o.copy(probe = it)) }
                Hint("开启后轻点画面选择测量位置。读数来自相机预览，仅供参考。")
            }
            2 -> {
                Choices("网格", listOf("关", "3×3", "4×4", "6×6"), gridLines.indexOf(o.grid)) {
                    onChange(o.copy(grid = gridLines[it]))
                }
                Choices("画幅线", ratios, o.aspect) { onChange(o.copy(aspect = it)) }
                val masks = listOf(0, 35, 65, 100)
                Choices("遮幅", masks.map { "$it%" }, masks.indexOf(o.mask)) {
                    onChange(o.copy(mask = masks[it]))
                }
                val safe = listOf(0, 80, 90, 95)
                Choices("安全框", listOf("关", "80%", "90%", "95%"), safe.indexOf(o.safe)) {
                    onChange(o.copy(safe = safe[it]))
                }
                Toggle("中心十字", o.center) { onChange(o.copy(center = it)) }
                Choices("变形宽银幕还原", stretches.map { "$it×" }, o.stretch) { onChange(o.copy(stretch = it)) }
                Choices("翻转", listOf("关", "水平", "垂直", "180°"), o.flip) { onChange(o.copy(flip = it)) }
            }
            3 -> {
                Choices("画面", listOf("原色", "伪色", "黑白", "蓝通道"), if (a.cube == null) a.mode else -1) {
                    set(a.copy(mode = it, cube = null))
                }
                ActionLine(if (a.cube == null) "载入 3D LUT (.cube)" else "更换 LUT", chooseLut)
                if (a.cube != null) Percent("LUT 强度", a.strength) { set(a.copy(strength = it)) }
                HorizontalDivider(color = hairline)
                ActionLine("选择参考图", chooseReference)
                if (holdReference != null) ActionLine("用当前取景帧作为参考", holdReference)
                if (hasReference) {
                    Percent("参考图不透明度", o.mix) { onChange(o.copy(mix = it)) }
                    ActionLine("移除参考图", clearReference)
                }
                Hint("参考图和 LUT 只在本次监视中使用。保存的取景帧保留原色，不含辅助线。")
            }
            4 -> {
                Toggle("显示机身返回的参数", o.telemetry) { onChange(o.copy(telemetry = it)) }
                Choices("横屏工具栏", listOf("右侧", "左侧"), if (layout.toolsLeft) 1 else 0) {
                    place(layout.copy(toolsLeft = it == 1))
                }
                Choices("示波器大小", ScopeSize.entries.map { it.title }, layout.size.ordinal) {
                    place(layout.copy(size = ScopeSize.entries[it]))
                }
                Choices("示波器透明度", listOf("40%", "60%", "80%", "100%"), (layout.opacity - 40) / 20) {
                    place(layout.copy(opacity = 40 + it * 20))
                }
                ActionLine("移至下一个角落") { place(layout.nextCorner()) }
                Hint("拖动示波器可调整位置，轻点放大。双击画面放大或还原，也可双指缩放，放大后拖动。")
            }
            5 -> {
                Hint("轻点取景画面切换纯净模式。进入后只保留下方勾选且已开启的工具。")
                Keep.entries.forEach { item ->
                    Toggle(item.title, item in o.keep) { checked ->
                        onChange(o.copy(keep = if (checked) o.keep + item else o.keep - item))
                    }
                }
            }
        }
    }
}

@Composable
private fun MonitorDrawer(
    tab: Int, select: (Int) -> Unit, close: () -> Unit, reset: () -> Unit, content: @Composable () -> Unit,
) {
    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        // Keep the live image visible for immediate comparison of exposure and color changes.
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { window?.setDimAmount(0.12f) }
        MaterialTheme(colorScheme = monitorColors) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val side = maxWidth > maxHeight
                Box(Modifier.matchParentSize().clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null, onClickLabel = "关闭监视工具", onClick = close,
                ))
                val panel = if (side) Modifier.align(Alignment.CenterEnd)
                    .width(minOf(310.dp, maxWidth * 0.64f)).fillMaxHeight()
                else Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.61f)
                Surface(
                    modifier = panel, color = charcoal,
                    shape = if (side) RoundedCornerShape(0.dp) else RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp),
                ) {
                    val edges = if (side) WindowInsetsSides.Vertical + WindowInsetsSides.End
                        else WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom
                    Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(edges))) {
                        if (!side) Box(
                            Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp)
                                .size(34.dp, 3.dp).background(Color(0xff55595d), RoundedCornerShape(2.dp)),
                        )
                        Row(
                            Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("监视工具", Modifier.weight(1f), color = Color.White, fontSize = 17.sp,
                                fontWeight = FontWeight.SemiBold)
                            TextButton(onClick = reset) { Text("重置工具", color = muted, fontSize = 12.sp) }
                            TextButton(onClick = close) { Text("完成", fontWeight = FontWeight.SemiBold) }
                        }
                        Row(Modifier.fillMaxWidth().selectableGroup()) {
                            pages.forEachIndexed { index, name ->
                                val selected = tab == index
                                Box(
                                    Modifier.weight(1f).heightIn(min = 40.dp)
                                        .selectable(selected, role = Role.Tab, onClick = { select(index) }),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(name, color = if (selected) amber else muted, fontSize = 13.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
                                    if (selected) Box(Modifier.align(Alignment.BottomCenter)
                                        .size(25.dp, 2.dp).background(amber))
                                }
                            }
                        }
                        HorizontalDivider(color = hairline)
                        key(tab) {
                            Column(
                                Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(9.dp),
                            ) { content() }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Performance(
    o: MonitorOptions, onChange: (MonitorOptions) -> Unit, stats: FrameStats?, streamSize: String?,
    wifiPriority: Boolean, frozen: Boolean,
) {
    Choices("显示节奏", listOf("均匀 15 帧", "均匀 30 帧"), if (o.targetFps == 15) 0 else 1, prominent = true) {
        onChange(o.copy(targetFps = if (it == 0) 15 else 30))
    }
    Hint("仅设置手机显示目标，不改变机身帧率，不插帧。")
    Label("实时帧率  ·  帧/秒")
    when {
        frozen -> Hint("已冻结，恢复画面后重新计数。")
        stats == null -> Hint("正在测量，请稍候…")
        else -> {
            Row(Modifier.fillMaxWidth().background(control, RoundedCornerShape(8.dp)).padding(vertical = 9.dp)) {
                listOf("接收" to stats.receivedFps, "解码" to stats.decodedFps, "绘制" to stats.drawnFps)
                    .forEach { (name, value) ->
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(value.toString(), color = if (name == "绘制") amber else Color.White,
                                fontFamily = FontFamily.Monospace, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                            Hint(name)
                        }
                    }
            }
            Text(stats.explanation(o.targetFps), color = amber, fontSize = 12.sp, lineHeight = 18.sp)
        }
    }
    HorizontalDivider(color = hairline)
    Choices("取景画质", LiveMode.entries.map { it.label }, o.liveMode.ordinal) {
        if (it != o.liveMode.ordinal) onChange(o.copy(liveMode = LiveMode.entries[it]))
    }
    Hint("切换画质会重新连接。流畅优先可降低延迟，画面可能变软，耗电可能增加。")
    if (!frozen && stats != null) {
        HorizontalDivider(color = hairline)
        Label("传输与绘制")
        Hint("机身时间戳估算  " + (stats.cameraFps?.let { "$it 帧/秒" } ?: "不可用"))
        Hint("调度 ${stats.pacedFps} 帧/秒   ·   跳过 ${stats.droppedFps} 帧/秒（含限帧）")
        Hint("平均解码 ${stats.decodeMs} ms   ·   绘制抖动 ${stats.jitterMs} ms")
        Hint("最长间隔   接收 ${stats.gapMs} ms   ·   绘制 ${stats.drawGapMs} ms")
        Hint("接收 ${stats.kbPerSec} KB/s   ·   取景规格 ${streamSize ?: "默认"}")
        if (wifiPriority) Hint("已请求低延迟 Wi-Fi")
    }
}

@Composable
private fun Choices(
    title: String, values: List<String>, current: Int, prominent: Boolean = false, change: (Int) -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Label(title)
        BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup()) {
            val unit = (values.maxOf { value -> value.sumOf { if (it.code < 128) 8.0 else 13.0 } }.toFloat() *
                LocalDensity.current.fontScale + 14f).coerceAtLeast(43f)
            val capacity = (maxWidth.value / unit).toInt().coerceAtLeast(1)
            val rows = (values.size + capacity - 1) / capacity
            val columns = (values.size + rows - 1) / rows
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                values.chunked(columns).forEachIndexed { row, labels ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        labels.forEachIndexed { column, label ->
                            val index = row * columns + column
                            val chosen = current == index
                            val fill = when {
                                !chosen -> control
                                prominent -> amber
                                else -> monitorColors.primaryContainer
                            }
                            Box(
                                Modifier.weight(1f).clip(RoundedCornerShape(7.dp)).background(fill)
                                    .selectable(chosen, role = Role.RadioButton, onClick = { change(index) })
                                    .heightIn(min = if (prominent) 42.dp else 38.dp)
                                    .padding(horizontal = 2.dp, vertical = 5.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(label, color = if (!chosen) muted else if (prominent) charcoal else amber,
                                    fontSize = if (prominent) 14.sp else 13.sp, lineHeight = 17.sp,
                                    fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal,
                                    textAlign = TextAlign.Center)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Toggle(title: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 41.dp).toggleable(checked, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), color = Color.White, fontSize = 14.sp)
        Switch(checked, onCheckedChange = null, modifier = Modifier.scale(0.79f))
    }
}

@Composable
private fun ActionLine(title: String, action: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = action).heightIn(min = 42.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), color = Color.White, fontSize = 14.sp)
        Text("›", color = amber, fontSize = 22.sp)
    }
}

@Composable
private fun Percent(title: String, value: Int, change: (Int) -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth()) {
            Label(title)
            Spacer(Modifier.weight(1f))
            Text("$value%", color = amber, fontSize = 13.sp)
        }
        Slider(value.toFloat(), { change(it.toInt()) }, valueRange = 0f..100f)
    }
}

@Composable
private fun Label(title: String) {
    Text(title, fontSize = 13.sp, lineHeight = 18.sp, color = Color.White, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun Hint(message: String) {
    Text(message, color = muted, fontSize = 12.sp, lineHeight = 17.sp)
}
