package com.example.camera

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.example.MainActivity
import com.example.R
import com.example.data.formatDuration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Transparent Foreground Service for user-initiated camera video recording.
 *
 * - Always displays a persistent, non-hidden notification titled "CAMERA RECORDING ACTIVE"
 *   (or "CAMERA RECORDING PAUSED") with a direct "Stop Recording" action button.
 * - Never starts automatically and never hides Android camera/microphone privacy indicators.
 * - Exposes a Service LifecycleOwner so CameraX may continue recording when the user presses
 *   Home, strictly subject to Android OS background/screen-off camera policies.
 */
class CameraRecordingService : Service(), LifecycleOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private var wakeLock: PowerManager.WakeLock? = null

    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        ensureChannel()
        _activeService.value = this
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_RECORDING -> {
                onStopRequested?.invoke()
                releaseWakeLock()
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START, ACTION_UPDATE -> {
                val isPaused = intent.getBooleanExtra(EXTRA_IS_PAUSED, false)
                val elapsedMs = intent.getLongExtra(EXTRA_ELAPSED_MS, 0L)
                val withAudio = intent.getBooleanExtra(EXTRA_WITH_AUDIO, false)
                val resolutionLabel = intent.getStringExtra(EXTRA_RESOLUTION) ?: ""
                val notification = buildNotification(isPaused, elapsedMs, resolutionLabel)

                if (intent.action == ACTION_START) {
                    acquireWakeLock()
                    val started = startForegroundSafely(notification, withAudio)
                    if (!started) {
                        onForegroundDenied?.invoke(
                            "Android prevented starting the camera foreground service. Please grant Camera & Notification permissions and try again."
                        )
                        releaseWakeLock()
                        stopSelf()
                        return START_NOT_STICKY
                    }
                    _isServiceRunning.value = true
                    onServiceReady?.invoke(this)
                } else {
                    val mgr = getSystemService(NotificationManager::class.java)
                    mgr?.notify(NOTIF_ID, notification)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        _isServiceRunning.value = false
        if (_activeService.value === this) {
            _activeService.value = null
        }
        releaseWakeLock()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        super.onDestroy()
    }

    private fun startForegroundSafely(notification: Notification, withAudio: Boolean): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                val hasMicPerm = ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                if (withAudio && hasMicPerm) {
                    type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                }
                startForeground(NOTIF_ID, notification, type)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MANIFEST)
            } else {
                startForeground(NOTIF_ID, notification)
            }
        }.isSuccess
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun acquireWakeLock() {
        runCatching {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "WaqasPlayer:CameraRecordingWakeLock"
                )?.apply {
                    setReferenceCounted(false)
                }
            }
            wakeLock?.takeIf { !it.isHeld }?.acquire(3 * 60 * 60 * 1000L) // 3h safety cap
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            wakeLock?.takeIf { it.isHeld }?.release()
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Camera Recording",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Persistent indicator shown while WAQAS VIDEO PLAYER records video"
                setShowBadge(true)
                enableVibration(false)
                setSound(null, null)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            mgr?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(
        isPaused: Boolean,
        elapsedMs: Long,
        resolutionLabel: String
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_CAMERA, true)
        }
        val openPi = PendingIntent.getActivity(
            this,
            51,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, CameraRecordingService::class.java).apply {
            action = ACTION_STOP_RECORDING
        }
        val stopPi = PendingIntent.getService(
            this,
            52,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = if (isPaused) {
            getString(R.string.camera_notif_paused)
        } else {
            getString(R.string.camera_notif_title)
        }
        val details = buildString {
            append(formatDuration(elapsedMs))
            if (resolutionLabel.isNotBlank()) {
                append(" · ")
                append(resolutionLabel)
            }
            append(" · ")
            append(WAQAS_RECORDINGS_FOLDER)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(details)
            .setContentIntent(openPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setAutoCancel(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, getString(R.string.camera_notif_stop), stopPi)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "waqas_camera_recording"
        const val NOTIF_ID = 49101
        const val ACTION_START = "com.example.camera.START"
        const val ACTION_UPDATE = "com.example.camera.UPDATE"
        const val ACTION_STOP_RECORDING = "com.example.camera.STOP_RECORDING"

        const val EXTRA_IS_PAUSED = "is_paused"
        const val EXTRA_ELAPSED_MS = "elapsed_ms"
        const val EXTRA_WITH_AUDIO = "with_audio"
        const val EXTRA_RESOLUTION = "resolution"
        const val EXTRA_OPEN_CAMERA = "open_camera_recorder"

        private val _activeService = MutableStateFlow<CameraRecordingService?>(null)
        val activeService: StateFlow<CameraRecordingService?> = _activeService.asStateFlow()

        private val _isServiceRunning = MutableStateFlow(false)
        val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()

        @Volatile
        var onStopRequested: (() -> Unit)? = null

        @Volatile
        var onServiceReady: ((CameraRecordingService) -> Unit)? = null

        @Volatile
        var onForegroundDenied: ((String) -> Unit)? = null

        fun start(context: Context, withAudio: Boolean, resolutionLabel: String) {
            val intent = Intent(context, CameraRecordingService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_WITH_AUDIO, withAudio)
                putExtra(EXTRA_IS_PAUSED, false)
                putExtra(EXTRA_ELAPSED_MS, 0L)
                putExtra(EXTRA_RESOLUTION, resolutionLabel)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun updateStatus(
            context: Context,
            isPaused: Boolean,
            elapsedMs: Long,
            resolutionLabel: String
        ) {
            if (!_isServiceRunning.value) return
            val intent = Intent(context, CameraRecordingService::class.java).apply {
                action = ACTION_UPDATE
                putExtra(EXTRA_IS_PAUSED, isPaused)
                putExtra(EXTRA_ELAPSED_MS, elapsedMs)
                putExtra(EXTRA_RESOLUTION, resolutionLabel)
            }
            runCatching { context.startService(intent) }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, CameraRecordingService::class.java))
            }
        }
    }
}
