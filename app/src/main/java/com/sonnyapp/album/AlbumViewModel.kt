package com.sonnyapp.album

import android.app.Application
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.sonnyapp.SonnyApp
import com.sonnyapp.core.importer.ImportBatch
import com.sonnyapp.core.importer.ImportHistory
import com.sonnyapp.util.Dates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** LazyVerticalGrid 用条目索引定位，日期标题各占一项，列数变化不影响索引。 */
internal data class AlbumDay(val date: String, val items: List<LocalPhoto>, val headerIndex: Int)

internal fun albumDays(photos: List<LocalPhoto>, sort: AlbumSort, descending: Boolean): List<AlbumDay> {
    val order = when (sort) {
        AlbumSort.TAKEN -> compareBy<LocalPhoto> { it.dateMillis }
        AlbumSort.SAVED -> compareBy<LocalPhoto> { it.importedAt }
        AlbumSort.NAME -> compareBy(String.CASE_INSENSITIVE_ORDER) { photo: LocalPhoto -> photo.name }
        AlbumSort.SIZE -> compareBy<LocalPhoto> { it.size }
    }.thenBy { it.key }
    val groups = photos.groupBy { Dates.dayKey(if (sort == AlbumSort.SAVED) it.importedAt else it.dateMillis) }
    val dates = if (descending || sort == AlbumSort.NAME || sort == AlbumSort.SIZE) {
        groups.keys.sortedDescending()
    } else groups.keys.sorted()
    var header = 0
    return dates.map { date ->
        val items = groups.getValue(date).sortedWith(if (descending) order.reversed() else order)
        AlbumDay(date, items, header).also { header += 1 + items.size }
    }
}

class AlbumViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = AlbumRepository(app)
    private val imports = (app as SonnyApp).imports
    val batches: StateFlow<List<ImportBatch>> = imports.batches

    internal var snapshot by mutableStateOf(AlbumSnapshot())
        private set
    internal var busy by mutableStateOf(true)
        private set
    internal var pendingTrash by mutableStateOf<LocalPhoto?>(null)
    internal var pendingPermanent by mutableStateOf<LocalPhoto?>(null)
    // 大批量选择不写入 Bundle，横竖屏切换由 ViewModel 保持。
    internal var selected by mutableStateOf(emptySet<String>())
    internal var selectionOwner by mutableStateOf<String?>(null)

    private val prefs = app.getSharedPreferences("local_album", Context.MODE_PRIVATE)
    internal var library by mutableStateOf(AlbumLibrary.read(prefs.all))
        private set
    internal var density by mutableStateOf(
        AlbumDensity.entries.firstOrNull { it.name == prefs.getString("density", null) } ?: AlbumDensity.NORMAL,
    )
        private set
    internal var sort by mutableStateOf(
        AlbumSort.entries.firstOrNull { it.name == prefs.getString("sort", null) } ?: AlbumSort.TAKEN,
    )
        private set
    internal var descending by mutableStateOf(prefs.getBoolean("descending", true))
        private set

    // 批量导入会同时触发 MediaStore 和批次通知。串行查询并合并积压信号，保留最后一次刷新。
    private val refreshes = Channel<Unit>(Channel.CONFLATED)

    init {
        imports.refreshBatches()
        viewModelScope.launch { repo.observe().collect { refresh() } }
        viewModelScope.launch { batches.collect { refresh() } }
        viewModelScope.launch {
            for (signal in refreshes) {
                busy = true
                snapshot = withContext(Dispatchers.IO) { repo.query(batches.value) }
                busy = false
                delay(350)
            }
        }
    }

    fun refresh() { refreshes.trySend(Unit) }

    internal fun updateLibrary(next: AlbumLibrary) {
        val edit = prefs.edit()
        next.writeChanges(library) { name, keys ->
            if (keys == null) edit.remove(name) else edit.putStringSet(name, keys)
        }
        edit.apply()
        library = next
    }

    internal fun updateDisplay(grid: AlbumDensity, order: AlbumSort, desc: Boolean) {
        density = grid
        sort = order
        descending = desc
        prefs.edit().putString("density", grid.name).putString("sort", order.name)
            .putBoolean("descending", desc).apply()
    }

    internal fun trashRequest(photo: LocalPhoto) = repo.trashRequest(photo)

    /** 在系统确认成功或用户单独确认永久删除后更新索引。 */
    internal fun finishDeletion(photo: LocalPhoto, permanent: Boolean, result: (Boolean) -> Unit) {
        viewModelScope.launch {
            val removed = withContext(Dispatchers.IO) {
                val ok = if (permanent) repo.delete(photo) else repo.isTrashed(photo)
                if (ok) {
                    val original = batches.value.asSequence().flatMap { it.records.asSequence() }
                        .firstOrNull { it.ok && it.uri == photo.key }?.sourceKey
                        ?: ImportHistory.sourceKey(photo.name, photo.size)
                    imports.history.removeByUri(photo.key)
                    // 预览图/重名副本与相机原文件可能不同名，只回收确切的来源键。
                    if (!imports.history.wasImported(original)) {
                        original.substringAfterLast('|').toLongOrNull()?.let { bytes ->
                            imports.downloadedIndex.remove(original.substringBeforeLast('|'), bytes)
                        }
                    }
                    imports.refreshBatches()
                }
                ok
            }
            if (removed) {
                updateLibrary(library.removeFile(photo.key))
                snapshot = snapshot.copy(photos = snapshot.photos.filterNot { it.key == photo.key })
                refresh()
            }
            result(removed)
        }
    }
}

internal fun shareIntent(photos: List<LocalPhoto>): Intent {
    require(photos.isNotEmpty())
    val uris = photos.mapTo(ArrayList()) { it.uri }
    require(uris.all { it.scheme == "content" })
    val multiple = uris.size > 1
    return Intent(if (multiple) Intent.ACTION_SEND_MULTIPLE else Intent.ACTION_SEND).apply {
        type = shareMime(photos.map { it.mime })
        if (multiple) putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        else putExtra(Intent.EXTRA_STREAM, uris.first())
        clipData = ClipData.newRawUri("SonnyLink", uris.first()).apply {
            for (i in 1 until uris.size) addItem(ClipData.Item(uris[i]))
        }
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
