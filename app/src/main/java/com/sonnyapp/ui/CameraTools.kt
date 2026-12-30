package com.sonnyapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.sonnyapp.device.DayGroup
import com.sonnyapp.device.DeviceViewModel
import com.sonnyapp.device.FilterMode
import com.sonnyapp.theme.*
import kotlinx.coroutines.launch

@Composable
internal fun CameraTools(
    vm: DeviceViewModel, groups: List<DayGroup>, grid: LazyGridState, columns: Int,
    setColumns: (Int) -> Unit, onResumeBatch: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val mode by vm.filter.collectAsState()
    val query by vm.search.collectAsState()
    val pending by vm.pending.collectAsState()
    val busy by vm.busy.collectAsState()
    val tasks by vm.imports.tasks.collectAsState()
    var searching by remember { mutableStateOf(query.isNotBlank()) }
    var filters by remember { mutableStateOf(false) }
    var dates by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    val count = remember(groups) { groups.sumOf { it.items.size } }
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box {
            Text(mode.label + " ▾", style = SonnyType.bodyStrong, color = Accent,
                modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(AccentSoft)
                    .clickable { filters = true }.padding(horizontal = 12.dp, vertical = 8.dp))
            DropdownMenu(filters, { filters = false }) {
                FilterMode.entries.forEach { filter ->
                    DropdownMenuItem(
                        text = { Text(filter.label, color = if (filter == mode) Accent else TextHi) },
                        onClick = {
                            filters = false
                            vm.setFilter(filter)
                            scope.launch { grid.scrollToItem(0) }
                        },
                    )
                }
            }
        }
        Text("  $count 项", style = SonnyType.meta, color = TextLo, modifier = Modifier.weight(1f))
        TopBarAction(if (searching) "收起" else "搜索", color = if (query.isBlank()) TextMid else Accent) {
            searching = !searching
            if (!searching) vm.search("")
        }
        if (groups.isNotEmpty()) TopBarAction("日期") { dates = true }
        Box {
            TopBarAction("更多") { more = true }
            DropdownMenu(more, { more = false }) {
                for (n in 2..5) DropdownMenuItem(
                    text = { Text("${n} 列" + if (columns == n) "  ✓" else "") },
                    onClick = { setColumns(n); more = false },
                )
                HorizontalDivider()
                DropdownMenuItem(text = { Text("刷新列表") }, enabled = !busy,
                    onClick = { more = false; vm.loadAll() })
                DropdownMenuItem(text = { Text("切换连接方式") }, enabled = tasks.none { !it.isFinished },
                    onClick = { more = false; vm.disconnect() })
            }
        }
    }
    if (searching) {
        OutlinedTextField(value = query, onValueChange = {
            vm.search(it)
            scope.launch { grid.scrollToItem(0) }
        }, singleLine = true, placeholder = { Text("按文件名或日期搜索") },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            shape = RoundedCornerShape(14.dp),
            trailingIcon = { if (query.isNotEmpty()) TextButton(onClick = { vm.search("") }) { Text("清空") } })
    }
    if (pending.isNotEmpty() && tasks.none { !it.isFinished }) {
        Row(Modifier.fillMaxWidth().background(AccentSoft).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("上次有 ${pending.size} 项未完成", color = TextHi, style = SonnyType.aux, modifier = Modifier.weight(1f))
            TextButton(onClick = { vm.resolvePending(false) }) { Text("忽略") }
            TextButton(onClick = { if (vm.resolvePending(true) > 0) onResumeBatch() }) { Text("继续导入") }
        }
    }
    if (dates) {
        AlertDialog(onDismissRequest = { dates = false }, title = { Text("跳到日期") },
            text = {
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    itemsIndexed(groups) { index, day ->
                        Row(Modifier.fillMaxWidth().clickable {
                            dates = false
                            val offset = groups.take(index).sumOf { it.items.size + 1 }
                            scope.launch { grid.scrollToItem(offset) }
                        }.padding(vertical = 15.dp)) {
                            Text(day.date.ifBlank { "未知日期" }, Modifier.weight(1f))
                            Text("${day.items.size} 项", color = TextLo)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { dates = false }) { Text("关闭") } })
    }
}
