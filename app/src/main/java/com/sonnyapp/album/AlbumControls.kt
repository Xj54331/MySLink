package com.sonnyapp.album

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sonnyapp.core.importer.ImportBatch
import com.sonnyapp.theme.Accent
import com.sonnyapp.theme.ErrorRed
import com.sonnyapp.theme.Ink2
import com.sonnyapp.theme.OnAccent
import com.sonnyapp.theme.SonnyType
import com.sonnyapp.theme.TextHi
import com.sonnyapp.theme.TextLo
import com.sonnyapp.theme.TextMid
import com.sonnyapp.ui.TopBarAction
import com.sonnyapp.util.Dates

@Composable
internal fun AlbumChoices(content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) { content() }
}

@Composable
internal fun AlbumChoice(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label, style = SonnyType.aux, color = if (selected) OnAccent else TextMid,
        maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.widthIn(max = 180.dp).clickable(onClick = onClick)
            .padding(vertical = 5.dp).clip(RoundedCornerShape(12.dp))
            .background(if (selected) Accent else Ink2).padding(horizontal = 12.dp, vertical = 9.dp),
    )
}

@Composable
internal fun DisplayDialog(vm: AlbumViewModel, close: () -> Unit) {
    var density by rememberSaveable { mutableStateOf(vm.density) }
    var sort by rememberSaveable { mutableStateOf(vm.sort) }
    var desc by rememberSaveable { mutableStateOf(vm.descending) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("相册显示", style = SonnyType.sectionTitle) },
        text = {
            LazyColumn(Modifier.fillMaxWidth()) {
                item {
                    Text("网格密度", style = SonnyType.aux, color = TextLo)
                    AlbumChoices {
                        AlbumDensity.entries.forEach { d ->
                            AlbumChoice(d.label, density == d) { density = d }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text("分组与排序", style = SonnyType.aux, color = TextLo)
                }
                items(AlbumSort.entries) { choice ->
                    val label = when (choice) {
                        AlbumSort.NAME, AlbumSort.SIZE -> "拍摄日内按${choice.label}"
                        else -> "按${choice.label}"
                    }
                    Row(Modifier.fillMaxWidth().clickable { sort = choice }.padding(vertical = 12.dp)) {
                        Text(label, style = SonnyType.body, color = if (sort == choice) Accent else TextHi,
                            modifier = Modifier.weight(1f))
                        if (sort == choice) Text("✓", style = SonnyType.body, color = Accent)
                    }
                }
                item {
                    AlbumChoices {
                        AlbumChoice("降序", desc) { desc = true }
                        AlbumChoice("升序", !desc) { desc = false }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { vm.updateDisplay(density, sort, desc); close() }) { Text("应用") } },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}

@Composable
internal fun DateDialog(days: List<AlbumDay>, close: () -> Unit, onDay: (AlbumDay) -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("定位日期", style = SonnyType.sectionTitle) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
                items(days, key = { it.date }) { day ->
                    Row(Modifier.fillMaxWidth().clickable { onDay(day) }.padding(vertical = 14.dp)) {
                        Text(Dates.prettyDay(day.date), color = TextHi, style = SonnyType.body,
                            modifier = Modifier.weight(1f))
                        Text("${day.items.size} 项", color = TextLo, style = SonnyType.aux)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("关闭") } },
    )
}

@Composable
internal fun HistoryDialog(batches: List<ImportBatch>, close: () -> Unit, onOpen: (String) -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("导入批次", style = SonnyType.sectionTitle) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
                items(batches, key = { it.id }) { batch ->
                    Column(Modifier.fillMaxWidth().clickable { onOpen(batch.id) }.padding(vertical = 12.dp)) {
                        Text(Dates.prettyTime(batch.createdAt) + "  ·  ${batch.successCount} 项",
                            color = TextHi, style = SonnyType.bodyStrong)
                        Text(listOf(batch.containerLabel, humanSize(batch.totalBytes),
                            if (batch.failedCount > 0) "${batch.failedCount} 项未完成" else "")
                            .filter { it.isNotEmpty() }.joinToString(" · "),
                            style = SonnyType.meta, color = TextMid, maxLines = 2,
                            overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("关闭") } },
    )
}

@Composable
internal fun GroupDialog(
    library: AlbumLibrary,
    selected: Set<String>,
    active: String?,
    onSelect: (String?) -> Unit,
    onSave: (AlbumLibrary, String?) -> Unit,
    close: () -> Unit,
) {
    var editing by rememberSaveable { mutableStateOf(false) }
    var input by rememberSaveable { mutableStateOf("") }
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    val deleting = removing
    val previous = renaming
    if (deleting != null) {
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("删除分组？", style = SonnyType.sectionTitle) },
            text = { Text("将移除分组「$deleting」，其中的文件仍保留在手机上。") },
            confirmButton = {
                TextButton(onClick = {
                    onSave(library.copy(groups = library.groups - deleting), active?.takeUnless { it == deleting })
                }) { Text("删除分组", color = ErrorRed) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("取消") } },
        )
    } else if (editing) {
        val error = library.nameError(input, previous)
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text(if (previous == null) "新建分组" else "重命名分组", style = SonnyType.sectionTitle) },
            text = {
                Column {
                    OutlinedTextField(
                        value = input, onValueChange = { input = it }, singleLine = true,
                        label = { Text("分组名称") }, isError = input.isNotEmpty() && error != null,
                    )
                    if (input.isNotEmpty() && error != null) Text(error, style = SonnyType.aux, color = ErrorRed)
                    else if (selected.isNotEmpty()) Text("将加入 ${selected.size} 项", style = SonnyType.aux)
                }
            },
            confirmButton = {
                TextButton(enabled = error == null, onClick = {
                    val members = if (previous == null) selected else library.groups[previous].orEmpty()
                    onSave(library.saveGroup(input, members, previous),
                        if (previous != null && active == previous) input.trim() else active)
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("取消") } },
        )
    } else {
        AlertDialog(
            onDismissRequest = close,
            title = { Text(if (selected.isEmpty()) "我的分组" else "整理 ${selected.size} 项",
                style = SonnyType.sectionTitle) },
            text = {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                    if (selected.isEmpty()) {
                        item { TopBarAction("全部分组", if (active == null) Accent else TextMid) { onSelect(null) } }
                    }
                    if (library.groups.isEmpty()) {
                        item { Text("长按照片或视频，选中后即可加入分组。", color = TextMid, style = SonnyType.aux) }
                    }
                    items(library.groups.keys.sorted(), key = { it }) { name ->
                        val keys = library.groups.getValue(name)
                        val allIn = keys.containsAll(selected)
                        fun choose() {
                            if (selected.isEmpty()) onSelect(name)
                            else onSave(library.toggleGroup(name, selected), active)
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).clickable { choose() }.padding(vertical = 10.dp)) {
                                Text(name, color = if (active == name) Accent else TextHi,
                                    style = SonnyType.body, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text("${keys.size} 项", style = SonnyType.meta, color = TextLo)
                            }
                            if (selected.isEmpty()) {
                                TopBarAction("改名") { renaming = name; input = name; editing = true }
                                TopBarAction("删除", ErrorRed) { removing = name }
                            } else {
                                TopBarAction(if (allIn) "移出" else "加入", Accent) { choose() }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { renaming = null; input = ""; editing = true }) { Text("新建分组") }
            },
            dismissButton = { TextButton(onClick = close) { Text("取消") } },
        )
    }
}
