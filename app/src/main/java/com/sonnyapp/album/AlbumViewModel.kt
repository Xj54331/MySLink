package com.sonnyapp.album

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.sonnyapp.SonnyApp
import com.sonnyapp.core.importer.ImportBatch
import com.sonnyapp.util.Dates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 相册里按拍摄日期分的一组。 */
data class AlbumDay(val date: String, val label: String, val items: List<AlbumRepository.LocalPhoto>)

/**
 * 相册视图模型：查询 / 分组 / 批次结果 / 删除 / 分享。
 *
 * 删除语义按交接文档改过：
 *  - 有系统回收站（API 30+）时走 [AlbumRepository.trashRequest]，
 *    **收到系统确认成功后才**移除列表项与去重记录；取消则全部保留。
 *  - 没有回收站的版本走显式「永久删除」，调用方必须先单独确认。
 */
class AlbumViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = AlbumRepository(app)
    private val imports = (app as SonnyApp).imports

    private val _photos = MutableStateFlow<List<AlbumRepository.LocalPhoto>>(emptyList())
    val photos: StateFlow<List<AlbumRepository.LocalPhoto>> = _photos.asStateFlow()

    private val _days = MutableStateFlow<List<AlbumDay>>(emptyList())
    val days: StateFlow<List<AlbumDay>> = _days.asStateFlow()

    private val _totalSize = MutableStateFlow(0L)
    val totalSize: StateFlow<Long> = _totalSize.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /** 批次历史（含最近一次导入）。 */
    val batches: StateFlow<List<ImportBatch>> = imports.batches

    /**
     * 导入时记录的拍摄时间（URO -> epoch 毫秒）。
     *
     * 为什么不用 MediaStore 的 DATE_TAKEN：部分 ROM 的 MediaProvider 会忽略
     * 对 datetaken 的写入（实测 API 30 模拟器连 shell 都改不动），
     * 那样刚导入的旧照片会被归到"今天"。批次历史里的时间是相机 dc:date，
     * 是同一份权威信息，按 URI 对上即可。
     */
    private var takenByUri: Map<String, Long> = emptyMap()

    init {
        refresh()
        imports.refreshBatches()
        // MediaStore 变化推送（导入完成即时反映）
        viewModelScope.launch {
            repo.observe().collect { refresh() }
        }
        // 批次历史更新时重算分组（拍摄时间以导入记录为准）
        viewModelScope.launch {
            imports.batches.collect { list ->
                takenByUri = list.flatMap { it.records }
                    .filter { it.ok && it.takenAt > 0 }
                    .associate { it.uri to it.takenAt }
                _days.value = groupByDay(_photos.value)
            }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            _busy.value = _photos.value.isEmpty()
            val list = withContext(Dispatchers.IO) { repo.query() }
            _photos.value = list
            _totalSize.value = list.sumOf { it.size }
            _days.value = groupByDay(list)
            _busy.value = false
        }
    }

    /** 最近一次有结果的导入批次。 */
    fun recentBatch(): ImportBatch? =
        batches.value.firstOrNull { batch -> batch.records.any { it.ok } }

    fun batch(id: String): ImportBatch? = batches.value.firstOrNull { it.id == id }

    /**
     * 请求移入回收站。返回系统确认流；API 29 或请求失败返回 null
     * （调用方改为「永久删除」并单独确认）。
     */
    fun trashRequest(photo: AlbumRepository.LocalPhoto): PendingIntent? = repo.trashRequest(photo)

    /** 删除结果：走回收站 / 因系统未生效而直接删除 / 失败。 */
    enum class TrashOutcome { TRASHED, DELETED, FAILED }

    /**
     * 系统回收站确认成功后调用。
     *
     * 先核实条目是否真的离开了媒体库：确认框返回 OK 不等于系统真的搬走了文件
     * （部分 ROM 会返回 OK 却不生效）。没生效时才回退到直接删除 ——
     * 用户刚刚在系统框里点过「允许」，这里不能再假装成功。
     */
    fun onTrashConfirmed(photo: AlbumRepository.LocalPhoto): TrashOutcome {
        if (repo.exists(photo.uri)) {
            val ok = repo.delete(photo)
            if (!ok) return TrashOutcome.FAILED
            onPhotoRemoved(photo)
            return TrashOutcome.DELETED
        }
        onPhotoRemoved(photo)
        return TrashOutcome.TRASHED
    }

    /** 永久删除（仅用于没有回收站的系统，调用方已做二次确认）。 */
    fun deletePermanently(photo: AlbumRepository.LocalPhoto): Boolean {
        val ok = repo.delete(photo)
        if (ok) onPhotoRemoved(photo)
        return ok
    }

    private fun onPhotoRemoved(photo: AlbumRepository.LocalPhoto) {
        imports.downloadedIndex.remove(photo.name, photo.size)
        if (photo.isPreview) {
            // RAW 预览：索引键是 (原始标题, -1)，按文件名前缀回收
            val base = photo.name.substringBefore("_预览")
            for (key in imports.downloadedIndex.all()) {
                val title = key.substringBeforeLast('¦')
                if (title.substringBeforeLast('.') == base) {
                    val size = key.substringAfterLast('¦').toLongOrNull() ?: continue
                    imports.downloadedIndex.remove(title, size)
                }
            }
        }
        imports.history.removeByUri(photo.uri.toString())
        imports.refreshBatches()
        _photos.value = _photos.value.filterNot { it.id == photo.id }
        _days.value = groupByDay(_photos.value)
        _totalSize.value = _photos.value.sumOf { it.size }
    }

    /** 分享：构造 ACTION_SEND 多选/单张 Intent。 */
    fun shareIntent(uris: List<Uri>): Intent? {
        if (uris.isEmpty()) return null
        return if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, uris.first())
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "image/jpeg"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    private fun groupByDay(list: List<AlbumRepository.LocalPhoto>): List<AlbumDay> {
        val byDay = LinkedHashMap<String, MutableList<AlbumRepository.LocalPhoto>>()
        for (p in list) {
            val taken = takenByUri[p.uri.toString()] ?: p.dateMillis
            val day = Dates.dayKey(taken)
            byDay.getOrPut(day) { ArrayList() }.add(p)
        }
        return byDay.entries
            .sortedByDescending { it.key }
            .map { AlbumDay(it.key, Dates.prettyDay(it.key), it.value) }
    }
}
