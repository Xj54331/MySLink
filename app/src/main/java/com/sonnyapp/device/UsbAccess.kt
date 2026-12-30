package com.sonnyapp.device

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import java.util.UUID

internal class UsbAccess(private val context: Context, onDetach: (Int) -> Unit) {
    private val manager = context.getSystemService(UsbManager::class.java)
    private val detached = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(context: Context, intent: Intent) {
            val device = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE) ?: return
            if (intent.action == UsbManager.ACTION_USB_DEVICE_DETACHED &&
                manager.deviceList.values.none { it.deviceId == device.deviceId }) onDetach(device.deviceId)
        }
    }
    init {
        ContextCompat.registerReceiver(context, detached, IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED),
            ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun release() = context.unregisterReceiver(detached)

    suspend fun open(): CameraUsbSource {
        val candidates = manager?.deviceList?.values.orEmpty().filter { device ->
            (0 until device.interfaceCount).any {
                val face = device.getInterface(it)
                face.interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE ||
                    face.name?.contains("MTP", true) == true
            }
        }
        val device = candidates.singleOrNull() ?: error(if (candidates.isEmpty())
            "未检测到 USB 相机。请用数据线连接，打开 OTG，将相机 USB 连接设为 MTP。大容量存储模式请选「读卡器」。"
            else "发现多台 USB 相机，请只保留要读取的设备")
        if (!manager.hasPermission(device)) {
            val allowed = withTimeoutOrNull(90_000L) { ask(device) }
            check(allowed == true && manager.hasPermission(device)) { "没有获得 USB 授权，请重新连接并允许访问" }
        }
        return CameraUsbSource.open(context, device)
    }

    private suspend fun ask(device: UsbDevice) = suspendCancellableCoroutine { continuation ->
        val action = context.packageName + ".USB." + UUID.randomUUID()
        val intent = PendingIntent.getBroadcast(context, device.deviceId, Intent(action).setPackage(context.packageName),
            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE)
        // Trust only UsbManager.hasPermission, never extras sent to the broadcast.
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, result: Intent) {
                if (result.action != action) return
                runCatching { context.unregisterReceiver(this) }
                if (continuation.isActive) continuation.resume(manager.hasPermission(device))
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        continuation.invokeOnCancellation {
            runCatching { context.unregisterReceiver(receiver) }
            intent.cancel()
        }
        try {
            manager.requestPermission(device, intent)
        } catch (e: Exception) {
            runCatching { context.unregisterReceiver(receiver) }
            intent.cancel()
            throw e
        }
    }
}
