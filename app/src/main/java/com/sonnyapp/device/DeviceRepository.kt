package com.sonnyapp.device

import android.content.Context
import android.net.Network
import android.util.Log
import com.sonnyapp.camera.CameraNetwork
import com.sonnyapp.camera.cameraDescriptionUrls
import com.sonnyapp.camera.DlnaClient
import com.sonnyapp.camera.WifiState
import com.sonnyapp.core.dlna.DidlResult
import com.sonnyapp.core.dlna.DlnaItem
import com.sonnyapp.core.dlna.DlnaPaging
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream

/**
 * 连接失败的原因。用户看到的必须是具体的那一种，而不是笼统的「连接失败」：
 * 读不到 SSID、没连 Wi-Fi、局域网权限不足、连了但没发现服务，是四条不同的出路。
 */
sealed class ConnectFailure(val text: String) {
    /** 手机没有连任何 Wi-Fi。 */
    data object NoWifi : ConnectFailure("手机当前没有连接 Wi-Fi。请先在系统设置里连上相机热点。")

    /** 连了 Wi-Fi，但没发现 DLNA 服务（相机可能不在「发送到智能手机」界面）。 */
    data object NoService : ConnectFailure(
        "已连接 Wi-Fi，暂未找到相机。请让相机停留在「发送到智能手机」画面，再试一次。",
    )

    /** 局域网访问被系统拒绝（Android 16/17 的 ACCESS_LOCAL_NETWORK）。 */
    data object NoLocalNetworkPermission : ConnectFailure(
        "系统限制了局域网访问。请在系统设置里允许 SonnyLink 访问本地网络。",
    )

    data class Other(val message: String) : ConnectFailure(message)
}

/**
 * 设备仓库：采用系统已连的相机热点 -> DLNA 发现 -> 浏览 -> 下载字节流。
 *
 * 下载落盘逻辑在 ImportManager（队列化）；这里只保留「会话能力」——
 * 发现、浏览、开流、下载一段字节。
 */
class DeviceRepository(private val context: Context, onLost: () -> Unit) {

    @Volatile private var source: WiredSource? = null
    val wired: Boolean get() = source != null
    val usbId: Int? get() = source?.usbId
    fun readerUri(item: DlnaItem): android.net.Uri? = source?.readerUri(item)
    internal fun attach(source: WiredSource) {
        disconnect()
        this.source = source
        synchronized(log) { log.setLength(0) }
        note(if (usbId == null) "已打开读卡器目录" else "已通过 USB 打开相机")
    }

    private val net = CameraNetwork(context, onLost)
    @Volatile private var client: DlnaClient? = null

    /** 逐行记录，供诊断日志展示。 */
    private val log = StringBuilder()

    private fun note(msg: String) {
        Log.i(TAG, msg)
        synchronized(log) { log.append(msg).append('\n') }
    }

    fun logText(): String = synchronized(log) { log.toString() }

    fun recordIdle(state: WifiState) {
        synchronized(log) {
            if (log.isNotEmpty()) return
            note(if (!state.connected) "未发现已连接的 Wi-Fi，等待连接热点"
                else "未识别为相机热点，尚未发起搜索。点「检测当前 Wi-Fi」可手动检测。")
        }
    }

    val network: Network? get() = net.network
    val isReady: Boolean get() = wired || (net.network != null && client?.isReady == true)
    fun wifiState(): WifiState = net.wifiState()
    val friendlyName: String get() = source?.name ?: client?.friendlyName ?: ""
    val displayName: String get() = source?.name ?: cameraDisplayName(friendlyName, client?.modelName.orEmpty())

    /** 优先用 UPnP 设备标识区分同型号、同网关相机。旧设备缺少 UDN 时回退到名称和主机。 */
    val deviceKey: String
        get() {
            source?.let { return it.key }
            val id = client?.deviceId.orEmpty()
            if (id.isNotBlank()) return java.util.UUID.nameUUIDFromBytes(id.toByteArray()).toString()
            val name = friendlyName
            if (name.isEmpty()) return ""
            val host = try {
                java.net.URI(client?.controlUrl ?: "").host ?: ""
            } catch (e: Exception) {
                ""
            }
            return if (host.isEmpty()) name else "$name@$host"
        }

    /**
     * 用**系统已经连上**的 Wi-Fi（用户在系统设置里连的相机热点）。
     * 不弹系统对话框，也不需要 SSID/密码。
     */
    suspend fun connectViaSystemWifi(auto: Boolean): ConnectFailure? = withContext(Dispatchers.IO) {
        synchronized(log) { log.setLength(0) }
        note("[1/2] 采用系统已连接的 Wi-Fi")
        val n = net.adoptSystemWifi()
        if (n == null) {
            note("      没有可用的 Wi-Fi 连接")
            return@withContext ConnectFailure.NoWifi
        }
        note("      Network = " + n)
        afterNetwork(n, auto)
    }

    /** 连热点 + DLNA 发现。返回错误信息，成功返回 null。 */
    suspend fun connect(ssid: String, passphrase: String?): ConnectFailure? = withContext(Dispatchers.IO) {
        synchronized(log) { log.setLength(0) }
        note("[1/2] 连接相机热点 " + ssid)
        try {
            net.connect(ssid, passphrase)
            net.acquireMulticastLock()
        } catch (e: Exception) {
            note("      失败: " + (e.message ?: ""))
            return@withContext ConnectFailure.Other("连接相机热点失败：" + (e.message ?: e.toString()))
        }
        val n = net.network ?: return@withContext ConnectFailure.Other("相机网络句柄为空")
        afterNetwork(n)
    }

    /**
     * 手动输入设备描述地址直连（跳过 SSDP）。
     *
     * 场景：路由器/热点屏蔽组播导致 SSDP 发不出去，但 HTTP 可达；
     * 也用于无相机环境下用模拟服务器联调。
     */
    suspend fun connectManual(location: String): ConnectFailure? = withContext(Dispatchers.IO) {
        synchronized(log) { log.setLength(0) }
        note("[1/2] 手动直连 " + location)
        val n = net.adoptAnyNetwork()
        if (n == null) {
            return@withContext ConnectFailure.Other(
                "没有找到可用网络。请先连上相机的热点，或确认手机与相机在同一网络。",
            )
        }
        note("[2/2] 抓取设备描述")
        val c = DlnaClient(n, ::note)
        val ok = try {
            c.discoverAtLocation(location)
        } catch (e: Exception) {
            note("      异常: " + (e.message ?: ""))
            false
        }
        if (!ok) {
            if (c.accessDenied) return@withContext ConnectFailure.NoLocalNetworkPermission
            return@withContext ConnectFailure.Other(
                "无法从该地址读取 DLNA 设备描述。\n请检查地址（形如 http://192.168.122.1:64321/dd.xml）。",
            )
        }
        note("      设备 = " + c.friendlyName)
        note("      控制地址 = " + c.controlUrl)
        if (net.network != n) return@withContext ConnectFailure.Other("相机网络已断开")
        client = c
        null
    }

    /** 网络就绪后做 DLNA 发现。返回错误信息，成功返回 null。 */
    private fun afterNetwork(n: Network, auto: Boolean = false): ConnectFailure? {
        note("[2/2] SSDP 发现 DLNA 媒体服务器")
        val c = DlnaClient(n, ::note)
        val ok = try {
            val state = net.wifiState(n)
            note("Wi-Fi $n · IPv4 ${state.localIp} · 网关 ${state.gateway} · 互联网验证 ${state.validated}")
            c.discover() || (net.network == n && cameraDescriptionUrls(
                net.localAddress(n)?.hostAddress, net.gatewayAddress(n), !auto || state.looksLikeCamera,
            ).any { url ->
                note("尝试热点直连 $url")
                c.discoverAtLocation(url)
            })
        } catch (e: Exception) {
            note("      异常: " + (e.message ?: ""))
            false
        } finally {
            net.releaseMulticastLock()
        }
        if (!ok) {
            if (c.accessDenied) return ConnectFailure.NoLocalNetworkPermission
            if (c.remoteControlOnly) return ConnectFailure.Other(
                "相机处于遥控模式。请退出遥控，选择「发送到智能手机 → 在智能手机上选择」。",
            )
            note("未发现相册服务，请确认相机处于发送模式")
            return ConnectFailure.NoService
        }
        note("      设备 = " + c.friendlyName)
        note("      控制地址 = " + c.controlUrl)
        if (net.network != n) return ConnectFailure.Other("相机网络已断开")
        client = c
        return null
    }

    /**
     * 完整读取一个容器，必要时自动翻页。
     *
     * 单页失败时保留已取到的部分并标记 failed —— 上层据此区分
     * 「这个目录读失败」与「这个目录本来就是空的」。
     */
    suspend fun browseAll(
        objectId: String = "0",
        requestCount: Int = DlnaPaging.REQUEST_COUNT,
    ): DidlResult = withContext(Dispatchers.IO) {
        source?.let { s ->
            val result = s.browse(objectId)
            if (result.failed) note("目录读取失败 · " + result.error)
            return@withContext result
        }
        val c = client ?: return@withContext DidlResult(
            failed = true,
            error = "未连接相机",
        )
        var pages = 0
        val r = DlnaPaging.browseAll(requestCount) { start, count ->
            ensureActive()
            pages++
            try {
                c.browse(objectId, start, count)
            } catch (e: Exception) {
                note("Browse " + objectId + " 第 " + pages + " 页失败: " + (e.message ?: ""))
                DidlResult(failed = true, error = e.message ?: e.javaClass.simpleName)
            }
        }
        note(
            "Browse " + objectId + " -> " + r.items.size + " 项 / 共 " + r.totalMatches +
                "（" + pages + " 页）" + (if (r.failed) " [失败]" else ""),
        )
        r
    }

    /** 打开一个资源的字节流（缩略图/预览/下载共用）。调用方负责关闭。 */
    suspend fun openStream(url: String): InputStream? = withContext(Dispatchers.IO) {
        try {
            if (url.startsWith("wired://")) source?.preview(url) else client?.openStream(url)
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 下载到输出流，带进度回调。返回写入字节数；失败返回 -1。
     *
     * [onContentLength] 会拿到服务器声明的 Content-Length（未知为 -1）。
     * 完整性校验以它为准 —— HTTP 帧长度是"这段字节传完了"的直接证据，
     * 而 DLNA 的 <res size> 对转码资源只是估计值。
     */
    suspend fun downloadTo(
        url: String,
        out: OutputStream,
        onProgress: (Long) -> Unit,
        onContentLength: (Long) -> Unit = {},
    ): Long = withContext(Dispatchers.IO) {
        if (url.startsWith("wired://")) return@withContext source?.download(url, out, onProgress, onContentLength) ?: -1L
        val c = client ?: return@withContext -1L
        try {
            var reported = false
            c.download(url, out, checkActive = { ensureActive() }) { done, total ->
                if (!reported && total > 0) {
                    reported = true
                    onContentLength(total)
                }
                onProgress(done)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            note("下载失败: " + e.message)
            -1L
        }
    }

    fun disconnect() {
        source?.close()
        source = null
        client = null
        try { net.release() } catch (e: Exception) { }
    }

    /** 把浏览结果拍平成「(目录 id, 深度)」遍历用的队列，供上层增量扫描。 */
    fun containersOf(r: DidlResult): List<DlnaItem> = r.containers

    companion object {
        private const val TAG = "DeviceRepository"
    }
}
