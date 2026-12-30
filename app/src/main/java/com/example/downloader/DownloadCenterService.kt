package com.example.downloader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.WaqasPlayerApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Android 14–16 compatible foreground `dataSync` service keeping active user-started downloads alive
 * with a live progress notification and Cancel action. Stops automatically once all downloads finish.
 */
class DownloadCenterService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var monitorJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        val notif = buildNotification("Preparing download…", 0, 0, indeterminate = true)
        val started = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        }.isSuccess
        if (!started) {
            stopSelf()
            return
        }
        startObservingQueue()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL_ALL) {
            val engine = (application as WaqasPlayerApp).container.mediaDownloadEngine
            scope.launch {
                val all = (application as WaqasPlayerApp).container.appDao.getAllDownloads()
                all.filter { it.status == "QUEUED" || it.status == "DOWNLOADING" || it.status == "PAUSED" }
                    .forEach { engine.cancelDownload(it.id) }
            }
        }
        return START_NOT_STICKY
    }

    private fun startObservingQueue() {
        monitorJob?.cancel()
        monitorJob = scope.launch {
            val container = (application as WaqasPlayerApp).container
            val engine = container.mediaDownloadEngine
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            while (isActive) {
                val all = container.appDao.getAllDownloads()
                val active = all.filter { it.status == "DOWNLOADING" || it.status == "QUEUED" }
                if (active.isEmpty() && engine.activeDownloadCount() == 0) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    break
                }
                if (container.downloaderPreferences.current().notificationsEnabled) {
                    val primary = active.firstOrNull { it.status == "DOWNLOADING" } ?: active.firstOrNull()
                    if (primary != null) {
                        val pct = if (primary.totalBytes > 0L) {
                            ((primary.downloadedBytes * 100L) / primary.totalBytes).toInt().coerceIn(0, 100)
                        } else 0
                        val speed = formatSpeed(primary.speedBytesPerSec)
                        val label = buildString {
                            append(primary.fileName)
                            if (active.size > 1) append(" (+${active.size - 1} more)")
                            if (speed.isNotBlank()) append(" • $speed")
                        }
                        runCatching {
                            nm.notify(
                                NOTIF_ID,
                                buildNotification(label, pct, 100, indeterminate = primary.totalBytes <= 0L)
                            )
                        }
                    }
                }
                delay(700L)
            }
        }
    }

    override fun onDestroy() {
        monitorJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Media Downloads",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows real-time progress for authorized video and photo downloads."
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String, progress: Int, max: Int, indeterminate: Boolean): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(EXTRA_OPEN_DOWNLOADER, true)
        }
        val openPi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val cancelIntent = Intent(this, DownloadCenterService::class.java).apply {
            action = ACTION_CANCEL_ALL
        }
        val cancelPi = PendingIntent.getService(
            this,
            1,
            cancelIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("WAQAS Download Center")
            .setContentText(text)
            .setProgress(max, progress, indeterminate)
            .setContentIntent(openPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "Cancel", cancelPi)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        const val EXTRA_OPEN_DOWNLOADER = "extra_open_downloader"
        private const val CHANNEL_ID = "waqas_download_center_channel"
        private const val NOTIF_ID = 7801
        private const val ACTION_CANCEL_ALL = "com.example.downloader.CANCEL_ALL"

        fun startIfNeeded(context: Context) {
            val intent = Intent(context, DownloadCenterService::class.java)
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }
    }
}
