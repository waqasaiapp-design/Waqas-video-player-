package com.example.security

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Lightweight user-enabled foreground monitor service for native App Lock.
 * Runs ONLY when App Lock is enabled, at least one app is locked, and Usage Access is granted.
 */
class AppLockService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var monitorJob: Job? = null
    @Volatile private var latestSettings = SecuritySettingsState()
    @Volatile private var lastNotifiedOverlayState: Boolean = false
    private var launcherPkg: String? = null

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF && latestSettings.lockOnScreenOff) {
                AppLockManager.clearTemporaryUnlocks()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        launcherPkg = AppLockManager.detectDefaultLauncherPackage(this)
        ensureNotificationChannel()
        val hasOverlay = AppLockManager.hasOverlayPermission(this)
        lastNotifiedOverlayState = hasOverlay
        val notification = buildNotification(0, hasOverlay)
        val started = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.onFailure { err ->
            Log.w(TAG, "startForeground failed: ${err.javaClass.simpleName}: ${err.message}")
        }.isSuccess
        if (!started) {
            _isRunning.value = false
            stopSelf()
            return
        }
        _isRunning.value = true

        runCatching {
            ContextCompat.registerReceiver(
                this,
                screenOffReceiver,
                IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }

        val prefs = (application as WaqasPlayerApp).container.securityPreferences
        serviceScope.launch {
            prefs.stateFlow.collect { state ->
                latestSettings = state
                val overlayNow = AppLockManager.hasOverlayPermission(this@AppLockService)
                lastNotifiedOverlayState = overlayNow
                updateNotification(state.lockedAppPackages.size, overlayNow)
                if (!state.appLockServiceEnabled || !state.hasPin || state.lockedAppPackages.isEmpty()) {
                    Log.i(TAG, "Stopping AppLockService due to settings (enabled=${state.appLockServiceEnabled}, hasPin=${state.hasPin}, locked=${state.lockedAppPackages.size}).")
                    stopSelf()
                }
            }
        }

        startMonitoring()
    }

    private fun startMonitoring() {
        monitorJob?.cancel()
        monitorJob = serviceScope.launch {
            while (isActive) {
                val settings = latestSettings
                if (!AppLockManager.hasUsageStatsPermission(this@AppLockService)) {
                    Log.w(TAG, "Usage Access revoked; stopping AppLockService.")
                    stopSelf()
                    break
                }
                val overlayNow = AppLockManager.hasOverlayPermission(this@AppLockService)
                if (overlayNow != lastNotifiedOverlayState) {
                    lastNotifiedOverlayState = overlayNow
                    updateNotification(settings.lockedAppPackages.size, overlayNow)
                }
                if (settings.appLockServiceEnabled &&
                    settings.hasPin &&
                    settings.lockedAppPackages.isNotEmpty()
                ) {
                    val now = System.currentTimeMillis()
                    val fgPkg = AppLockManager.queryLatestForegroundPackage(this@AppLockService)
                    if (fgPkg != null) {
                        val needsLock = AppLockManager.shouldLockForegroundPackage(
                            foregroundPkg = fgPkg,
                            ownPkg = packageName,
                            launcherPkg = launcherPkg,
                            lockedPackages = settings.lockedAppPackages,
                            timeoutSec = settings.relockTimeoutSec,
                            nowMs = now
                        )
                        AppLockManager.updateLastObservedForeground(fgPkg, packageName, settings.relockTimeoutSec)
                        if (needsLock) {
                            if (!AppLockManager.shouldThrottleOverlayLaunch(fgPkg, now)) {
                                AppLockManager.recordOverlayLaunched(fgPkg, now)
                                launchLockOverlay(fgPkg, overlayNow)
                            }
                        } else if (fgPkg != packageName) {
                            AppLockManager.clearOverlayLaunchThrottle()
                        }
                    }
                }
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    private fun launchLockOverlay(targetPackage: String, hasOverlayPermission: Boolean) {
        if (!hasOverlayPermission) {
            Log.w(TAG, "Overlay permission missing; Android 10+ may block AppLockOverlayActivity for $targetPackage.")
        }
        val intent = Intent(this, AppLockOverlayActivity::class.java).apply {
            putExtra(AppLockOverlayActivity.EXTRA_TARGET_PACKAGE, targetPackage)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
            )
        }
        runCatching {
            startActivity(intent)
        }.onFailure { err ->
            Log.w(TAG, "Failed to launch AppLockOverlayActivity for $targetPackage: ${err.javaClass.simpleName}: ${err.message}")
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (monitorJob?.isActive != true) {
            startMonitoring()
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep foreground monitoring active if user swipes the main task from Recents.
        Log.i(TAG, "Task removed from Recents; keeping AppLockService active.")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        _isRunning.value = false
        runCatching { unregisterReceiver(screenOffReceiver) }
        monitorJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "App Lock Protection",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Active while WAQAS App Lock protects your selected applications."
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun updateNotification(lockedCount: Int, hasOverlayPermission: Boolean) {
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIFICATION_ID, buildNotification(lockedCount, hasOverlayPermission))
        }
    }

    internal fun buildNotification(lockedCount: Int, hasOverlayPermission: Boolean = true): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val pi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val text = when {
            !hasOverlayPermission -> "Tap to enable Display Over Other Apps to lock apps"
            lockedCount > 0 -> "Protecting $lockedCount selected app${if (lockedCount == 1) "" else "s"}"
            else -> "App Lock monitoring active"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif_lock)
            .setContentTitle("WAQAS App Lock")
            .setContentText(text)
            .setContentIntent(pi)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        private const val TAG = "AppLockService"
        private const val CHANNEL_ID = "waqas_app_lock_channel"
        private const val NOTIFICATION_ID = 7701
        private const val POLL_INTERVAL_MS = 300L
        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()
    }
}
