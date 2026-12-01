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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sonnyapp.core.importer.ImportBatch
import com.sonnyapp.core.importer.ImportQueue
import com.sonnyapp.core.importer.ImportState
import com.sonnyapp.core.importer.ImportTask
import com.sonnyapp.core.importer.RateSampler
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
 * 结束态的标题、数量、保存位置、目标照片全部取自同一批结果（[ImportBatch]），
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
    val tasks by vm.imports.tasks.collectAsState()
    val batches by vm.imports.batches.collectAsState()
    if (tasks.isEmpty()) return

    val context = LocalContext.current
    val batchId = tasks.lastOrNull { it.batchId.isNotEmpty() }?.batchId
    val batch: ImportBatch? = batches.firstOrNull { it.id == batchId }
    val unfinished = tasks.filter { !it.isFinished }
    val doneCount = tasks.count { it.state == ImportState.DONE }
    val failedCount = tasks.count { it.state == ImportState.FAILED }

    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
            .background(Ink1)
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        if (unfinished.isEmpty()) {
            ResultContent(
                batch = batch,
                doneCount = doneCount,
                failedCount = failedCount,
                onViewBatch = {
                    if (batch != null) onViewBatch(batch.id) else onGotoImported()
                },
                onRetry = {
                    if (batchId == null) return@ResultContent
                    val n = vm.imports.retryFailed(batchId)
                    if (n == 0) {
                        Toast.makeText(
                            context,
                            "请先重新连接相机，再重试未完成的照片",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                },
                onFinish = {
                    vm.imports.clearFinished()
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
                "正在导入 ${doneCount} / ${tasks.size} 张",
                style = SonnyType.sectionTitle, color = TextHi,
            )
            if (failedCount > 0) {
                Text(
                    "失败 $failedCount",
                    style = SonnyType.meta, color = ErrorRed,
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        val totalBytes = tasks.sumOf { it.totalBytes.coerceAtLeast(0) }
        val doneBytes = tasks.sumOf {
            if (it.state == ImportState.DONE) it.totalBytes.coerceAtLeast(0)
            else it.doneBytes.coerceAtLeast(0)
        }
        if (totalBytes > 0) {
            LinearProgressIndicator(
                progress = { (doneBytes.toFloat() / totalBytes).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(4.dp),
                color = Accent,
                trackColor = Ink3,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "${ImportQueue.humanSize(doneBytes)} / ${ImportQueue.humanSize(totalBytes)}",
                style = SonnyType.meta, color = TextLo,
            )
        } else {
            Text(
                "已传 ${ImportQueue.humanSize(doneBytes)} · 共 ${tasks.size} 张",
                style = SonnyType.meta, color = TextLo,
            )
        }

        Spacer(Modifier.height(8.dp))
        Column(
            Modifier.fillMaxWidth().heightIn(max = 200.dp).verticalScroll(rememberScrollState()),
        ) {
            for (t in tasks) TaskRow(t)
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
            ) { Text("后台继续", style = SonnyType.body) }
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
    doneCount: Int,
    failedCount: Int,
    onViewBatch: () -> Unit,
    onRetry: () -> Unit,
    onFinish: () -> Unit,
) {
    val success = batch?.successCount ?: doneCount
    val failed = batch?.failedCount ?: failedCount
    var expanded by remember(batch?.id) { mutableStateOf(false) }

    Text(
        when {
            failed == 0 && success > 0 -> "$success 张已保存"
            success == 0 && failed > 0 -> "$failed 张未完成"
            success > 0 && failed > 0 -> "$success 张已保存，$failed 张未完成"
            else -> "没有可保存的照片"
        },
        style = SonnyType.sectionTitle, color = TextHi,
    )
    Spacer(Modifier.height(4.dp))
    Text(
        batch?.containerLabel?.let { "保存在 $it" } ?: "已写入相册",
        style = SonnyType.aux, color = TextLo,
        maxLines = 2, overflow = TextOverflow.Ellipsis,
    )

    if (failed > 0 && batch != null) {
        Spacer(Modifier.height(6.dp))
        Text(
            if (expanded) "收起失败详情" else "展开失败详情",
            style = SonnyType.meta, color = TextMid,
            modifier = Modifier.clickable { expanded = !expanded }
                .padding(vertical = 4.dp),
        )
        if (expanded) {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 160.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                for (r in batch.failed) {
                    Column(Modifier.padding(vertical = 3.dp)) {
                        Text(
                            r.title, style = SonnyType.meta, color = TextHi,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            r.reason.ifEmpty { "未知原因" },
                            style = SonnyType.meta, color = ErrorRed,
                        )
                    }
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
            ) { Text("查看本次 $success 张", style = SonnyType.body) }
        }
        if (failed > 0) {
            Button(
                onClick = onRetry,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Ink2, contentColor = TextHi,
                ),
                modifier = Modifier.weight(1f).height(48.dp),
            ) { Text("重试 $failed 张", style = SonnyType.body) }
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
private fun TaskRow(t: ImportTask) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(8.dp).clip(CircleShape)
                .background(
                    when (t.state) {
                        ImportState.DONE -> OkGreen
                        ImportState.FAILED -> ErrorRed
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
                    ImportState.QUEUED -> "排队中"
                    ImportState.RUNNING -> {
                        val rate = RateSampler.humanRate(t.doneBytes)
                        ImportQueue.humanSize(t.doneBytes) +
                            (if (t.totalBytes > 0) {
                                " / " + ImportQueue.humanSize(t.totalBytes)
                            } else {
                                ""
                            }) + (if (rate.isEmpty()) "" else " · $rate")
                    }
                    ImportState.DONE -> "已保存 · " + t.note
                    ImportState.FAILED -> "失败 · " + t.note.ifEmpty { "原因未知" }
                },
                style = SonnyType.meta,
                color = when (t.state) {
                    ImportState.DONE -> OkGreen
                    ImportState.FAILED -> ErrorRed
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
    }
}
