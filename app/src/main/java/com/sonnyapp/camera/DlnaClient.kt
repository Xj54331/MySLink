package com.sonnyapp.camera

import android.net.Network
import android.util.Log
import com.sonnyapp.core.dlna.DidlParser
import com.sonnyapp.core.dlna.DidlResult
import com.sonnyapp.core.dlna.SoapMessages
import com.sonnyapp.core.dlna.SsdpMessages
import java.io.InputStream
import java.io.OutputStreamWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL

/**
 * DLNA 客户端（相机在「发送到智能手机」模式下的媒体服务器）。
 *
 * ## 与遥控模式的关系
 *
 * 相机一次只能跑一种模式：
 *   「嵌入式智能遥控」 -> ScalarWebAPI（只有取景/拍照，**没有 avContent**）
 *   「发送到智能手机」 -> **DLNA 媒体服务器**（相册功能靠这个）
 *
 * 因此两个功能互斥，由启动页选择。
 *
 * ## 实机掌握的关键事实（ILCE-6300）
 *
 *  - 设备描述在 **http://192.168.122.1:64321/dd.xml**（端口和遥控模式不同）
 *  - 服务：ContentDirectory:1 / ConnectionManager:1 / DigitalImaging:1
 *  - 目录：PhotoRoot -> Date -> 按日期分的文件夹 -> 文件
 *  - 文件 res 命名：ORG_ 原文件 / LRG_ 大预览 / SM_ 小预览 / TN_ 缩略图
 *  - **RAW(.ARW) 只有转码预览，没有 ORG_** —— 直接请求 ORG_*.ARW 会得到 HTTP 406
 *  - GetProtocolInfo 只声明 image/jpeg —— **视频也拿不到**
 */
class DlnaClient(private val network: Network, private val note: (String) -> Unit) {
    var accessDenied = false
        private set
    var remoteControlOnly = false
        private set

    private fun reportFailure(stage: String, e: Exception) {
        val message = e.message.orEmpty()
        if (e is SecurityException || "EACCES" in message || "EPERM" in message) accessDenied = true
        note("$stage 失败 · ${e.javaClass.simpleName} ${message.take(150)}")
    }

    var controlUrl: String = ""
        private set
    var connectionManagerUrl: String = ""
        private set
    var deviceDescriptionUrl: String = ""
        private set
    var serverHeader: String = ""
        private set
    var friendlyName: String = ""
        private set
    var modelName: String = ""
        private set
    var deviceId: String = ""
        private set

    val isReady: Boolean get() = controlUrl.isNotEmpty()

    // ------------------------------------------------------------ 发现

    /** 重发时换用新套接字，最后一轮为 MX 留足响应时间。 */
    fun discover(): Boolean {
        var replies = 0
        val types = listOf(
            "urn:schemas-upnp-org:device:MediaServer:1",
            "urn:schemas-upnp-org:service:ContentDirectory:1",
            "ssdp:all",
        )
        val group = InetAddress.getByName(SsdpMessages.ADDRESS)
        val buffer = ByteArray(8192)
        for (round in 1..2) {
            val locations = HashSet<String>()
            try {
                DatagramSocket().use { socket ->
                    network.bindSocket(socket)
                    for (type in types) {
                        val bytes = SsdpMessages.mSearchBytes(type, mx = 1)
                        socket.send(DatagramPacket(bytes, bytes.size, group, SsdpMessages.PORT))
                    }
                    val until = android.os.SystemClock.elapsedRealtime() + if (round == 1) 1300L else 2100L
                    while (true) {
                        val remaining = until - android.os.SystemClock.elapsedRealtime()
                        if (remaining <= 0) break
                        socket.soTimeout = remaining.toInt()
                        val packet = DatagramPacket(buffer, buffer.size)
                        try {
                            socket.receive(packet)
                        } catch (_: SocketTimeoutException) {
                            break
                        }
                        replies++
                        val response = SsdpMessages.parse(String(buffer, 0, packet.length, Charsets.US_ASCII))
                        if (response.location.isNotEmpty() && locations.add(response.location) &&
                            connectViaDescription(response.location)) {
                            note("SSDP 第 $round 轮已找到相册服务")
                            serverHeader = response.server
                            return true
                        }
                    }
                }
            } catch (e: Exception) {
                reportFailure("SSDP 第 $round 轮", e)
                if (accessDenied) break
            }
        }
        note("SSDP 共收到 $replies 条应答，未找到相册服务")
        return false
    }

    /**
     * 手动指定设备描述地址直连（跳过 SSDP）。
     *
     * 用于组播被路由器/热点屏蔽的网络环境 —— SSDP 发不出去但 HTTP 通的场景；
     * 也便于无相机环境下用模拟服务器做联调。
     *
     * @param location 形如 http://192.168.122.1:64321/dd.xml
     */
    fun discoverAtLocation(location: String): Boolean {
        val loc = location.trim().trimEnd('/')
        val target = if (loc.contains("://")) loc else "http://$loc"
        return connectViaDescription(target)
    }

    /** 抓取设备描述并定位 ContentDirectory 控制地址。 */
    private fun connectViaDescription(loc: String): Boolean {
        val xml = try {
            httpGetString(loc)
        } catch (e: Exception) {
            reportFailure("读取设备描述", e)
            return false
        }
        deviceDescriptionUrl = loc
        val name = tagOf(xml, "friendlyName")
        friendlyName = name
        modelName = tagOf(xml, "modelName")
        deviceId = tagOf(xml, "UDN")
        connectionManagerUrl = ""

        val types = tagsOf(xml, "serviceType")
        val ctrls = tagsOf(xml, "controlURL")
        for (i in types.indices) {
            val t = types[i]
            val c = if (i < ctrls.size) absolute(loc, ctrls[i]) else ""
            if (c.isEmpty()) continue
            when {
                t.contains("ContentDirectory") -> controlUrl = c
                t.contains("ConnectionManager") -> connectionManagerUrl = c
            }
        }
        if (controlUrl.isNotEmpty()) {
            Log.i(TAG, "DLNA ready")
            return true
        }
        if ("ScalarWebAPI" in xml) remoteControlOnly = true
        note("设备描述未提供 ContentDirectory")
        return false
    }

    // ------------------------------------------------------------ 浏览

    fun browse(objectId: String = "0", startIndex: Int = 0, count: Int = 50): DidlResult {
        if (controlUrl.isEmpty()) return DidlResult(failed = true, error = "相机未连接")
        val soap = SoapMessages.browse(objectId, startIndex, count)
        val body = soapPost(controlUrl, SoapMessages.CONTENT_DIRECTORY, "Browse", soap)
            ?: return DidlResult(failed = true, error = "相机未返回目录数据")
        return DidlParser.parseSoap(body)
    }

    /** 服务器自报支持的格式（判断能不能拿 RAW/视频的依据）。 */
    fun readProtocolInfo(): List<String> {
        if (connectionManagerUrl.isEmpty()) return emptyList()
        val soap = SoapMessages.getProtocolInfo()
        val body = soapPost(
            connectionManagerUrl,
            SoapMessages.CONNECTION_MANAGER,
            "GetProtocolInfo",
            soap,
        ) ?: return emptyList()
        val src = Regex("<Source>([\\s\\S]*?)</Source>").find(body)?.groupValues?.get(1) ?: return emptyList()
        return DidlParser.unescape(src).split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }

    // ------------------------------------------------------ 下载 / 缩略图

    /** 打开一个资源的字节流。调用方负责关闭。 */
    fun openStream(url: String): InputStream? {
        val conn = network.openConnection(URL(url)) as HttpURLConnection
        return try {
            conn.connectTimeout = 8000
            conn.readTimeout = 20000
            conn.requestMethod = "GET"
            val code = conn.responseCode
            if (code !in 200..299) {
                Log.w(TAG, "下载失败 HTTP $code")
                conn.disconnect()
                return null
            }
            conn.inputStream
        } catch (e: Exception) {
            conn.disconnect()
            Log.w(TAG, "下载异常: " + e.javaClass.simpleName)
            null
        }
    }

    /** 每次读取检查取消，进度最多每 200ms 发布一次，结束时补齐最后一帧。 */
    fun download(
        url: String,
        out: java.io.OutputStream,
        checkActive: () -> Unit,
        onProgress: (Long, Long) -> Unit,
    ): Long {
        return try {
            RangeDownload(
                open = { network.openConnection(URL(url)) as HttpURLConnection },
                clock = { android.os.SystemClock.elapsedRealtime() },
                note = note,
            ).copy(out, checkActive, onProgress)
        } catch (e: java.io.IOException) {
            // The repository logs the exception message. Do not leak a temporary media URL.
            if ("://" in e.message.orEmpty()) throw java.io.IOException("网络传输异常 · ${e.javaClass.simpleName}", e)
            throw e
        }
    }

    // ------------------------------------------------------------ 内部

    private fun soapPost(
        url: String,
        serviceType: String,
        action: String,
        soap: String,
    ): String? {
        val conn = network.openConnection(URL(url)) as HttpURLConnection
        return try {
            conn.connectTimeout = 6000
            conn.readTimeout = 20000
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
            conn.setRequestProperty("SOAPAction", SoapMessages.soapAction(serviceType, action))
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(soap) }
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.errorStream?.close()
                throw java.io.IOException("HTTP $code")
            }
            conn.inputStream.bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            Log.w(TAG, action + " 失败: " + (e.message ?: ""))
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun httpGetString(url: String): String {
        val conn = network.openConnection(URL(url)) as HttpURLConnection
        conn.connectTimeout = 2000
        conn.readTimeout = 3500
        conn.requestMethod = "GET"
        return try {
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            try { conn.disconnect() } catch (e: Exception) { }
        }
    }

    private fun tagsOf(xml: String, tag: String): List<String> =
        Regex("<" + tag + "[^>]*>([^<]*)</" + tag + ">")
            .findAll(xml).map { it.groupValues[1].trim() }.toList()

    private fun tagOf(xml: String, tag: String): String = tagsOf(xml, tag).firstOrNull() ?: ""

    private fun absolute(base: String, path: String): String {
        if (path.startsWith("http://") || path.startsWith("https://")) return path
        return try {
            val b = URL(base)
            val port = if (b.port > 0) ":" + b.port else ""
            val p = if (path.startsWith("/")) path else "/" + path
            b.protocol + "://" + b.host + port + p
        } catch (e: Exception) {
            path
        }
    }

    companion object {
        private const val TAG = "DlnaClient"
    }
}
