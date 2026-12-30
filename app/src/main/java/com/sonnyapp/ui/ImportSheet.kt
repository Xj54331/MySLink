package com.sonnyapp.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import kotlinx.coroutines.delay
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sonnyapp.core.importer.ImportBatch
import com.sonnyapp.core.importer.ImportQueue
import com.sonnyapp.core.importer.ImportState
import com.sonnyapp.core.importer.ImportTask
import com.sonnyapp.core.importer.RateSampler
import com.sonnyapp.core.importer.transferProgress
import com.sonnyapp.device.DeviceViewModel
import com.sonnyapp.theme.Accent
import com.sonnyapp.theme.ErrorRed
import com.sonnyapp.theme.Ink1
import com.sonnyapp.theme.Ink2
import com.sonnyapp.theme.Ink3
import com.sonnyapp.theme.OkGreen
import com.sonnyapp.theme.SonnyType
import com.sonnyapp.theme.TextHi
import com.sonnyapp.theme.TextLo
import com.sonnyapp.theme.TextMid

/**
 * 导入面板：进度 + **真实结果**。
 *
 * 结束态的标题、数量、保存位置、目标文件全部取自同一批结果（[ImportBatch]），
 * 不再用「已写入 相册 · Pictures/SonnyLink」这种可能与实际不符的固定文案。
 */
@Composable
fun ImportSheet(
    vm: DeviceViewModel,
    onViewBatch: (String) -> Unit,
    onGotoImported: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val allTasks by vm.imports.tasks.collectAsState()
    val paused by vm.imports.paused.collectAsState()
    val publishing by vm.imports.publishing.collectAsState()
    val batches by vm.imports.batches.collectAsState()
    if (allTasks.isEmpty()) return

    val context = LocalContext.current
    val byBatch = allTasks.groupBy { it.batchId }
    var selectedBatch by remember { mutableStateOf<String?>(null) }
    val batchId = selectedBatch?.takeIf { it in byBatch }
        ?: allTasks.firstOrNull { !it.isFinished }?.batchId
        ?: allTasks.last().batchId
    val tasks = byBatch.getValue(batchId)
    val batch: ImportBatch? = batches.firstOrNull { it.id == batchId }
    val summary = tasks.transferProgress()
    val doneCount = summary.saved
    val failedCount = summary.failed
    val runningCount = allTasks.count { it.state == ImportState.RUNNING }
    fun retry(itemId: String?) {
        val n = vm.retryImport(batchId, itemId)
        val message = when {
            n == 0 -> "请连接原相机，等文件列表读取完成后重试"
            paused -> "已加入队列，点「继续全部」开始传输"
            else -> null
        }
        if (message != null) Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
            .background(Ink1)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        if (byBatch.size > 1) {
            val ids = byBatch.keys.toList()
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(ids.size) { index ->
                    val id = ids[index]
                    val entries = byBatch.getValue(id)
                    val label = when {
                        paused && entries.any { !it.isFinished } -> "已暂停"
                        entries.any { !it.isFinished } -> "导入中"
                        entries.any { it.state == ImportState.FAILED } -> "未完成"
                        else -> "已保存"
                    }
                    Text(
                        "第${index + 1}批 · $label", style = SonnyType.meta,
                        color = if (id == batchId) Accent else TextMid,
                        modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Ink2)
                            .clickable { selectedBatch = id }.padding(horizontal = 12.dp, vertical = 12.dp),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        if (allTasks.any { !it.isFinished }) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        paused && runningCount > 0 -> "已暂停新任务，正在传输的 $runningCount 项将继续完成"
                        paused -> "导入已暂停，已保存的文件会保留"
                        else -> "暂停后，正在传输的文件会继续完成"
                    },
                    style = SonnyType.aux, color = TextMid, modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { vm.imports.setPaused(!paused) }) {
                    Text(if (paused) "继续全部" else "暂停全部", color = Accent)
                }
            }
        }
        if (tasks.all { it.isFinished }) {
            ResultContent(
                batch = batch,
                tasks = tasks,
                doneCount = doneCount,
                failedCount = failedCount,
                onViewBatch = {
                    if (batch != null) onViewBatch(batch.id) else onGotoImported()
                },
                onRetry = ::retry,
                onFinish = {
                    vm.imports.clearFinished(batchId)
                    onDismiss()
                },
            )
            return@Column
        }

        // ---- 进行中 ----
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                (if (paused) "已暂停" else "正在导入") + " $doneCount / ${tasks.size} 项",
                style = SonnyType.sectionTitle, color = TextHi,
            )
            if (failedCount > 0) {
                Text(
                    "未完成 $failedCount",
                    style = SonnyType.meta, color = ErrorRed,
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        val sampler = remember(batchId) { RateSampler(now = android.os.SystemClock::elapsedRealtime) }
        var speed by remember(batchId) { mutableLongStateOf(0L) }
        LaunchedEffect(batchId) {
            while (true) {
                speed = sampler.update(vm.imports.tasks.value.filter { it.batchId == batchId }.sumOf { it.doneBytes })
                delay(500)
            }
        }
        val total = summary.total
        if (total != null && total > 0 || paused && runningCount == 0) {
            LinearProgressIndicator(
                progress = { summary.fraction },
                modifier = Modifier.fillMaxWidth().height(4.dp),
                color = Accent, trackColor = Ink3,
            )
        } else {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(4.dp),
                color = Accent, trackColor = Ink3,
            )
        }
        Spacer(Modifier.height(8.dp))
        val transferred = if (summary.bytes == 0L) "0 B" else ImportQueue.humanSize(summary.bytes)
        val details = buildList {
            add(if (total != null) "$transferred / ${ImportQueue.humanSize(total)}" else "已传 $transferred")
            if (speed > 0 && (!paused || runningCount > 0)) add(RateSampler.humanRate(speed))
            if (total != null && failedCount == 0 && !paused) {
                val seconds = RateSampler.etaSeconds(total - summary.bytes, speed)
                if (seconds > 0) add(if (seconds < 60) "约剩 $seconds 秒" else "约剩 ${(seconds + 59) / 60} 分钟")
            }
        }
        Text(details.joinToString(" · "), style = SonnyType.aux, color = TextMid)

        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 200.dp)) {
            items(tasks, key = { it.id }) { task ->
                TaskRow(task, paused, onRetry = { retry(task.id) }, onCancel = { vm.imports.cancelItem(task.id) },
                    publishing = task.id in publishing)
            }
        }

        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = onDismiss,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Ink2, contentColor = TextHi,
                ),
                modifier = Modifier.weight(1f).height(48.dp),
            ) { Text(if (paused) "收起" else "后台继续", style = SonnyType.body) }
            Button(
                onClick = onGotoImported,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f).height(48.dp),
            ) { Text("去「已导入」", style = SonnyType.body) }
        }
    }
}

@Composable
private fun ResultContent(
    batch: ImportBatch?,
    tasks: List<ImportTask>,
    doneCount: Int,
    failedCount: Int,
    onViewBatch: () -> Unit,
    onRetry: (String?) -> Unit,
    onFinish: () -> Unit,
) {
    val success = batch?.successCount ?: doneCount
    val failed = maxOf(batch?.failedCount ?: 0, failedCount)
    val unfinished = tasks.filter { it.state == ImportState.FAILED }
    var expanded by remember(tasks.firstOrNull()?.batchId) { mutableStateOf(unfinished.size in 1..3) }

    Text(
        when {
            failed == 0 && success > 0 -> "$success 项已保存"
            success == 0 && failed > 0 -> "$failed 项未完成"
            success > 0 && failed > 0 -> "$success 项已保存，$failed 项未完成"
            else -> "没有可保存的文件"
        },
        style = SonnyType.sectionTitle, color = TextHi,
    )
    Spacer(Modifier.height(4.dp))
    Text(
        if (success > 0) batch?.containerLabel?.let { "保存在 $it" } ?: "已保存"
        else "未保存文件 · 查看未完成项后重试",
        style = SonnyType.aux, color = TextLo,
        maxLines = 2, overflow = TextOverflow.Ellipsis,
    )

    if (unfinished.isNotEmpty()) {
        Spacer(Modifier.height(6.dp))
        Text(
            if (expanded) "收起未完成项" else "查看未完成项 · 可逐项重试",
            style = SonnyType.meta, color = TextMid,
            modifier = Modifier.clickable { expanded = !expanded }
                .padding(vertical = 4.dp),
        )
        if (expanded) {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 180.dp)) {
                items(unfinished, key = { it.id }) { task ->
                    TaskRow(task, paused = false, onRetry = { onRetry(task.id) }, onCancel = {})
                }
            }
        }
    }

    Spacer(Modifier.height(12.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (success > 0) {
            Button(
                onClick = onViewBatch,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f).height(48.dp),
            ) { Text("查看本次 $success 项", style = SonnyType.body) }
        }
        if (failed > 0) {
            Button(
                onClick = { onRetry(null) },
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Ink2, contentColor = TextHi,
                ),
                modifier = Modifier.weight(1f).height(48.dp),
            ) { Text("重试 $failed 项", style = SonnyType.body) }
        }
    }
    Spacer(Modifier.height(6.dp))
    Text(
        "完成",
        style = SonnyType.body, color = TextMid,
        modifier = Modifier.clip(RoundedCornerShape(10.dp))
            .clickable { onFinish() }
            .padding(horizontal = 8.dp, vertical = 10.dp),
    )
}

@Composable
private fun TaskRow(t: ImportTask, paused: Boolean, onRetry: () -> Unit, onCancel: () -> Unit, publishing: Boolean = false) {
    val cancelled = t.state == ImportState.FAILED && t.note == "已取消"
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(8.dp).clip(CircleShape)
                .background(
                    when (t.state) {
                        ImportState.DONE -> OkGreen
                        ImportState.FAILED -> if (cancelled) TextLo else ErrorRed
                        ImportState.RUNNING -> Accent
                        ImportState.QUEUED -> Ink3
                    },
                ),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                t.title,
                style = SonnyType.meta, color = TextHi, maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                when (t.state) {
                    ImportState.QUEUED -> if (paused) "已暂停" else "排队中"
                    ImportState.RUNNING -> {
                        if (publishing) "正在保存" else (if (t.doneBytes == 0L) "正在连接" else ImportQueue.humanSize(t.doneBytes)) +
                            (if (t.totalBytes > 0) {
                                " / " + ImportQueue.humanSize(t.totalBytes)
                            } else {
                                ""
                            })
                    }
                    ImportState.DONE -> "已保存 · " + t.note
                    ImportState.FAILED -> if (cancelled) t.note else "失败 · " + t.note.ifEmpty { "原因未知" }
                },
                style = SonnyType.meta,
                color = when (t.state) {
                    ImportState.DONE -> OkGreen
                    ImportState.FAILED -> if (cancelled) TextLo else ErrorRed
                    else -> TextLo
                },
            )
        }
        if (t.state == ImportState.RUNNING) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                color = Accent, strokeWidth = 2.dp,
            )
        }
        if (!t.isFinished && !publishing) {
            TextButton(onClick = onCancel) { Text("取消", color = TextMid) }
        } else if (t.state == ImportState.FAILED) {
            TextButton(onClick = onRetry) { Text("重试", color = Accent) }
        }
    }
}
