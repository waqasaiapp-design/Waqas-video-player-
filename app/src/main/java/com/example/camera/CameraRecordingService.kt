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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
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
 * - Uses a valid monochrome vector smallIcon (Android 14/15/16 compliant).
 * - Acts as the CameraX [LifecycleOwner] while recording so leaving the app or turning
 *   the screen off does not pause/close the camera pipeline.
 * - Keeps the service and partial wake lock alive until CameraX finishes finalizing the MP4,
 *   with a safety timeout if no active recording finalizes.
 * - Never crashes if Android blocks FGS start or microphone FGS type: falls back cleanly
 *   and notifies [onForegroundDenied] so the caller can continue in foreground-only mode.
 */
class CameraRecordingService : Service(), LifecycleOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private var stopFallbackRunnable: Runnable? = null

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
                val callback = onStopRequested
                val manager = attachedManager
                if (callback != null) {
                    callback.invoke()
                } else {
                    manager?.stopRecording()
                }
                val stillFinalizing = manager?.isRecordingActive == true || manager?.isFinalizing == true
                if (stillFinalizing) {
                    // Keep foreground service and wake lock alive until VideoRecordEvent.Finalize completes
                    val savingNotif = buildNotification(
                        isPaused = true,
                        elapsedMs = lastElapsedMs,
                        resolutionLabel = lastResolutionLabel,
                        isFinalizing = true
                    )
                    runCatching {
                        val mgr = getSystemService(NotificationManager::class.java)
                        mgr?.notify(NOTIF_ID, savingNotif)
                    }
                    scheduleStopSafetyTimeout()
                } else {
                    cancelStopSafetyTimeout()
                    releaseWakeLock()
                    stopForegroundCompat()
                    stopSelf()
                }
                return START_NOT_STICKY
            }
            ACTION_START -> {
                cancelStopSafetyTimeout()
                val isPaused = intent.getBooleanExtra(EXTRA_IS_PAUSED, false)
                val elapsedMs = intent.getLongExtra(EXTRA_ELAPSED_MS, 0L)
                val withAudio = intent.getBooleanExtra(EXTRA_WITH_AUDIO, false)
                val resolutionLabel = intent.getStringExtra(EXTRA_RESOLUTION).orEmpty()
                lastElapsedMs = elapsedMs
                lastResolutionLabel = resolutionLabel
                val notification = buildNotification(isPaused, elapsedMs, resolutionLabel)

                acquireWakeLock()
                val outcome = startForegroundSafely(notification, withAudio)
                if (!outcome.started) {
                    Log.w(TAG, "Foreground start denied: ${outcome.reason}")
                    releaseWakeLock()
                    stopSelf()
                    onForegroundDenied?.invoke(
                        outcome.reason ?: "Android blocked the camera recording notification service."
                    )
                    return START_NOT_STICKY
                }
                _isServiceRunning.value = true
                onServiceReady?.invoke(this, outcome.audioAllowed)
            }
            ACTION_UPDATE -> {
                val isPaused = intent.getBooleanExtra(EXTRA_IS_PAUSED, false)
                val elapsedMs = intent.getLongExtra(EXTRA_ELAPSED_MS, 0L)
                val resolutionLabel = intent.getStringExtra(EXTRA_RESOLUTION).orEmpty()
                lastElapsedMs = elapsedMs
                lastResolutionLabel = resolutionLabel
                val notification = buildNotification(isPaused, elapsedMs, resolutionLabel)
                runCatching {
                    val mgr = getSystemService(NotificationManager::class.java)
                    mgr?.notify(NOTIF_ID, notification)
                }.onFailure { err ->
                    Log.w(TAG, "Notification update skipped: ${err.message}")
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun scheduleStopSafetyTimeout() {
        cancelStopSafetyTimeout()
        val runnable = Runnable {
            Log.w(TAG, "Stop safety timeout reached; shutting down recording service")
            attachedManager?.forceReleaseAfterServiceTimeout()
            attachedManager = null
            _isServiceRunning.value = false
            releaseWakeLock()
            stopForegroundCompat()
            stopSelf()
        }
        stopFallbackRunnable = runnable
        mainHandler.postDelayed(runnable, STOP_FINALIZE_TIMEOUT_MS)
    }

    private fun cancelStopSafetyTimeout() {
        stopFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
        stopFallbackRunnable = null
    }

    override fun onDestroy() {
        cancelStopSafetyTimeout()
        val manager = attachedManager
        if (manager != null && manager.isRecordingActive && !manager.isFinalizing) {
            runCatching { manager.stopRecording() }
        }
        if (manager != null && !manager.isRecordingActive) {
            attachedManager = null
        }
        _isServiceRunning.value = false
        if (_activeService.value === this) {
            _activeService.value = null
        }
        releaseWakeLock()
        runCatching {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        }
        super.onDestroy()
    }

    internal data class ForegroundOutcome(
        val started: Boolean,
        val audioAllowed: Boolean,
        val reason: String? = null
    )

    private fun startForegroundSafely(
        notification: Notification,
        withAudio: Boolean
    ): ForegroundOutcome {
        val hasCameraPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasCameraPerm) {
            return ForegroundOutcome(
                started = false,
                audioAllowed = false,
                reason = "Camera permission is required before starting recording."
            )
        }

        val hasMicPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val wantsMic = withAudio && hasMicPerm

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val fullType = if (wantsMic) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            }
            val primaryAttempt = runCatching {
                startForeground(NOTIF_ID, notification, fullType)
            }
            if (primaryAttempt.isSuccess) {
                ForegroundOutcome(started = true, audioAllowed = wantsMic)
            } else if (wantsMic) {
                // On Android 14/15/16, microphone FGS can throw SecurityException separately from camera
                val err = primaryAttempt.exceptionOrNull()
                Log.w(TAG, "Camera+Mic FGS failed (${err?.javaClass?.simpleName}), retrying camera-only")
                val camOnly = runCatching {
                    startForeground(
                        NOTIF_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                    )
                }
                if (camOnly.isSuccess) {
                    ForegroundOutcome(started = true, audioAllowed = false)
                } else {
                    val camErr = camOnly.exceptionOrNull()
                    ForegroundOutcome(
                        started = false,
                        audioAllowed = false,
                        reason = camErr?.message ?: "Android blocked foreground camera service."
                    )
                }
            } else {
                val err = primaryAttempt.exceptionOrNull()
                ForegroundOutcome(
                    started = false,
                    audioAllowed = false,
                    reason = err?.message ?: "Android blocked foreground camera service."
                )
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                startForeground(
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MANIFEST
                )
            }.fold(
                onSuccess = { ForegroundOutcome(started = true, audioAllowed = wantsMic) },
                onFailure = { err ->
                    ForegroundOutcome(
                        started = false,
                        audioAllowed = false,
                        reason = err.message ?: "Unable to start foreground service."
                    )
                }
            )
        } else {
            runCatching {
                startForeground(NOTIF_ID, notification)
            }.fold(
                onSuccess = { ForegroundOutcome(started = true, audioAllowed = wantsMic) },
                onFailure = { err ->
                    ForegroundOutcome(
                        started = false,
                        audioAllowed = false,
                        reason = err.message ?: "Unable to start foreground service."
                    )
                }
            )
        }
    }

    private fun stopForegroundCompat() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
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
            wakeLock?.takeIf { !it.isHeld }?.acquire(3 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            wakeLock?.takeIf { it.isHeld }?.release()
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                val mgr = getSystemService(NotificationManager::class.java)
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Camera Recording",
                    NotificationManager.IMPORTANCE_LOW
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
    }

    internal fun buildNotification(
        isPaused: Boolean,
        elapsedMs: Long,
        resolutionLabel: String,
        isFinalizing: Boolean = false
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

        val title = when {
            isFinalizing -> getString(R.string.camera_notif_saving)
            isPaused -> getString(R.string.camera_notif_paused)
            else -> getString(R.string.camera_notif_title)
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

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif_camera)
            .setContentTitle(title)
            .setContentText(details)
            .setContentIntent(openPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setAutoCancel(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (!isFinalizing) {
            builder.addAction(0, getString(R.string.camera_notif_stop), stopPi)
        }
        return builder.build()
    }

    companion object {
        private const val TAG = "CameraRecordingService"
        private const val STOP_FINALIZE_TIMEOUT_MS = 6_000L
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
        var attachedManager: CameraRecorderManager? = null

        @Volatile
        var lastElapsedMs: Long = 0L

        @Volatile
        var lastResolutionLabel: String = ""

        @Volatile
        var onStopRequested: (() -> Unit)? = null

        @Volatile
        var onServiceReady: ((CameraRecordingService, Boolean) -> Unit)? = null

        @Volatile
        var onForegroundDenied: ((String) -> Unit)? = null

        /**
         * Safely starts the foreground notification service.
         * Returns `true` if Android accepted the start request, `false` if blocked
         * (e.g. ForegroundServiceStartNotAllowedException / SecurityException on Android 14–16).
         */
        fun start(context: Context, withAudio: Boolean, resolutionLabel: String): Boolean {
            val intent = Intent(context, CameraRecordingService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_WITH_AUDIO, withAudio)
                putExtra(EXTRA_IS_PAUSED, false)
                putExtra(EXTRA_ELAPSED_MS, 0L)
                putExtra(EXTRA_RESOLUTION, resolutionLabel)
            }
            return runCatching {
                ContextCompat.startForegroundService(context, intent)
                true
            }.onFailure { err ->
                Log.w(TAG, "startForegroundService failed safely: ${err.javaClass.simpleName}: ${err.message}")
            }.getOrDefault(false)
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
            _isServiceRunning.value = false
            runCatching {
                context.stopService(Intent(context, CameraRecordingService::class.java))
            }
        }
    }
}
