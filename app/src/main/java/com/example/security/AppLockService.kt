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
    private var latestSettings = SecuritySettingsState()
    private var launcherPkg: String? = null
    private var lastLaunchedLockFor: String? = null
    private var lastLaunchedLockAtMs: Long = 0L

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF && latestSettings.lockOnScreenOff) {
                AppLockManager.clearTemporaryUnlocks()
                lastLaunchedLockFor = null
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        launcherPkg = AppLockManager.detectDefaultLauncherPackage(this)
        ensureNotificationChannel()
        val notification = buildNotification(0)
        val started = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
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
                runCatching {
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.notify(NOTIFICATION_ID, buildNotification(state.lockedAppPackages.size))
                }
                if (!state.appLockServiceEnabled || !state.hasPin || state.lockedAppPackages.isEmpty()) {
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
                    stopSelf()
                    break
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
                            val recentlyLaunched = lastLaunchedLockFor == fgPkg && (now - lastLaunchedLockAtMs) < 1800L
                            if (!recentlyLaunched) {
                                lastLaunchedLockFor = fgPkg
                                lastLaunchedLockAtMs = now
                                launchLockOverlay(fgPkg)
                            }
                        } else if (fgPkg != packageName) {
                            lastLaunchedLockFor = null
                        }
                    }
                }
                delay(600L)
            }
        }
    }

    private fun launchLockOverlay(targetPackage: String) {
        val intent = Intent(this, AppLockOverlayActivity::class.java).apply {
            putExtra(AppLockOverlayActivity.EXTRA_TARGET_PACKAGE, targetPackage)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
            )
        }
        runCatching { startActivity(intent) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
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

    private fun buildNotification(lockedCount: Int): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val pi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val text = if (lockedCount > 0) {
            "Protecting $lockedCount selected app${if (lockedCount == 1) "" else "s"}"
        } else {
            "App Lock monitoring active"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("WAQAS App Lock")
            .setContentText(text)
            .setContentIntent(pi)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "waqas_app_lock_channel"
        private const val NOTIFICATION_ID = 7701
        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()
    }
}
