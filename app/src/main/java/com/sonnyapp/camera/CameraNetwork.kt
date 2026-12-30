package com.sonnyapp.camera

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.util.Log
import kotlinx.coroutines.suspendCancellableCoroutine
import java.net.Inet4Address
import java.net.InetAddress
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 相机热点连接。
 *
 * 核心问题：**相机热点没有互联网**。Android 会把默认路由留在蜂窝网络上，
 * 发往 192.168.122.1 的请求会走错出口并超时。
 *
 * 解决办法（Android 官方推荐）：
 *   用 WifiNetworkSpecifier 主动请求这个 Wi-Fi，拿到 Network 句柄，
 *   之后**所有** socket/HTTP 都从这个句柄创建 —— 也就是所谓的"句柄级绑定"。
 *
 * 刻意**不用** bindProcessToNetwork()：它会把宿主 App 的全部 socket 都改道。
 */
/**
 * 当前 Wi-Fi 的状态快照，用于连接页显示与自动判断。
 *
 * @param connected        是否连在某个 Wi-Fi 上
 * @param ssid             SSID；没有权限时为 null（Android 10+ 会抹掉）
 * @param looksLikeCamera  看起来是不是相机热点
 */
data class WifiState(
    val connected: Boolean = false,
    val ssid: String? = null,
    val looksLikeCamera: Boolean = false,
    val gateway: String? = null,
    val localIp: String? = null,
    val validated: Boolean = false,
    val networkId: String? = null,
)

class CameraNetwork(private val context: Context, private val onLost: () -> Unit) {

    private val cm: ConnectivityManager =
        context.getSystemService(ConnectivityManager::class.java)
    private val wifi: WifiManager =
        context.applicationContext.getSystemService(WifiManager::class.java)

    @Volatile private var callback: ConnectivityManager.NetworkCallback? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    @Volatile var network: Network? = null
        private set

    /**
     * 当前连着的 Wi-Fi 的 SSID。读不到返回 null。
     *
     * Android 10 起 SSID 会被抹掉，需要 NEARBY_WIFI_DEVICES（13+）或定位权限。
     * 读不到不影响使用 —— 下面还有「有没有互联网」这条不需要权限的判据。
     */
    private fun currentSsid(n: Network): String? {
        // 1) 走 ConnectivityManager —— 不依赖被限制的 WifiManager.connectionInfo
        try {
            val caps = cm.getNetworkCapabilities(n) ?: return null
            val info = caps.transportInfo as? WifiInfo
            val s = info?.ssid
            if (!s.isNullOrBlank() && s != UNKNOWN_SSID && s != "0x") return s.trim('"')
        } catch (e: Exception) {
            // 继续尝试下一条路
        }
        // 2) 退回 WifiManager
        try {
            val s = wifi.connectionInfo?.ssid
            if (!s.isNullOrBlank() && s != UNKNOWN_SSID && s != "0x") return s.trim('"')
        } catch (e: Exception) {
            // 读不到就算了
        }
        return null
    }

    fun wifiState(n: Network? = findSystemWifi()): WifiState {
        if (n == null) return WifiState()
        val ssid = currentSsid(n)
        val caps = cm.getNetworkCapabilities(n) ?: return WifiState()
        val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val gateway = gatewayAddress(n)?.hostAddress
        val localIp = localAddress(n)?.hostAddress
        val named = ssid?.uppercase().orEmpty().let {
            it.startsWith("DIRECT-") || it.contains("ILCE") || it.contains("SONY")
        }
        return WifiState(
            connected = true, ssid = ssid, validated = validated, gateway = gateway,
            localIp = localIp, networkId = n.toString(),
            looksLikeCamera = named || !validated || cameraSubnet(localIp, gateway),
        )
    }

    /** 双 Wi-Fi 时优先相机网段，忽略继承 Wi-Fi 传输标记的 VPN 虚拟网络。 */
    fun findSystemWifi(): Network? {
        return try {
            cm.allNetworks.mapNotNull { n ->
                val caps = cm.getNetworkCapabilities(n) ?: return@mapNotNull null
                if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@mapNotNull null
                val ssid = (caps.transportInfo as? WifiInfo)?.ssid.orEmpty().trim('"')
                var priority = if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) 0 else 1
                val local = localAddress(n)?.hostAddress
                if (local != null) priority += 2
                if (cameraSubnet(local, gatewayAddress(n)?.hostAddress)) priority += 4
                if (ssid.startsWith("DIRECT-", true) || ssid.contains("ILCE", true)) priority += 8
                n to priority
            }.maxByOrNull { it.second }?.first
        } catch (e: Exception) {
            Log.w(TAG, "枚举网络失败: " + e.message)
            null
        }
    }

    /**
     * 直接采用系统已连的 Wi-Fi，**不弹系统对话框**。
     *
     * 用于「已在系统设置中连好相机热点」这条路径。
     * 拿到的 Network 句柄同样用于所有 socket —— 保持句柄级绑定，
     * 不去动进程的默认网络。
     */
    fun adoptSystemWifi(): Network? {
        val n = findSystemWifi() ?: return null
        if (!observe(n)) return null
        acquireMulticastLock()
        Log.i(TAG, "adopted system wifi: " + n)
        return n
    }

    /**
     * 采用任意可用网络（Wi-Fi 优先，回退到当前活跃网络）。
     *
     * 用于「按地址直连」：这条路径本来就是给非典型网络环境准备的
     * （组播被屏蔽、USB/以太共享、模拟器等），不该硬性要求存在 Wi-Fi。
     * 后续所有请求仍走句柄级绑定。
     */
    fun adoptAnyNetwork(): Network? {
        val n = findSystemWifi()
            ?: try { cm.activeNetwork } catch (e: Exception) { null }
            ?: return null
        if (!observe(n)) return null
        Log.i(TAG, "adopted network (any): " + n)
        return n
    }

    /** 系统已连接的热点也需要监听断线，只处理当前会话采用的 Network。 */
    @Synchronized
    private fun observe(n: Network): Boolean {
        releaseNetwork()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(lost: Network) = handleLost(this, lost)
        }
        callback = cb
        network = n
        return try {
            val request = NetworkRequest.Builder().clearCapabilities().build()
            cm.registerNetworkCallback(request, cb)
            if (cm.getNetworkCapabilities(n) == null) {
                releaseNetwork()
                false
            } else true
        } catch (e: Exception) {
            Log.w(TAG, "监听网络失败: " + e.message)
            releaseNetwork()
            false
        }
    }

    private fun handleLost(owner: ConnectivityManager.NetworkCallback, lost: Network) {
        synchronized(this) {
            if (callback !== owner || network != lost) return
            network = null
        }
        onLost()
    }

    /** 连接相机热点。会弹出系统对话框让用户确认（Android 的既定行为）。 */
    suspend fun connect(ssid: String, passphrase: String?, timeoutMs: Int = 60000): Network =
        suspendCancellableCoroutine { cont ->
            releaseNetwork()
            val specBuilder = WifiNetworkSpecifier.Builder().setSsid(ssid)
            if (!passphrase.isNullOrEmpty()) {
                specBuilder.setWpa2Passphrase(passphrase)
            }
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(specBuilder.build())
                .build()

            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(n: Network) {
                    Log.i(TAG, "camera network available: " + n)
                    synchronized(this@CameraNetwork) {
                        if (callback !== this || !cont.isActive) return
                        network = n
                        cont.resume(n)
                    }
                }

                override fun onUnavailable() {
                    Log.w(TAG, "camera network unavailable (user cancelled?)")
                    if (cont.isActive) {
                        cont.resumeWithException(IllegalStateException("未能连接相机热点（被取消或超时）"))
                    }
                }

                override fun onLost(n: Network) {
                    Log.w(TAG, "camera network lost: " + n)
                    handleLost(this, n)
                }
            }
            callback = cb
            cont.invokeOnCancellation {
                synchronized(this@CameraNetwork) {
                    if (callback === cb) releaseNetwork()
                }
            }
            if (cont.isActive) cm.requestNetwork(request, cb, timeoutMs)
        }

    /** SSDP 组播接收需要拿 MulticastLock，否则 Wi-Fi 固件会丢弃组播包。 */
    fun acquireMulticastLock() {
        if (multicastLock?.isHeld == true) return
        try {
            val lock = wifi.createMulticastLock(MULTICAST_TAG)
            lock.setReferenceCounted(true)
            lock.acquire()
            multicastLock = lock
            Log.i(TAG, "multicast lock acquired")
        } catch (e: Exception) {
            Log.w(TAG, "multicast lock failed: " + e.message)
        }
    }

    fun releaseMulticastLock() {
        try {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        } catch (e: Exception) {
            // ignore
        }
        multicastLock = null
    }

    /** 相机 IP = 这个网络的网关（实测 ILCE-6300 = 192.168.122.1）。 */
    fun gatewayAddress(n: Network): Inet4Address? {
        return try {
            val lp = cm.getLinkProperties(n) ?: return null
            wifiGateway(lp.routes.filter { it.isDefaultRoute }.map { it.gateway })
                ?: wifiGateway(lp.routes.map { it.gateway })
        } catch (e: Exception) {
            null
        }
    }

    /** 本机在这个网络上的 IPv4 地址。 */
    fun localAddress(n: Network): InetAddress? {
        return try {
            val lp = cm.getLinkProperties(n) ?: return null
            lp.linkAddresses.map { it.address }.firstOrNull { it is Inet4Address }
        } catch (e: Exception) {
            null
        }
    }

    fun release() {
        releaseMulticastLock()
        releaseNetwork()
    }

    @Synchronized
    private fun releaseNetwork() {
        network = null
        val cb = callback ?: return
        callback = null
        try {
            cm.unregisterNetworkCallback(cb)
        } catch (e: Exception) {
            // ignore
        }
    }

    private fun intToInet(value: Int): InetAddress = InetAddress.getByAddress(
        byteArrayOf(
            (value and 0xFF).toByte(),
            ((value shr 8) and 0xFF).toByte(),
            ((value shr 16) and 0xFF).toByte(),
            ((value shr 24) and 0xFF).toByte(),
        )
    )

    companion object {
        private const val TAG = "CameraNetwork"
        private const val MULTICAST_TAG = "sonnyapp-ssdp"
        private const val UNKNOWN_SSID = "<unknown ssid>"
    }
}
