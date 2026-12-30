package com.sonnyapp.monitor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Network
import android.os.SystemClock
import com.sonnyapp.camera.CameraNetwork
import com.sonnyapp.core.dlna.SsdpMessages
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.net.*
import java.util.concurrent.atomic.AtomicReference

private const val SERVICE = "urn:schemas-sony-com:service:ScalarWebAPI:1"
private class MonitorError(message: String) : IOException(message)
private val sessionLock = Mutex()

private fun Network.connection(url: URL, timeout: Int) =
    (openConnection(url, Proxy.NO_PROXY) as HttpURLConnection).apply {
        connectTimeout = minOf(2500, timeout)
        readTimeout = timeout
        useCaches = false
        instanceFollowRedirects = false
        setRequestProperty("Accept-Encoding", "identity")
    }

private fun Network.request(url: URL, timeout: Int, json: String? = null): String {
    val http = connection(url, timeout)
    try {
        if (json != null) {
            val body = json.toByteArray()
            http.requestMethod = "POST"
            http.doOutput = true
            http.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            http.setFixedLengthStreamingMode(body.size)
            http.outputStream.use { it.write(body) }
        }
        if (http.responseCode != 200) throw MonitorError("相机响应 HTTP " + http.responseCode)
        val bytes = ByteArrayOutputStream()
        http.inputStream.use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (bytes.size() + n > 512 * 1024) throw IOException("响应过长")
                bytes.write(buf, 0, n)
            }
        }
        return bytes.toString("UTF-8")
    } finally { http.disconnect() }
}

private suspend fun discover(wifi: CameraNetwork, net: Network): RemoteCamera {
    val visited = mutableSetOf<String>()
    suspend fun lookup(location: String, host: String): RemoteCamera? {
        currentCoroutineContext().ensureActive()
        if (!visited.add(location)) return null
        return try {
            val url = cameraUrl(location, host)
            parseCamera(net.request(url, 1600), url)
        } catch (e: SecurityException) { throw e }
          catch (_: Exception) { null }
    }
    try {
        DatagramSocket().use { socket ->
            net.bindSocket(socket)
            socket.soTimeout = 320
            val payload = SsdpMessages.mSearchBytes(SERVICE, mx = 1)
            val dest = InetAddress.getByName(SsdpMessages.ADDRESS)
            val buf = ByteArray(8192)
            repeat(2) {
                socket.send(DatagramPacket(payload, payload.size, dest, SsdpMessages.PORT))
                val until = SystemClock.elapsedRealtime() + 1100
                while (SystemClock.elapsedRealtime() < until && visited.size < 6) {
                    currentCoroutineContext().ensureActive()
                    val packet = DatagramPacket(buf, buf.size)
                    try { socket.receive(packet) } catch (_: SocketTimeoutException) { continue }
                    val entry = SsdpMessages.parse(String(buf, 0, packet.length, Charsets.UTF_8))
                    if (entry.st.equals(SERVICE, true)) {
                        lookup(entry.location, packet.address.hostAddress.orEmpty())?.let { return it }
                    }
                }
            }
        }
    } catch (_: IOException) { /* Hotspots can suppress multicast. Try the camera gateway. */ }
    val gateway = wifi.gatewayAddress(net)?.hostAddress
    if (gateway != null && wifi.wifiState(net).looksLikeCamera) {
        for (path in listOf("61000/scalarwebapi_dd.xml", "64321/dd.xml")) {
            lookup("http://$gateway:" + path, gateway)?.let { return it }
        }
    }
    throw MonitorError("未找到遥控服务，请确认相机已开启「智能遥控」")
}

private class SonyRemote(private val net: Network, private val camera: RemoteCamera) {
    private var id = 0
    private var ownedMode = false
    private var ownedStream = false
    private var events = false

    var streamSize: String? = null
        private set

    private fun call(method: String, timeout: Int = 3000, size: String? = null): JSONArray {
        val params = JSONArray()
        if (method == "getEvent") params.put(false)
        if (size != null) params.put(size)
        val body = JSONObject().put("method", method).put("params", params)
            .put("id", ++id).put("version", "1.0")
        val response = JSONObject(net.request(camera.endpoint, timeout, body.toString()))
        response.optJSONArray("error")?.let {
            throw MonitorError("$method 未成功（错误 " + it.optInt(0) + "）")
        }
        return response.getJSONArray("result")
    }

    private fun methods(): Set<String> {
        val list = call("getAvailableApiList").getJSONArray(0)
        return (0 until list.length()).map { list.getString(it) }.toSet()
    }

    // startRecMode enters remote shooting mode. It does not start recording.
    suspend fun start(mode: LiveMode): URL {
        var methods = methods()
        if ("startLiveview" !in methods && "startRecMode" in methods) {
            currentCoroutineContext().ensureActive()
            call("startRecMode", 12000)
            ownedMode = true
            for (attempt in 1..12) {
                delay(450)
                methods = methods()
                if ("startLiveview" in methods) {
                    val status = if ("getEvent" in methods) snapshot()["cameraStatus"] else null
                    if (status == null || status.equals("IDLE", true)) break
                }
            }
        }
        if ("startLiveview" !in methods) throw MonitorError("相机当前未开放取景，请检查遥控应用和机身状态")
        currentCoroutineContext().ensureActive()
        events = "getEvent" in methods
        if (mode != LiveMode.DEFAULT && "startLiveviewWithSize" in methods &&
            "getAvailableLiveviewSize" in methods) {
            val requested = try {
                val list = call("getAvailableLiveviewSize", 1800).getJSONArray(1)
                mode.request(List(list.length()) { list.getString(it) })
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                null
            }
            if (requested != null) {
                currentCoroutineContext().ensureActive()
                // A negative reply is safe to retry with the original API. On a timeout the
                // camera may already be streaming, so release it before the normal retry.
                val result = try {
                    call("startLiveviewWithSize", 9000, requested)
                } catch (_: MonitorError) {
                    null
                } catch (e: SocketTimeoutException) {
                    ownedStream = true
                    throw e
                }
                if (result != null) {
                    ownedStream = true
                    streamSize = requested
                    return cameraUrl(result.getString(0), camera.endpoint.host)
                }
            }
        }
        currentCoroutineContext().ensureActive()
        val result = try {
            call("startLiveview", 9000)
        } catch (e: SocketTimeoutException) {
            // The request may already have started a stream even without a reply.
            ownedStream = true
            throw e
        }
        ownedStream = true
        return cameraUrl(result.getString(0), camera.endpoint.host)
    }

    private fun snapshot(): Map<String, String> = runCatching {
        val result = call("getEvent", 1800)
        buildMap<String, String> {
            fun read(event: JSONObject) {
                val type = event.optString("type")
                if (type == "batteryInfo") {
                    // Do not invent a percentage from a bar-count or charging flag.
                    for (key in listOf("remainingPercentage", "batteryPercentage", "remain")) {
                        val value = event.optString(key).trim()
                        if (key == "remain" && !value.endsWith('%')) continue
                        val percent = value.removeSuffix("%").toIntOrNull() ?: continue
                        if (percent in 0..100) {
                            put(type, "电量 $percent%")
                            break
                        }
                    }
                    return
                }
                val key = if (type == "cameraStatus") type else "current" + type.replaceFirstChar { it.uppercase() }
                if (!event.isNull(key)) event.optString(key).takeIf { it.isNotBlank() }?.let { put(type, it.take(30)) }
            }
            for (i in 0 until result.length()) {
                result.optJSONObject(i)?.let(::read)
                val entries = result.optJSONArray(i) ?: continue
                for (j in 0 until entries.length()) entries.optJSONObject(j)?.let(::read)
            }
        }
    }.getOrDefault(emptyMap())

    suspend fun parameters(enabled: StateFlow<Boolean>, mode: LiveMode, onInfo: (Map<String, String>) -> Unit) {
        if (!events) return
        while (currentCoroutineContext().isActive) {
            enabled.first { it }
            delay(if (mode == LiveMode.SMOOTH) 5000L else 2200L)
            if (!enabled.value) continue
            onInfo(snapshot())
        }
    }

    fun stop() {
        if (ownedStream) runCatching { call("stopLiveview", 1400) }
        if (ownedMode) runCatching { call("stopRecMode", 1400) }
    }
}

private fun Network.frames(url: URL, meter: FrameMeter) = flow {
    val http = connection(url, 4500)
    try {
        if (http.responseCode != 200) throw MonitorError("取景流响应 HTTP " + http.responseCode)
        // Let a failed first-frame deadline cancel even a trickle of incomplete
        // bytes which would otherwise keep readFully alive past the socket timeout.
        val owner = currentCoroutineContext().job
        val checked = object : FilterInputStream(http.inputStream) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                owner.ensureActive()
                return super.read(buffer, offset, length)
            }
        }
        checked.buffered(64 * 1024).use { input ->
            val source = LiveFrames(input)
            while (currentCoroutineContext().isActive) {
                val bytes = source.next()
                val now = SystemClock.elapsedRealtime()
                meter.received(now, source.sequence, source.timestampMs, bytes.size)
                emit(TimedFrame(bytes, now, source.sequence, source.timestampMs))
            }
        }
    } finally { http.disconnect() }
}

private class Decoded(val bitmap: Bitmap, val width: Int, val height: Int)

private fun decode(bytes: ByteArray, mode: LiveMode): Decoded? {
    val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
    val sample = mode.sampleSize(size.outWidth, size.outHeight)
    if (sample == 0) return null
    val width = size.outWidth
    val height = size.outHeight
    size.inJustDecodeBounds = false
    size.inSampleSize = sample
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)?.let { Decoded(it, width, height) }
}

internal data class Feed(
    val stage: String = "正在搜索遥控相机",
    val name: String = "",
    val info: Map<String, String> = emptyMap(),
    val frame: Bitmap? = null,
    val width: Int = 0,
    val height: Int = 0,
    val streamSize: String? = null,
    val failed: Boolean = false,
)

/** One owner, including cleanup. Re-entering cannot race a pending stopLiveview. */
internal suspend fun streamSony(
    context: Context, visible: StateFlow<Boolean>, feed: MutableStateFlow<Feed>,
    mode: LiveMode, meter: FrameMeter, telemetry: StateFlow<Boolean>,
    targetFps: StateFlow<Int> = MutableStateFlow(30),
) = withContext(Dispatchers.IO) {
    sessionLock.withLock {
        var failures = 0
        var hadImage = false
        while (isActive) {
            visible.first { it }
            val wifi = CameraNetwork(context) {}
            var remote: SonyRemote? = null
            try {
                feed.value = Feed(if (failures == 0) "正在搜索遥控相机" else "正在重新连接 · $failures/3")
                val net = wifi.adoptSystemWifi() ?: throw MonitorError("请先连接相机的 Wi-Fi 热点")
                val device = discover(wifi, net)
                wifi.releaseMulticastLock()
                feed.value = Feed("正在启动取景", name = com.sonnyapp.device.cameraDisplayName(device.name, ""))
                val session = SonyRemote(net, device)
                remote = session
                val effective = if (failures == 0) mode else LiveMode.DEFAULT
                val url = session.start(effective)
                feed.update { it.copy(streamSize = session.streamSize) }
                coroutineScope {
                    val params = launch { session.parameters(telemetry, mode) { info -> feed.update { it.copy(info = info) } } }
                    val sink = AtomicReference<Channel<TimedFrame<ByteArray>>?>(null)
                    // Only the short-lived decode/display pipeline changes on freeze, resume
                    // or target changes. Keep draining the very same camera connection.
                    val pipeline = launch {
                        combine(visible, targetFps) { foreground, target ->
                            if (foreground) target else 0
                        }.distinctUntilChanged().collectLatest { target ->
                            if (target == 0) return@collectLatest
                            coroutineScope {
                                val input = Channel<TimedFrame<ByteArray>>(Channel.CONFLATED,
                                    onUndeliveredElement = { meter.dropped() })
                                val ready = Channel<TimedFrame<Decoded>>(Channel.CONFLATED,
                                    onUndeliveredElement = { meter.dropped() })
                                sink.set(input)
                                val decoder = launch {
                                    var invalid = 0
                                    for (candidate in input) {
                                        val started = SystemClock.elapsedRealtime()
                                        // Age alone must never starve the decoder. Replace
                                        // stale work only when a newer JPEG is already here.
                                        val newer = if (started - candidate.arrivalMs > FramePacer.STALE_MS) {
                                            input.tryReceive().getOrNull()
                                        } else null
                                        if (newer != null) meter.dropped()
                                        val packet = newer ?: candidate
                                        val frame = decode(packet.value, mode)
                                        ensureActive()
                                        if (frame == null) {
                                            meter.dropped()
                                            if (++invalid >= 8) throw MonitorError("无法解码相机取景画面")
                                            continue
                                        }
                                        invalid = 0
                                        meter.decoded(SystemClock.elapsedRealtime() - started)
                                        ready.trySend(TimedFrame(frame, packet.arrivalMs, packet.sequence, packet.cameraMs))
                                    }
                                }
                                try {
                                    presentFrames(ready, target, SystemClock::elapsedRealtime, meter::dropped) { frame ->
                                        if (visible.value && targetFps.value == target) {
                                            hadImage = true
                                            failures = 0
                                            meter.paced()
                                            feed.update { it.copy(frame = frame.bitmap, stage = "实时取景",
                                                width = frame.width, height = frame.height) }
                                        }
                                    }
                                } finally {
                                    sink.compareAndSet(input, null)
                                    decoder.cancel()
                                    input.cancel()
                                    ready.cancel()
                                }
                            }
                        }
                    }
                    try {
                        net.frames(url, meter).collect { packet ->
                            if (visible.value && targetFps.value != 0) sink.get()?.trySend(packet)
                        }
                    } finally {
                        pipeline.cancel()
                        params.cancel()
                    }
                }
                ensureActive()
                throw IOException("取景流结束")
            } catch (e: Exception) {
                ensureActive()
                val cause = when (e) {
                    is MonitorError -> e.message.orEmpty()
                    is SecurityException -> "请允许 SonnyLink 访问本地网络"
                    is SocketTimeoutException -> "相机响应超时"
                    else -> "取景连接中断"
                }
                failures++
                val retry = (hadImage && failures <= 3 && e !is SecurityException) ||
                    (!hadImage && remote != null && failures == 1 && e is SocketTimeoutException)
                feed.value = Feed(if (retry) "画面中断，正在重连" else cause, failed = !retry)
                if (!retry) break
            } finally {
                remote?.stop()
                wifi.release()
            }
            delay(900L * failures)
        }
    }
}
