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
import android.os.PowerManager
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
    @Volatile private var hasLoadedSettings = false
    @Volatile private var stoppedIntentionally = false
    @Volatile private var lastNotifiedOverlayState: Boolean = false
    @Volatile private var lastObservedScreenInteractive: Boolean = true
    @Volatile private var consecutiveUsageDeniedCount: Int = 0
    private var launcherPkg: String? = null

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    lastObservedScreenInteractive = false
                    if (latestSettings.lockOnScreenOff) {
                        AppLockManager.clearTemporaryUnlocks()
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    if (AppLockManager.shouldClearUnlocksOnScreenTransition(
                            wasScreenInteractive = lastObservedScreenInteractive,
                            isScreenInteractiveNow = true,
                            lockOnScreenOff = latestSettings.lockOnScreenOff
                        )
                    ) {
                        AppLockManager.clearTemporaryUnlocks()
                    }
                    lastObservedScreenInteractive = true
                    if (launcherPkg == null) {
                        launcherPkg = AppLockManager.detectDefaultLauncherPackage(this@AppLockService)
                    }
                }
                Intent.ACTION_USER_PRESENT -> {
                    if (AppLockManager.shouldClearUnlocksOnScreenTransition(
                            wasScreenInteractive = lastObservedScreenInteractive,
                            isScreenInteractiveNow = true,
                            lockOnScreenOff = latestSettings.lockOnScreenOff
                        )
                    ) {
                        AppLockManager.clearTemporaryUnlocks()
                    }
                    lastObservedScreenInteractive = true
                    if (launcherPkg == null) {
                        launcherPkg = AppLockManager.detectDefaultLauncherPackage(this@AppLockService)
                    }
                }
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
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            lastObservedScreenInteractive = pm?.isInteractive ?: true
        }

        runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            ContextCompat.registerReceiver(
                this,
                screenStateReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }

        val prefs = (application as? WaqasPlayerApp)?.container?.securityPreferences
        if (prefs != null) {
            serviceScope.launch {
                prefs.stateFlow.collect { state ->
                    latestSettings = state
                    hasLoadedSettings = true
                    val overlayNow = AppLockManager.hasOverlayPermission(this@AppLockService)
                    lastNotifiedOverlayState = overlayNow
                    updateNotification(state.lockedAppPackages.size, overlayNow)
                    if (!state.appLockServiceEnabled || !state.hasPin || state.lockedAppPackages.isEmpty()) {
                        Log.i(TAG, "Stopping AppLockService due to settings (enabled=${state.appLockServiceEnabled}, hasPin=${state.hasPin}, locked=${state.lockedAppPackages.size}).")
                        stoppedIntentionally = true
                        AppLockManager.cancelWatchdogRestart(this@AppLockService)
                        stopSelf()
                    } else {
                        stoppedIntentionally = false
                    }
                }
            }
        }

        startMonitoring()
    }

    private fun startMonitoring() {
        monitorJob?.cancel()
        monitorJob = serviceScope.launch {
            val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
            while (isActive) {
                val settings = latestSettings
                val isInteractive = powerManager?.isInteractive ?: lastObservedScreenInteractive

                // Catch screen-off → screen-on transitions even if a broadcast was delayed or dropped.
                if (!isInteractive) {
                    if (lastObservedScreenInteractive && settings.lockOnScreenOff) {
                        AppLockManager.clearTemporaryUnlocks()
                    }
                    lastObservedScreenInteractive = false
                    delay(SCREEN_OFF_POLL_INTERVAL_MS)
                    continue
                } else if (AppLockManager.shouldClearUnlocksOnScreenTransition(
                        wasScreenInteractive = lastObservedScreenInteractive,
                        isScreenInteractiveNow = true,
                        lockOnScreenOff = settings.lockOnScreenOff
                    )
                ) {
                    AppLockManager.clearTemporaryUnlocks()
                    lastObservedScreenInteractive = true
                } else {
                    lastObservedScreenInteractive = true
                }

                if (hasLoadedSettings && !AppLockManager.hasUsageStatsPermission(this@AppLockService)) {
                    consecutiveUsageDeniedCount += 1
                    if (shouldStopForUsageRevocation(consecutiveUsageDeniedCount)) {
                        Log.w(TAG, "Usage Access consistently revoked ($consecutiveUsageDeniedCount checks); stopping AppLockService.")
                        stoppedIntentionally = true
                        AppLockManager.cancelWatchdogRestart(this@AppLockService)
                        stopSelf()
                        break
                    }
                    delay(POLL_INTERVAL_MS)
                    continue
                } else {
                    consecutiveUsageDeniedCount = 0
                }

                if (launcherPkg == null) {
                    launcherPkg = AppLockManager.detectDefaultLauncherPackage(this@AppLockService)
                }

                val overlayNow = AppLockManager.hasOverlayPermission(this@AppLockService)
                if (overlayNow != lastNotifiedOverlayState) {
                    lastNotifiedOverlayState = overlayNow
                    updateNotification(settings.lockedAppPackages.size, overlayNow)
                }
                if (hasLoadedSettings &&
                    settings.appLockServiceEnabled &&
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
        // Keep foreground monitoring active and schedule a watchdog restart for OEM ROMs that kill on swipe.
        Log.i(TAG, "Task removed from Recents; keeping AppLockService active.")
        if (AppLockManager.shouldRestartOnDestroy(stoppedIntentionally, hasLoadedSettings, latestSettings)) {
            AppLockManager.scheduleWatchdogRestart(applicationContext)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        _isRunning.value = false
        val shouldRestart = AppLockManager.shouldRestartOnDestroy(
            stoppedIntentionally = stoppedIntentionally,
            hasLoadedSettings = hasLoadedSettings,
            settings = latestSettings
        )
        runCatching { unregisterReceiver(screenStateReceiver) }
        monitorJob?.cancel()
        serviceScope.cancel()
        if (shouldRestart) {
            AppLockManager.scheduleWatchdogRestart(applicationContext)
        }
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
        private const val SCREEN_OFF_POLL_INTERVAL_MS = 1_500L
        const val MAX_CONSECUTIVE_USAGE_DENIALS = 5
        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        internal fun shouldStopForUsageRevocation(consecutiveDenials: Int): Boolean {
            return consecutiveDenials >= MAX_CONSECUTIVE_USAGE_DENIALS
        }
    }
}
