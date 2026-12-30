package com.sonnyapp.import

import android.app.PendingIntent
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.sonnyapp.SonnyApp
import com.sonnyapp.core.importer.RateSampler
import com.sonnyapp.core.importer.transferProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.combine

/**
 * 导入前台服务：批量下载期间保活 + 系统通知进度。
 *
 * 为什么必须有：几十张原图在弱网下要几分钟，普通进程随时可能因息屏/后台被杀 ——
 * 一旦被杀，正在写的半成品只能靠 IS_PENDING 清理兜底，用户看到的是「下到 80% 消失了」。
 *
 * 服务本身很薄：ImportManager 才是队列本体（Application 级），
 * 这里只观察 tasks 快照刷通知，队列空闲后自动 stopSelf。
 * 类型 mediaProcessing（API 34+ 要求声明具体类型）。
 */
class ImportService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var collectJob: kotlinx.coroutines.Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground()

        val manager = (application as SonnyApp).imports
        when (intent?.action) {
            PAUSE -> manager.setPaused(true)
            RESUME -> manager.setPaused(false)
        }
        // 每次 startForegroundService 都会走到这里：先撤掉上一个收集器，
        // 否则多次提交会叠加多个 collect 循环，通知被重复刷、协程泄漏。
        collectJob?.cancel()
        collectJob = scope.launch {
            val sampler = RateSampler(now = android.os.SystemClock::elapsedRealtime)
            combine(manager.tasks, manager.paused) { tasks, paused -> tasks to paused }.collect { (tasks, paused) ->
                if (tasks.isEmpty()) {
                    stopSelf()
                    return@collect
                }
                val summary = tasks.transferProgress()
                val rate = sampler.update(summary.bytes)
                if (tasks.all { it.isFinished }) {
                    val label = manager.latestBatch()?.containerLabel
                    val text = "完成 ${summary.saved}" +
                        (if (summary.failed > 0) " · 未完成 ${summary.failed}" else "") +
                        (if (summary.saved > 0 && label != null) " · 保存在 $label" else "")
                    notify(buildNotification(text, 100, 100, silent = true))
                    stopSelf(startId)
                } else {
                    val text = (if (paused) "队列暂停 " else "正在导入 ") + "${summary.saved}/${summary.count}" +
                        (if (summary.failed > 0) " · 失败 ${summary.failed}" else "") +
                        (if (rate > 0) " · ${RateSampler.humanRate(rate)}" else "")
                    val max = if (summary.total == null) 0 else 100
                    notify(buildNotification(text, (summary.fraction * 100).toInt(), max, silent = false, paused = paused))
                }
            }
        }
        return START_REDELIVER_INTENT
    }

    private fun startAsForeground() {
        ensureChannel()
        val id = NOTIFICATION_ID
        // dataSync：全版本可用的下载类前台服务类型（API 29+）。
        // 注意 androidx.core 的 ServiceCompat 不含 FGS 类型常量，
        // 直接用 framework 的 ServiceInfo 常量。
        val type = android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        ServiceCompat.startForeground(this, id, buildNotification("准备导入…", 0, 100, true), type)
    }

    private fun notify(n: Notification) {
        try {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, n)
        } catch (e: Exception) {
            // ignore
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "影像导入",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply { description = "从相机导入文件时显示进度" },
            )
        }
    }

    private fun buildNotification(
        text: String,
        progress: Int,
        max: Int,
        silent: Boolean,
        paused: Boolean = false,
    ): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = Intent(this, com.sonnyapp.MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentIntent(PendingIntent.getActivity(this, 0, open, flags))
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("SonnyLink")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(!silent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        if (!silent) {
            val request = Intent(this, ImportService::class.java).setAction(if (paused) RESUME else PAUSE)
            builder.addAction(if (paused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause,
                if (paused) "继续队列" else "暂停队列", PendingIntent.getService(this, 1, request, flags))
        }
        if (!silent && max > 0) builder.setProgress(max, progress, false)
        else builder.setProgress(0, 0, !silent)
        return builder.build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val PAUSE = "com.sonnyapp.PAUSE"
        private const val RESUME = "com.sonnyapp.RESUME"
        private const val CHANNEL_ID = "import"
        private const val NOTIFICATION_ID = 42
    }
}
