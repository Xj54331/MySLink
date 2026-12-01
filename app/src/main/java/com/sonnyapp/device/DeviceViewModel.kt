package com.sonnyapp.device

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.sonnyapp.SonnyApp
import com.sonnyapp.core.dlna.DlnaItem
import com.sonnyapp.core.importer.ImportBatch
import com.sonnyapp.core.importer.ImportTask
import com.sonnyapp.diag.Diagnostics
import com.sonnyapp.import.EnqueueOutcome
import com.sonnyapp.util.Dates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** 列表筛选模式。默认仅显示原图；RAW 预览图数量过多会影响滚动性能。 */
enum class FilterMode { ORIGINALS_ONLY, ALL }

/**
 * 相机页的可见状态机。UI 只按这个枚举决定显示哪一块，
 * 不再用「connected ? 主界面 : 整页连接引导」这种二选一。
 */
enum class CameraPhase {
    /** 初始 / 待检测。 */
    IDLE,

    /** 正在检查当前 Wi-Fi。 */
    CHECKING,

    /** 已连网络，正在 SSDP 发现相机。 */
    DISCOVERING,

    /** 连了网络但没发现服务 —— 可重试、可看连接帮助。 */
    NO_SERVICE,

    /** 发现成功，正在读卡/已读卡。 */
    CONNECTED,

    /** 曾经连上，现在断开 —— 保留已读网格。 */
    DISCONNECTED,
}

/** 按拍摄日期分的一组。 */
data class DayGroup(val date: String, val label: String, val items: List<DlnaItem>)

/** 扫描进度（读卡是增量的：先出第一批，其余目录继续补）。 */
data class ScanState(
    val reading: Boolean = false,
    val dirsDone: Int = 0,
    val dirsTotal: Int = 0,
    val failedDirs: Int = 0,
    /** 是否全部目录都读成功。空卡判定必须要求它为 true。 */
    val complete: Boolean = true,
)

/** 读失败的目录，供「重试」用。 */
data class DirFailure(val id: String, val label: String)

/**
 * 设备页视图模型：连接相机、浏览卡内照片、缩略图缓存、多选。
 *
 * ## 本轮改造要点
 *
 *  1. **连接不再由「整页切换」驱动**：暴露 [phase]，相机页内部决定显示
 *     连接引导 / 正在发现 / 读卡网格 / 断线提示；「已导入」始终可达。
 *  2. **回到前台自动检测**（[onAppResume]）：从系统 Wi-Fi 设置返回时重新查询
 *     当前网络再决定发现；同一网络短时间内的重复触发被合并，旋转不会重复建会话。
 *  3. **读卡增量发布**：每读完一个目录就把新照片推给界面，别等全部读完；
 *     用目录 ID 防循环，失败目录单独计数并可重试；只有全部成功且确实无媒体
 *     才显示「空卡」。
 *  4. **缩略图缓存带相机身份**：换机 / 换卡后条目 ID 复用也不会串图。
 */
class DeviceViewModel(app: Application) : AndroidViewModel(app) {

    private val sonnyApp = app as SonnyApp
    private val repo = DeviceRepository(app)
    private val prefs = app.getSharedPreferences("sonnyapp", 0)

    /** 导入队列（Application 级，跨页面存活）。 */
    val imports = sonnyApp.imports

    /** 预览加载器（LRG 内存缓存 + 原图磁盘缓存）。 */
    val previewLoader by lazy {
        com.sonnyapp.preview.PreviewLoader(repo, app.cacheDir) { _cameraKey.value }
    }

    // ------------------------------------------------------------ 状态

    private val _phase = MutableStateFlow(CameraPhase.IDLE)
    val phase: StateFlow<CameraPhase> = _phase.asStateFlow()

    private val _status = MutableStateFlow("")
    val status: StateFlow<String> = _status.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private val _allFiles = MutableStateFlow<List<DlnaItem>>(emptyList())
    val allFiles: StateFlow<List<DlnaItem>> = _allFiles.asStateFlow()

    private val _groups = MutableStateFlow<List<DayGroup>>(emptyList())
    val groups: StateFlow<List<DayGroup>> = _groups.asStateFlow()

    private val _filter = MutableStateFlow(FilterMode.ORIGINALS_ONLY)
    val filter: StateFlow<FilterMode> = _filter.asStateFlow()

    private val _selected = MutableStateFlow<Set<String>>(emptySet())
    val selected: StateFlow<Set<String>> = _selected.asStateFlow()

    private val _downloadedIds = MutableStateFlow<Set<String>>(emptySet())
    val downloadedIds: StateFlow<Set<String>> = _downloadedIds.asStateFlow()

    val importProgress: StateFlow<Map<String, ImportTask>> = imports.tasks
        .map { list -> list.associateBy { it.id } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    val batches: StateFlow<List<ImportBatch>> = imports.batches

    private val _wifi = MutableStateFlow(com.sonnyapp.camera.WifiState())
    val wifiState: StateFlow<com.sonnyapp.camera.WifiState> = _wifi.asStateFlow()

    private val _scan = MutableStateFlow(ScanState())
    val scan: StateFlow<ScanState> = _scan.asStateFlow()

    private val _failedDirs = MutableStateFlow<List<DirFailure>>(emptyList())
    val failedDirs: StateFlow<List<DirFailure>> = _failedDirs.asStateFlow()

    /** 相机身份（型号@主机）；空串表示尚未识别。 */
    private val _cameraKey = MutableStateFlow("")
    val cameraKey: StateFlow<String> = _cameraKey.asStateFlow()

    val repository: DeviceRepository get() = repo

    /** 已连接相机的 DLNA 名称（未连接为空串）。 */
    val deviceName: String get() = repo.friendlyName

    private var connectJob: Job? = null
    private var scanJob: Job? = null
    private var connectGen = 0
    private var scanGen = 0

    /** 自动检测冷却：同一网络签名在冷却期内不重复发现。 */
    private var lastAutoKey: String = ""
    private var lastAutoAt: Long = 0L

    init {
        viewModelScope.launch {
            imports.tasks.collect { refreshDownloaded() }
        }
    }

    // ------------------------------------------------------------ 连接

    /**
     * 应用回到前台（含从系统 Wi-Fi 设置返回、屏幕旋转后重新可见）。
     *
     * 先读一次当前 Wi-Fi，再决定是否发现：这样「读不到 SSID」不会封死路径 ——
     * 只要系统连着某个未验证联网的 Wi-Fi，就当作可能是相机热点去试。
     */
    fun onAppResume() {
        viewModelScope.launch {
            val st = withContext(Dispatchers.IO) { repo.wifiState() }
            _wifi.value = st
            if (_connected.value || _busy.value) return@launch
            if (!st.looksLikeCamera) {
                if (_phase.value == CameraPhase.IDLE) _status.value = ""
                return@launch
            }
            // 同一签名 3 秒内只自动试一次，避免每次 resume 都重建会话
            val key = (st.ssid ?: "unknown") + "|" + st.connected
            val now = System.currentTimeMillis()
            if (key == lastAutoKey && now - lastAutoAt < AUTO_COOLDOWN_MS) return@launch
            lastAutoKey = key
            lastAutoAt = now
            connectViaSystemWifi(auto = true)
        }
    }

    /**
     * 采用系统已连的 Wi-Fi 并发现相机。
     *
     * @param auto true = 由回到前台自动触发（失败时不弹额外提示，只更新状态）
     */
    fun connectViaSystemWifi(auto: Boolean = false) {
        if (connectJob?.isActive == true) return
        val gen = ++connectGen
        connectJob = viewModelScope.launch {
            _busy.value = true
            _phase.value = if (auto) CameraPhase.DISCOVERING else CameraPhase.CHECKING
            _status.value = "正在查找相机…"
            val failure = try {
                repo.connectViaSystemWifi()
            } catch (e: Exception) {
                ConnectFailure.Other(e.message ?: "连接出现异常")
            }
            if (gen != connectGen) return@launch
            when (failure) {
                null -> onConnected()
                ConnectFailure.NoWifi -> {
                    _phase.value = CameraPhase.IDLE
                    _status.value = failure.text
                    _busy.value = false
                }
                ConnectFailure.NoService -> {
                    _phase.value = CameraPhase.NO_SERVICE
                    _status.value = failure.text
                    _busy.value = false
                }
                else -> {
                    _phase.value = CameraPhase.IDLE
                    _status.value = failure.text
                    _busy.value = false
                }
            }
            refreshWifiState()
        }
    }

    /**
     * 「使用当前 Wi-Fi 检测」：不依赖 SSID 是否可读，直接在当前网络上尝试发现。
     * 这是「已手动连好热点但 App 读不到 SSID」时唯一可靠的入口。
     */
    fun detectOnCurrentNetwork() {
        _status.value = "正在当前网络上查找相机…"
        connectViaSystemWifi(auto = false)
    }

    /** 手动路径：在 App 里输入 SSID/密码（放在连接帮助里）。 */
    fun connect(ssid: String, pass: String) {
        if (connectJob?.isActive == true) return
        val gen = ++connectGen
        connectJob = viewModelScope.launch {
            _busy.value = true
            _phase.value = CameraPhase.CHECKING
            _status.value = "正在连接 $ssid …"
            prefs.edit().putString("ssid", ssid).putString("pass", pass).apply()
            val failure = repo.connect(ssid, pass.ifEmpty { null })
            if (gen != connectGen) return@launch
            if (failure == null) {
                onConnected()
            } else {
                _phase.value = if (failure is ConnectFailure.NoService) {
                    CameraPhase.NO_SERVICE
                } else {
                    CameraPhase.IDLE
                }
                _status.value = failure.text
                _busy.value = false
            }
        }
    }

    /** 手动路径：按设备描述地址直连（组播不可用时的备用路径）。 */
    fun connectManual(location: String) {
        if (connectJob?.isActive == true || location.isBlank()) return
        val gen = ++connectGen
        connectJob = viewModelScope.launch {
            _busy.value = true
            _phase.value = CameraPhase.CHECKING
            _status.value = "正在连接 $location …"
            val failure = repo.connectManual(location)
            if (gen != connectGen) return@launch
            if (failure == null) {
                onConnected()
            } else {
                _phase.value = CameraPhase.IDLE
                _status.value = failure.text
                _busy.value = false
            }
        }
    }

    private fun onConnected() {
        _connected.value = true
        val key = repo.deviceKey
        if (key.isNotEmpty() && key != _cameraKey.value) {
            // 换机：内存缩略图必须整体作废，否则 B 的条目会显示 A 的照片
            thumbCache.evictAll()
        }
        _cameraKey.value = key
        _phase.value = CameraPhase.CONNECTED
        _status.value = "已连接 " + repo.friendlyName
        imports.attachRepository(repo)
        // 先清忙再调 loadAll（loadAll 开头是「忙就返回」，顺序反了会静默什么都不做）
        _busy.value = false
        loadAll()
    }

    fun disconnect() {
        connectGen++
        scanGen++
        imports.detachRepository()
        viewModelScope.launch {
            repo.disconnect()
            _connected.value = false
            _phase.value = CameraPhase.DISCONNECTED
            _selected.value = emptySet()
            _status.value = "已断开相机 · 已导入的照片仍可查看"
        }
    }

    /** 只刷新 Wi-Fi 状态，不连接。 */
    fun refreshWifiState() {
        viewModelScope.launch {
            _wifi.value = withContext(Dispatchers.IO) { repo.wifiState() }
        }
    }

    private fun idleHint(st: com.sonnyapp.camera.WifiState): String = when {
        !st.connected -> "未连接 Wi-Fi。先在系统设置里连上相机热点。"
        else -> "已连接 Wi-Fi。如果这就是相机热点，点「使用当前 Wi-Fi 检测」。"
    }

    // ------------------------------------------------------------ 读取

    /**
     * 增量读取整张卡：BFS 遍历所有子目录（目录 ID 防循环），每读完一个目录
     * 就把新照片发布出去。失败目录单独计数，不清空已读列表。
     */
    fun loadAll() {
        if (scanJob?.isActive == true) return
        val gen = ++scanGen
        scanJob = viewModelScope.launch {
            _busy.value = true
            _scan.value = ScanState(reading = true)
            _failedDirs.value = emptyList()
            val visited = HashSet<String>()
            val pending = ArrayDeque<Pair<String, Int>>()
            pending.add("0" to 0)
            val all = ArrayList<DlnaItem>()
            val seenIds = HashSet<String>()
            var failed = 0
            var done = 0
            var complete = true
            val failures = ArrayList<DirFailure>()
            try {
                while (pending.isNotEmpty()) {
                    if (gen != scanGen) return@launch
                    val (id, depth) = pending.removeFirst()
                    if (!visited.add(id)) continue
                    val r = repo.browseAll(id)
                    if (gen != scanGen) return@launch
                    done++
                    if (r.failed) {
                        failed++
                        complete = false
                        failures.add(DirFailure(id, id))
                        _failedDirs.value = failures.toList()
                    } else {
                        for (f in r.files) {
                            if (seenIds.add(f.id)) all.add(f)
                        }
                        if (depth < MAX_DEPTH) {
                            for (c in r.containers) {
                                if (c.id !in visited) pending.add(c.id to depth + 1)
                            }
                        }
                    }
                    publish(all)
                    _scan.value = ScanState(
                        reading = true,
                        dirsDone = done,
                        dirsTotal = done + pending.size,
                        failedDirs = failed,
                        complete = false,
                    )
                    _status.value = "正在读取 · 已找到 " + all.size + " 张" +
                        (if (failed > 0) " · $failed 个目录失败" else "")
                }
                _scan.value = ScanState(
                    reading = false,
                    dirsDone = done,
                    dirsTotal = done,
                    failedDirs = failed,
                    complete = complete,
                )
                _status.value = when {
                    all.isEmpty() && complete -> "卡内没有照片"
                    failed > 0 -> "部分照片尚未读取 · 已找到 " + all.size + " 张"
                    else -> "已显示 " + all.size + " 张"
                }
            } catch (e: Exception) {
                _scan.value = ScanState(
                    reading = false, dirsDone = done, dirsTotal = done,
                    failedDirs = failed + 1, complete = false,
                )
                _status.value = "读取失败：" + (e.message ?: "")
            } finally {
                if (gen == scanGen) _busy.value = false
            }
        }
    }

    /** 重试读取失败的全部目录（已读列表保留，不清空）。 */
    fun retryFailedDirs() {
        loadAll()
    }

    /**
     * 只重试一个失败的目录：成功则把它新增的照片合并进列表，不清掉已读内容。
     * 对应交接文档「读取失败保留已读列表，给对应目录重试」。
     */
    fun retryDir(id: String) {
        viewModelScope.launch {
            _scan.value = _scan.value.copy(reading = true)
            val r = repo.browseAll(id)
            if (!r.failed) {
                val merged = _allFiles.value.associateBy { it.id }.toMutableMap()
                for (f in r.files) merged[f.id] = f
                _allFiles.value = merged.values.sortedWith(compareByDescending { it.date })
                regroup()
                _failedDirs.value = _failedDirs.value.filterNot { it.id == id }
                val left = _failedDirs.value.size
                _scan.value = _scan.value.copy(
                    reading = false,
                    failedDirs = left,
                    complete = left == 0,
                )
                _status.value = "已显示 " + _allFiles.value.size + " 张" +
                    (if (left > 0) " · 仍有 $left 个目录未读取" else "")
            } else {
                _scan.value = _scan.value.copy(reading = false)
                _status.value = "这个文件夹仍然读取失败，请确认相机连接"
            }
        }
    }

    private fun publish(all: List<DlnaItem>) {
        val sorted = all.sortedWith(compareByDescending { it.date })
        _allFiles.value = sorted
        regroup()
    }

    fun setFilter(mode: FilterMode) {
        _filter.value = mode
        regroup()
    }

    /** 按筛选条件重建「按拍摄日期分组」的列表。 */
    private fun regroup() {
        val src = when (_filter.value) {
            FilterMode.ORIGINALS_ONLY -> _allFiles.value.filter { it.canDownloadOriginal }
            FilterMode.ALL -> _allFiles.value
        }
        val byDay = LinkedHashMap<String, MutableList<DlnaItem>>()
        for (item in src) {
            val day = Dates.dayKey(item.date)
            byDay.getOrPut(day) { ArrayList() }.add(item)
        }
        _groups.value = byDay.entries
            .sortedByDescending { it.key }
            .map { DayGroup(it.key, Dates.prettyDay(it.key), it.value) }
        refreshDownloaded()
    }

    private fun refreshDownloaded() {
        val idx = imports.downloadedIndex
        _downloadedIds.value = _allFiles.value
            .filter { idx.contains(it.title, indexKeySize(it)) }
            .map { it.id }
            .toSet()
    }

    /** 索引键里的大小：原图用真实大小；RAW 无原图用 -1（与 ImportManager 一致）。 */
    fun indexKeySize(item: DlnaItem): Long =
        if (item.originalSize > 0) item.originalSize else -1L

    // ------------------------------------------------------------ 选择

    fun toggle(id: String) {
        val cur = _selected.value
        _selected.value = if (cur.contains(id)) cur - id else cur + id
    }

    fun selectAll() {
        _selected.value = _groups.value.flatMap { it.items }.map { it.id }.toSet()
    }

    fun clearSelection() {
        _selected.value = emptySet()
    }

    /** 当前选中的条目（提交导入用）。 */
    fun selectedItems(): List<DlnaItem> {
        val ids = _selected.value
        return _groups.value.flatMap { it.items }.filter { ids.contains(it.id) }
    }

    /**
     * 提交选中项导入。返回本轮批次信息；accepted 为 0 表示全部重复。
     */
    fun enqueueSelected(): EnqueueOutcome {
        val out = imports.enqueue(selectedItems())
        if (out.accepted > 0) _selected.value = emptySet()
        return out
    }

    /** 单张导入（预览页用）。 */
    fun enqueueOne(item: DlnaItem): EnqueueOutcome = imports.enqueue(listOf(item))

    // ------------------------------------------------------------ 诊断

    fun buildDiag(): String {
        val w = _wifi.value
        val all = _allFiles.value
        val extras = listOf(
            "状态" to _status.value,
            "阶段" to _phase.value.name,
            "DLNA 设备" to (if (repo.friendlyName.isEmpty()) "(未知)" else repo.friendlyName),
            "相机身份" to _cameraKey.value.ifEmpty { "(未识别)" },
            "Wi-Fi SSID" to (w.ssid ?: if (w.connected) "(系统未提供)" else "(未连接)"),
            "判为相机热点" to if (w.looksLikeCamera) "是" else "否",
            "照片总数" to all.size.toString(),
            "可下原图" to all.count { it.canDownloadOriginal }.toString(),
            "当前显示" to _groups.value.sumOf { it.items.size }.toString(),
            "筛选模式" to _filter.value.name,
            "已导入" to imports.downloadedIndex.size().toString(),
            "批次总数" to imports.batches.value.size.toString(),
            "缩略图缓存" to thumbStats(),
            "保存位置" to (imports.saveTreeUri.value?.let { "自选目录" }
                ?: "系统相册 Pictures/SonnyLink"),
            "下载并发" to imports.concurrency.value.toString(),
        )
        return Diagnostics.build(getApplication(), repo.logText(), extras)
    }

    // ------------------------------------------------------------ 缩略图

    /** 同步查内存缓存。UI 第一帧就用它拿图，避免「先闪灰块再出图」。 */
    fun peekThumb(id: String): Bitmap? = thumbCache.get(thumbKey(id))

    /**
     * 取缩略图。三级缓存：内存 -> 磁盘 -> 网络。
     * 磁盘缓存是关键 —— 相机 Wi-Fi 只有 1~3 MB/s，同一位置重拉要几秒。
     */
    suspend fun loadThumb(item: DlnaItem): Bitmap? {
        val key = thumbKey(item.id)
        thumbCache.get(key)?.let {
            hitsMem++
            return it
        }
        return thumbGate.withPermit {
            thumbCache.get(key)?.let { return@withPermit it }

            val f = thumbFile(item.id)
            if (f.exists() && f.length() > 0) {
                val cached = withContext(Dispatchers.IO) {
                    try {
                        val o = BitmapFactory.Options().apply {
                            inPreferredConfig = Bitmap.Config.RGB_565
                        }
                        BitmapFactory.decodeFile(f.absolutePath, o)
                    } catch (e: Exception) {
                        null
                    }
                }
                if (cached != null) {
                    thumbCache.put(key, cached)
                    hitsDisk++
                    return@withPermit cached
                }
            }

            val url = item.thumbnailUrl ?: item.previewUrl ?: return@withPermit null
            val t0 = System.currentTimeMillis()
            val bmp = withContext(Dispatchers.IO) { decodeThumb(url) }
            lastNetMs = System.currentTimeMillis() - t0
            if (bmp != null) {
                thumbCache.put(key, bmp)
                hitsNet++
                withContext(Dispatchers.IO) {
                    try {
                        java.io.FileOutputStream(f).use {
                            bmp.compress(Bitmap.CompressFormat.JPEG, 82, it)
                        }
                        trimThumbDir()
                    } catch (e: Exception) {
                        // 写缓存失败不影响显示
                    }
                }
            }
            bmp
        }
    }

    /** 缓存键带相机身份：换机后同一 itemId 不会命中别人的图。 */
    private fun thumbKey(id: String): String =
        if (_cameraKey.value.isEmpty()) id else _cameraKey.value + "#" + id

    /** 缩略图缓存文件：用带相机身份的 key 的 hash 当文件名，避免非法字符。 */
    private fun thumbFile(id: String): java.io.File {
        if (!thumbDir.exists()) thumbDir.mkdirs()
        return java.io.File(thumbDir, Integer.toHexString(thumbKey(id).hashCode()) + ".jpg")
    }

    /**
     * 磁盘缓存裁剪到 64MB（按最后修改时间从旧到新淘汰）。
     */
    private fun trimThumbDir(maxBytes: Long = 64L * 1024 * 1024) {
        val files = thumbDir.listFiles() ?: return
        var total = files.sumOf { it.length() }
        if (total <= maxBytes) return
        val byAge = files.sortedBy { it.lastModified() }
        for (f in byAge) {
            if (total <= maxBytes) break
            total -= f.length()
            f.delete()
        }
    }

    /** 缩略图统计，用于诊断「到图慢」还是「渲染慢」。 */
    fun thumbStats(): String {
        val disk = try { thumbDir.list()?.size ?: 0 } catch (e: Exception) { 0 }
        return "缩略图 内存 " + hitsMem + " · 磁盘 " + hitsDisk + " · 网络 " + hitsNet +
            " · 上次网络 " + lastNetMs + "ms · 磁盘已有 " + disk + " 张"
    }

    /**
     * 解码缩略图。必须先探明尺寸、再按 inSampleSize 降采样。
     */
    private suspend fun decodeThumb(url: String): Bitmap? {
        return try {
            val bytes = repo.openStream(url)?.use { it.readBytes() } ?: return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleFor(bounds.outWidth, bounds.outHeight, THUMB_TARGET_PX)
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (e: Exception) {
            null
        }
    }

    /** 取能让两边都不小于 target 的最大 2 的幂。 */
    private fun sampleFor(w: Int, h: Int, target: Int): Int {
        if (w <= 0 || h <= 0) return 1
        var s = 1
        var ww = w
        var hh = h
        while (ww / 2 >= target && hh / 2 >= target) {
            ww /= 2
            hh /= 2
            s *= 2
        }
        return s
    }

    // 缩略图缓存
    private val thumbGate = Semaphore(10)
    private val thumbCache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val thumbDir = java.io.File(app.cacheDir, "thumbs")

    @Volatile private var hitsMem = 0L
    @Volatile private var hitsDisk = 0L
    @Volatile private var hitsNet = 0L
    @Volatile private var lastNetMs = 0L

    val savedSsid: String get() = prefs.getString("ssid", "") ?: ""
    val savedPass: String get() = prefs.getString("pass", "") ?: ""

    /** 前台取原图（预览页用）：边拉边报进度，完成后把文件路径回调给 UI。 */
    fun fetchOriginal(
        item: DlnaItem,
        onProgress: (Long) -> Unit,
        onDone: (String?) -> Unit,
    ) {
        viewModelScope.launch {
            val f = previewLoader.fetchOriginal(item) { onProgress(it) }
            onDone(f?.absolutePath)
        }
    }

    override fun onCleared() {
        repo.disconnect()
        super.onCleared()
    }

    companion object {
        /** 缩略图解码目标边长（像素）。 */
        private const val THUMB_TARGET_PX = 256

        /** 目录递归深度上限，防止相机返回环状结构。 */
        private const val MAX_DEPTH = 4

        /** 自动检测冷却（毫秒）。 */
        private const val AUTO_COOLDOWN_MS = 3_000L

        fun humanSize(bytes: Long): String = when {
            bytes <= 0 -> "?"
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> "${bytes / 1024} KB"
            else -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)
        }
    }
}
