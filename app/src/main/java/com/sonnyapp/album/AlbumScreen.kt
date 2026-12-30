package com.sonnyapp.album

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sonnyapp.core.importer.ImportBatch
import com.sonnyapp.theme.Accent
import com.sonnyapp.theme.ErrorRed
import com.sonnyapp.theme.Ink0
import com.sonnyapp.theme.Ink1
import com.sonnyapp.theme.SonnyType
import com.sonnyapp.theme.TextHi
import com.sonnyapp.theme.TextLo
import com.sonnyapp.ui.TopBarAction
import com.sonnyapp.ui.photoGap
import com.sonnyapp.ui.photoGutter
import com.sonnyapp.util.Dates
import kotlinx.coroutines.launch

private enum class AlbumPopup { DISPLAY, DATE, GROUP, HISTORY }

@Composable
fun ImportedScreen(
    vm: AlbumViewModel,
    batchId: String? = null,
    onOpenBatch: (String) -> Unit = {},
    onCloseBatch: () -> Unit = {},
    onGotoCamera: () -> Unit = {},
    onOpenImportSheet: () -> Unit = {},
) {
    val batches by vm.batches.collectAsState()
    val batch = batches.firstOrNull { it.id == batchId }
    val holder = rememberSaveableStateHolder()
    if (batchId != null && batch == null) {
        LaunchedEffect(batchId) { onCloseBatch() }
        return
    }
    holder.SaveableStateProvider(batchId ?: "library") {
        AlbumPage(vm, batch, batches, onOpenBatch, onCloseBatch, onGotoCamera, onOpenImportSheet)
    }
}

@Composable
private fun AlbumPage(
    vm: AlbumViewModel,
    batch: ImportBatch?,
    batches: List<ImportBatch>,
    onOpenBatch: (String) -> Unit,
    onCloseBatch: () -> Unit,
    onGotoCamera: () -> Unit,
    onOpenImportSheet: () -> Unit,
) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val grid = rememberLazyGridState()
    val library = vm.library
    val snapshot = vm.snapshot
    val available = remember(snapshot.photos) { snapshot.photos.associateBy { it.key } }
    val source = remember(batch, available) { batch?.localItems(available) ?: snapshot.photos }
    val recent = remember(batches) { batches.firstOrNull { it.records.any { r -> r.ok && r.uri.isNotBlank() } } }
    val cover = remember(recent, available) {
        recent?.records?.firstNotNullOfOrNull { if (it.ok) available[it.uri] else null }
            ?: recent?.records?.firstOrNull { it.ok && it.uri.isNotBlank() }?.asLocalPhoto()
    }
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf(AlbumFilter.ALL) }
    var favorites by rememberSaveable { mutableStateOf(false) }
    var group by rememberSaveable { mutableStateOf<String?>(null) }
    var visibleKey by rememberSaveable { mutableStateOf<String?>(null) }
    var popup by rememberSaveable { mutableStateOf<AlbumPopup?>(null) }
    var menu by remember { mutableStateOf(false) }
    val activeGroup = group?.takeIf { it in library.groups }
    val filtered = query.isNotBlank() || favorites || activeGroup != null || filter != AlbumFilter.ALL
    val scoped = remember(source, library, favorites, activeGroup, query) {
        val search = query.trim()
        source.filter {
            library.matches(it.key, favorites, activeGroup) && it.name.contains(search, ignoreCase = true)
        }
    }
    val days = remember(scoped, filter, vm.sort, vm.descending) {
        albumDays(scoped.filter { it.matches(filter) }, vm.sort, vm.descending)
    }
    val visible = remember(days) { days.flatMap { it.items } }
    val keys = remember(visible) { visible.mapTo(LinkedHashSet()) { it.key } }
    val selected = if (vm.selectionOwner == batch?.id) vm.selected else emptySet()
    val chosen = remember(selected, keys) { selected.intersect(keys) }
    val selecting = chosen.isNotEmpty()
    val selectedFiles = remember(visible, chosen) { if (selecting) visible.filter { it.key in chosen } else emptyList() }
    val bytes = remember(visible, selectedFiles) { (if (selecting) selectedFiles else visible).sumOf { it.size } }
    val showRecent = batch == null && recent != null && !filtered && !searching && !selecting
    val columns = if (LocalConfiguration.current.screenWidthDp >= 540) vm.density.wide else vm.density.narrow
    val allFavorites = selecting && library.favorites.containsAll(chosen)
    val emptyLibrary = source.isEmpty() && batch == null && recent == null && !filtered

    fun select(next: Set<String>) {
        focus.clearFocus()
        vm.selectionOwner = batch?.id
        vm.selected = next
    }
    fun clearFilters() {
        query = ""
        filter = AlbumFilter.ALL
        favorites = false
        group = null
        searching = false
    }
    fun toggleFavorite() {
        vm.updateLibrary(library.toggleFavorites(chosen))
        context.notifyAlbum(if (allFavorites) "已取消收藏" else "已收藏 ${chosen.size} 项")
        select(emptySet())
    }

    // 用户改变筛选条件才回顶部，返回批次或横竖屏切换保留原位置。
    var previous by remember { mutableStateOf(listOf<Any?>(query, filter, favorites, activeGroup, vm.sort, vm.descending)) }
    LaunchedEffect(query, filter, favorites, activeGroup, vm.sort, vm.descending) {
        val next = listOf(query, filter, favorites, activeGroup, vm.sort, vm.descending)
        if (previous != next) grid.scrollToItem(0)
        previous = next
    }
    LaunchedEffect(keys, vm.busy, vm.selectionOwner) {
        if (!vm.busy) {
            if (selected.size != chosen.size || vm.selectionOwner != batch?.id) select(chosen)
            if (visibleKey !in keys) visibleKey = null
        }
    }
    BackHandler(enabled = selecting || searching || filtered || batch != null) {
        when {
            selecting -> select(emptySet())
            searching -> { query = ""; searching = false }
            filtered -> clearFilters()
            else -> onCloseBatch()
        }
    }
    Column(Modifier.fillMaxSize().background(Ink0)) {
        Row(Modifier.fillMaxWidth().padding(start = if (batch != null) 4.dp else 14.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (selecting) TopBarAction("取消") { select(emptySet()) }
            else if (batch != null) TopBarAction("返回", onClick = onCloseBatch)
            Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                Text(when {
                    selecting -> "已选 ${chosen.size} 项"
                    batch != null -> "本次导入"
                    else -> "已导入"
                }, style = if (selecting || batch != null) SonnyType.sectionTitle else SonnyType.pageTitle,
                    color = TextHi, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (selecting) humanSize(bytes) else "${visible.size} 项 · ${humanSize(bytes)}",
                    style = SonnyType.meta, color = TextLo, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (selecting) {
                TopBarAction(if (chosen.size == visible.size) "取消全选" else "全选", Accent) {
                    select(toggleKeys(chosen, keys))
                }
            } else {
                TopBarAction(if (searching) "收起" else "搜索", if (searching) Accent else TextHi) {
                    searching = !searching
                    if (!searching) query = ""
                }
                if (days.isNotEmpty()) TopBarAction("日期") { popup = AlbumPopup.DATE }
                Box {
                    TopBarAction("更多") { menu = true }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        if (visible.isNotEmpty()) DropdownMenuItem(text = { Text("全选当前结果") },
                            onClick = { menu = false; select(keys) })
                        DropdownMenuItem(text = { Text("网格与排序") },
                            onClick = { menu = false; popup = AlbumPopup.DISPLAY })
                        DropdownMenuItem(text = { Text("我的分组") },
                            onClick = { menu = false; popup = AlbumPopup.GROUP })
                        if (batch == null && batches.isNotEmpty()) DropdownMenuItem(text = { Text("导入批次") },
                            onClick = { menu = false; popup = AlbumPopup.HISTORY })
                        DropdownMenuItem(text = { Text("刷新相册") }, onClick = { menu = false; vm.refresh() })
                    }
                }
            }
        }
        if (batch != null && !selecting) {
            Text(Dates.prettyTime(batch.createdAt) + " · " + batch.containerLabel,
                style = SonnyType.meta, color = TextLo, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 14.dp))
            if (batch.failedCount > 0) {
                Text("${batch.failedCount} 项未完成 · 查看导入面板 ›", style = SonnyType.aux,
                    color = ErrorRed, modifier = Modifier.clickable(onClick = onOpenImportSheet).padding(12.dp))
            }
        }
        snapshot.warning?.let { warning ->
            Text("$warning · 重试", style = SonnyType.aux, color = ErrorRed,
                modifier = Modifier.clickable { vm.refresh() }.padding(horizontal = 12.dp, vertical = 8.dp))
        }
        if (!selecting && searching) {
            OutlinedTextField(query, onValueChange = { query = it }, singleLine = true,
                placeholder = { Text("按文件名搜索") },
                trailingIcon = { if (query.isNotEmpty()) TopBarAction("清空") { query = "" } },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp))
        }
        if (!selecting && !emptyLibrary) {
            AlbumChoices {
                AlbumChoice("全部", !filtered) { clearFilters() }
                AlbumChoice("收藏", favorites) { favorites = !favorites }
                AlbumChoice(activeGroup ?: "分组", activeGroup != null) { popup = AlbumPopup.GROUP }
                AlbumFilter.entries.drop(1).forEach { f ->
                    if (f != AlbumFilter.PROXY || filter == f || source.any { it.proxy }) {
                        AlbumChoice(f.label, filter == f) {
                            filter = if (filter == f) AlbumFilter.ALL else f
                        }
                    }
                }
            }
        }
        if (visible.isEmpty() && !showRecent) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                when {
                    vm.busy -> CircularProgressIndicator(Modifier.size(26.dp), color = Accent)
                    filtered -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("没有符合条件的文件", style = SonnyType.body, color = TextHi)
                        TopBarAction("清除筛选", Accent) { clearFilters() }
                    }
                    snapshot.warning != null -> TopBarAction("重新读取", Accent) { vm.refresh() }
                    batch != null -> Text("这一批没有成功保存的文件", style = SonnyType.aux, color = TextLo)
                    else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("还没有导入的照片或视频", style = SonnyType.sectionTitle, color = TextHi)
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = onGotoCamera) { Text("去连接相机", style = SonnyType.body) }
                    }
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns), state = grid, modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(start = photoGutter(), end = photoGutter(), bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(photoGap()),
                verticalArrangement = Arrangement.spacedBy(photoGap()),
            ) {
                if (showRecent) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "recent") {
                        RecentBatchCard(recent, cover) { onOpenBatch(recent.id) }
                    }
                }
                for (day in days) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "day:" + day.date) {
                        val dayKeys = remember(day) { day.items.map { it.key } }
                        Row(Modifier.fillMaxWidth().padding(start = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(Dates.prettyDay(day.date), style = SonnyType.bodyStrong, color = TextHi,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text("${day.items.size} 项", style = SonnyType.meta, color = TextLo)
                            TopBarAction(if (chosen.containsAll(dayKeys)) "取消当日" else "选择当日", Accent) {
                                select(toggleKeys(chosen, dayKeys))
                            }
                        }
                    }
                    items(day.items, key = { it.key }) { photo ->
                        AlbumCell(photo, selecting, photo.key in chosen, photo.key in library.favorites,
                            onClick = {
                                if (selecting) select(toggleKeys(chosen, setOf(photo.key)))
                                else { focus.clearFocus(); visibleKey = photo.key }
                            },
                            onLongClick = { select(toggleKeys(chosen, setOf(photo.key))) })
                    }
                }
            }
        }
        if (selecting) {
            Row(Modifier.fillMaxWidth().background(Ink1).padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.SpaceEvenly) {
                TopBarAction(if (allFavorites) "取消收藏" else "收藏", Accent) { toggleFavorite() }
                TopBarAction("分组", Accent) { popup = AlbumPopup.GROUP }
                TopBarAction("分享", Accent) { context.sharePhotos(selectedFiles) }
            }
        }
    }

    fun close() { popup = null }
    when (popup) {
        AlbumPopup.DATE -> DateDialog(days, ::close) { day ->
            close()
            scope.launch { grid.scrollToItem(day.headerIndex + if (showRecent) 1 else 0) }
        }
        AlbumPopup.DISPLAY -> DisplayDialog(vm, ::close)
        AlbumPopup.HISTORY -> HistoryDialog(batches, ::close) { id -> close(); onOpenBatch(id) }
        AlbumPopup.GROUP -> GroupDialog(library, chosen, activeGroup,
            onSelect = { group = it; close() },
            onSave = { next, name ->
                vm.updateLibrary(next)
                group = name
                select(emptySet())
                context.notifyAlbum("分组已更新")
                close()
            }, close = ::close)
        null -> Unit
    }
    AlbumViewer(vm, visible, visibleKey) { visibleKey = it }
}
