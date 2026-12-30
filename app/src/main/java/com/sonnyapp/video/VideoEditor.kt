package com.sonnyapp.video

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
internal fun VideoEditor(uri: Uri, title: String, at: Long, dismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var source by remember { mutableStateOf<VideoSource?>(null) }
    val inputs = remember(source) { source?.let { EditorInputs(it) } }
    var error by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf<ExportProgress?>(null) }
    var saved by remember { mutableStateOf<SavedCopy?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    LaunchedEffect(uri) {
        try {
            source = readVideoSource(context, uri)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = videoError(e)
        }
    }
    Dialog(
        onDismissRequest = { if (progress == null) dismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val view = LocalView.current
        DisposableEffect(view, progress != null) {
            val previous = view.keepScreenOn
            if (progress != null) view.keepScreenOn = true
            onDispose { view.keepScreenOn = previous }
        }
        Surface(
            modifier = Modifier.padding(12.dp).widthIn(max = 540.dp).fillMaxWidth().imePadding(),
            shape = MaterialTheme.shapes.extraLarge,
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                val running = progress
                val copy = saved
                when {
                    running != null -> {
                        Text(running.label, style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(16.dp))
                        val percent = running.percent
                        if (percent == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                        else {
                            LinearProgressIndicator({ percent / 100f }, Modifier.fillMaxWidth())
                            Text("$percent%")
                        }
                        Text("请保持应用在前台，原片将保留。", style = MaterialTheme.typography.bodySmall)
                        TextButton(
                            onClick = { if (progress?.publishing == false) job?.cancel() },
                            enabled = !running.publishing, modifier = Modifier.align(Alignment.End),
                        ) { Text("取消导出") }
                    }
                    copy != null -> {
                        Text("已保存至 Movies/SonnyLink", style = MaterialTheme.typography.titleMedium)
                        Text(copy.name, style = MaterialTheme.typography.bodySmall)
                        if (!copy.linked) Text("未能记录原片关联", style = MaterialTheme.typography.bodySmall)
                        Row(Modifier.align(Alignment.End)) {
                            TextButton(onClick = { sendVideo(context, copy.uri, copy.name) }) { Text("分享副本") }
                            Button(onClick = dismiss) { Text("完成") }
                        }
                    }
                    inputs == null -> {
                        Text(error ?: "正在读取原片…")
                        TextButton(onClick = dismiss, modifier = Modifier.align(Alignment.End)) { Text("关闭") }
                    }
                    else -> EditorForm(inputs, at, error, dismiss) { plan ->
                        if (progress != null) return@EditorForm
                        error = null
                        progress = ExportProgress("检查可用空间")
                        job = scope.launch {
                            try {
                                saved = exportVideo(context.applicationContext, uri, title, plan) { progress = it }
                            } catch (e: CancellationException) {
                                error = "已取消，原片未更改"
                                throw e
                            } catch (e: Exception) {
                                error = videoError(e)
                            } finally {
                                progress = null
                            }
                        }
                    }
                }
            }
        }
    }
}

// Keep the user's trim and custom fields across progress, cancellation and codec errors.
private class EditorInputs(val source: VideoSource) {
    val options = VideoFormat.presets(source.height > source.width)
    private val initial = options.lastOrNull { !it.proxy && it.width <= source.width && it.height <= source.height &&
        it.width <= 1920 && it.height <= 1920 } ?: options[2]
    val preset = mutableStateOf(initial)
    val custom = mutableStateOf(false)
    val width = mutableStateOf(initial.width.toString())
    val height = mutableStateOf(initial.height.toString())
    val rate = mutableStateOf(initial.mbps.toString())
    val audio = mutableStateOf(source.audio)
    val range = mutableStateOf(VideoRange(source.duration))
}

@Composable
private fun ColumnScope.EditorForm(
    inputs: EditorInputs, at: Long, error: String?, dismiss: () -> Unit, export: (VideoPlan) -> Unit,
) {
    val source = inputs.source
    val options = inputs.options
    var preset by inputs.preset
    var custom by inputs.custom
    var width by inputs.width
    var height by inputs.height
    var rate by inputs.rate
    var audio by inputs.audio
    var range by inputs.range
    val format = if (custom) VideoFormat(
        width.toIntOrNull() ?: 0, height.toIntOrNull() ?: 0, rate.replace(',', '.').toDoubleOrNull() ?: 0.0,
    ) else preset
    val plan = if (range.valid && format.valid) VideoPlan(format, range, audio) else null
    val hint = MaterialTheme.typography.bodySmall
    Column(
        Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("剪裁与导出", style = MaterialTheme.typography.titleLarge)
        Text("原片 ${source.width} × ${source.height} · ${seconds(source.duration)} 秒 · 保留原片", style = hint)
        TrimControl(range, at) { range = it }
        HorizontalDivider()
        Text("MP4 · H.264", style = MaterialTheme.typography.titleSmall)
        options.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                pair.forEach { option ->
                    FilterChip(
                        selected = !custom && preset == option,
                        onClick = {
                            preset = option
                            custom = false
                            width = option.width.toString()
                            height = option.height.toString()
                            rate = option.mbps.toString()
                        },
                        modifier = Modifier.weight(1f),
                        label = {
                            val kind = if (option.proxy) "代理 " else ""
                            val edge = minOf(option.width, option.height)
                            Text("$kind${edge}p\n${option.mbps.toInt()} Mbps", style = hint)
                        },
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("自定义分辨率和码率", Modifier.weight(1f))
            Switch(custom, { custom = it })
        }
        if (custom) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                NumberInput(width, "宽 px", Modifier.weight(1f), false) { width = it }
                NumberInput(height, "高 px", Modifier.weight(1f), false) { height = it }
                NumberInput(rate, "Mbps", Modifier.weight(1f)) { rate = it }
            }
            Text("宽高须为 144～4096 的偶数，总像素不超过 4096 × 2160。码率 0.5～150 Mbps。",
                style = hint, color = if (format.valid) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
        }
        if (source.audio) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("保留声音 · AAC", Modifier.weight(1f))
                Switch(audio, { audio = it })
            }
        } else Text("原片无音轨", style = hint)
        Text("等比缩放，比例不同时补黑边。实际码率取决于设备编码器。", style = hint)
    }
    if (error != null) Text(error, style = hint, color = MaterialTheme.colorScheme.error, maxLines = 3)
    if (plan != null) {
        val estimate = String.format(Locale.ROOT, "%.1f", plan.outputBytes / 1_000_000.0)
        Text("${format.width} × ${format.height} · ${seconds(plan.length)} 秒 · 约 $estimate MB", style = hint)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = dismiss) { Text("关闭") }
        Button(enabled = plan != null, onClick = { if (plan != null) export(plan) }) {
            Text(if (format.proxy) "生成代理" else "导出副本")
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TrimControl(range: VideoRange, at: Long, update: (VideoRange) -> Unit) {
    val start = range.startMs ?: 0L
    val end = range.endMs ?: range.durationMs
    RangeSlider(
        value = if (range.valid) start.toFloat()..end.toFloat() else 0f..range.durationMs.toFloat(),
        onValueChange = { update(range.drag(it)) }, enabled = range.valid,
        valueRange = 0f..range.durationMs.toFloat(),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        NumberInput(range.start, "起点（秒）", Modifier.weight(1f)) { update(range.copy(start = it)) }
        NumberInput(range.end, "终点（秒）", Modifier.weight(1f)) { update(range.copy(end = it)) }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
        for (left in listOf(true, false)) {
            Row {
                for (delta in listOf(-100L, 100L)) {
                    val target = (if (left) start else end) + delta
                    val allowed = if (left) target in 0L until end else target > start && target <= range.durationMs
                    TextButton(
                        onClick = { update(if (left) range.copy(start = seconds(target)) else range.copy(end = seconds(target))) },
                        enabled = range.valid && allowed, contentPadding = PaddingValues(horizontal = 4.dp),
                    ) { Text(if (delta < 0) "−0.1" else "+0.1") }
                }
            }
        }
    }
    if (!range.valid) Text("起点须早于终点，且不能超出原片，最多保留三位小数。",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = { update(range.copy(start = seconds(at))) }, enabled = at in 0L until end) {
            Text("从当前开始")
        }
        TextButton(onClick = { update(range.copy(end = seconds(at))) }, enabled = at > start && at <= range.durationMs) {
            Text("到当前结束")
        }
        TextButton(onClick = { update(VideoRange(range.durationMs)) }, enabled = !range.full) { Text("全片") }
    }
}

@Composable
private fun NumberInput(
    value: String, label: String, modifier: Modifier, decimal: Boolean = true, edit: (String) -> Unit,
) {
    OutlinedTextField(
        value, { if (it.length <= 14) edit(it) }, modifier, singleLine = true, label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Number),
    )
}
