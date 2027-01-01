package com.example.security

import android.app.AlarmManager
import android.app.AppOpsManager
import android.app.PendingIntent
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.concurrent.ConcurrentHashMap

/**
 * Native App Lock state coordinator:
 * - Permission checks & Settings navigation (Usage Access, Overlay)
 * - Real installed app discovery with popular app categorization
 * - Loop-safe temporary unlock tracking & screen-off relocking
 */
object AppLockManager {

    private const val TAG = "AppLockManager"
    const val OVERLAY_LAUNCH_THROTTLE_MS = 1800L
    const val DEFAULT_USAGE_LOOKBACK_MS = 180_000L
    private const val USAGE_STATS_FALLBACK_WINDOW_MS = 600_000L
    private const val WATCHDOG_REQUEST_CODE = 7709
    const val DEFAULT_WATCHDOG_DELAY_MS = 3_000L
    const val RETRY_WATCHDOG_DELAY_MS = 15_000L

    private val temporaryUnlocks = ConcurrentHashMap<String, Long>()
    @Volatile private var settingsGraceUntilMs: Long = 0L
    @Volatile private var lastObservedForegroundPkg: String? = null
    @Volatile private var lastOverlayLaunchedFor: String? = null
    @Volatile private var lastOverlayLaunchedAtMs: Long = 0L

    private val ignoredPackages = setOf(
        "com.android.systemui",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "android"
    )

    fun hasUsageStatsPermission(context: Context): Boolean {
        return runCatching {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            }
            mode == AppOpsManager.MODE_ALLOWED
        }.getOrDefault(false)
    }

    fun hasOverlayPermission(context: Context): Boolean {
        return runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        return runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(context.packageName)
        }.getOrDefault(false)
    }

    fun openBatteryOptimizationSettings(context: Context): Boolean {
        grantSettingsGracePeriod(durationMs = 30_000L)
        val listIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val appInfoIntent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(listIntent); true }
            .getOrElse { runCatching { context.startActivity(appInfoIntent); true }.getOrDefault(false) }
    }

    /**
     * Checks installer source + Android version to honestly diagnose why Usage Access may show
     * "App was denied access" (Enhanced Confirmation Mode / Restricted Settings for sideloaded APKs
     * on Android 13–16).
     */
    fun inspectUsageAccess(context: Context, sdkIntOverride: Int = Build.VERSION.SDK_INT): UsageAccessDiagnostic {
        val usage = hasUsageStatsPermission(context)
        val overlay = hasOverlayPermission(context)
        val installerPkg = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getInstallerPackageName(context.packageName)
            }
        }.getOrNull()
        val isPlayStoreInstall = installerPkg == "com.android.vending"
        val isSideloaded = !isPlayStoreInstall
        val requiresRestrictedGuide = !usage && sdkIntOverride >= Build.VERSION_CODES.TIRAMISU && isSideloaded
        val summary = when {
            usage && overlay -> "All App Lock permissions are granted."
            usage && !overlay -> "Usage Access granted. Enable Display Over Other Apps for reliable locking on Android 10–16."
            requiresRestrictedGuide ->
                "On Android 13–16, APKs installed outside Google Play may show \"App was denied access\". " +
                    "Open App Info → ⋮ menu → Allow restricted settings, then enable Usage Access."
            else -> "Grant Usage Access so WAQAS can detect when locked apps open."
        }
        return UsageAccessDiagnostic(
            hasUsageAccess = usage,
            hasOverlayPermission = overlay,
            isSideloaded = isSideloaded,
            installerPackage = installerPkg,
            sdkInt = sdkIntOverride,
            requiresRestrictedSettingsGuide = requiresRestrictedGuide,
            summaryMessage = summary
        )
    }

    /**
     * Pure helper returning true ONLY when every prerequisite for real App Lock enforcement is verified.
     */
    fun isEnforcementActive(
        settings: SecuritySettingsState,
        hasUsageAccess: Boolean,
        hasOverlayPermission: Boolean,
        serviceRunning: Boolean
    ): Boolean {
        return settings.hasPin &&
            settings.appLockServiceEnabled &&
            settings.lockedAppPackages.isNotEmpty() &&
            hasUsageAccess &&
            hasOverlayPermission &&
            serviceRunning
    }

    fun openUsageAccessSettings(context: Context): Boolean {
        grantSettingsGracePeriod()
        val specific = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val generic = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(specific); true }
            .getOrElse { runCatching { context.startActivity(generic); true }.getOrDefault(false) }
    }

    /**
     * Opens this app's Android App Info screen so the user can tap ⋮ → "Allow restricted settings"
     * on Android 13–16 for sideloaded builds.
     */
    fun openAppInfoSettings(context: Context): Boolean {
        grantSettingsGracePeriod(durationMs = 45_000L)
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(intent); true }.getOrDefault(false)
    }

    fun openOverlaySettings(context: Context): Boolean {
        grantSettingsGracePeriod()
        val specific = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val generic = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(specific); true }
            .getOrElse { runCatching { context.startActivity(generic); true }.getOrDefault(false) }
    }

    fun grantSettingsGracePeriod(durationMs: Long = 20_000L) {
        settingsGraceUntilMs = System.currentTimeMillis() + durationMs
    }

    fun isSettingsGraceActive(nowMs: Long = System.currentTimeMillis()): Boolean {
        return nowMs < settingsGraceUntilMs
    }

    fun markAppUnlocked(packageName: String, nowMs: Long = System.currentTimeMillis()) {
        temporaryUnlocks[packageName] = nowMs
        // Keep lastObservedForegroundPkg anchored to the unlocked app so returning from our
        // overlay activity does not trigger an immediate relock loop when timeoutSec == 0.
        lastObservedForegroundPkg = packageName
        clearOverlayLaunchThrottle(packageName)
    }

    fun clearTemporaryUnlocks() {
        temporaryUnlocks.clear()
        lastObservedForegroundPkg = null
        lastOverlayLaunchedFor = null
        lastOverlayLaunchedAtMs = 0L
    }

    fun clearUnlockForPackage(packageName: String) {
        temporaryUnlocks.remove(packageName)
        clearOverlayLaunchThrottle(packageName)
    }

    fun shouldThrottleOverlayLaunch(packageName: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val lastPkg = lastOverlayLaunchedFor ?: return false
        val lastAt = lastOverlayLaunchedAtMs
        return lastPkg == packageName && (nowMs - lastAt) in 0 until OVERLAY_LAUNCH_THROTTLE_MS
    }

    fun recordOverlayLaunched(packageName: String, nowMs: Long = System.currentTimeMillis()) {
        lastOverlayLaunchedFor = packageName
        lastOverlayLaunchedAtMs = nowMs
    }

    fun clearOverlayLaunchThrottle(packageName: String? = null) {
        if (packageName == null || lastOverlayLaunchedFor == packageName) {
            lastOverlayLaunchedFor = null
            lastOverlayLaunchedAtMs = 0L
        }
    }

    fun shouldAutoEnableAppLock(
        hasPin: Boolean,
        currentlyEnabled: Boolean,
        lockingApp: Boolean
    ): Boolean {
        return hasPin && lockingApp && !currentlyEnabled
    }

    /**
     * Pure helper determining whether a newly observed foreground app needs the lock screen.
     */
    fun shouldLockForegroundPackage(
        foregroundPkg: String,
        ownPkg: String,
        launcherPkg: String?,
        lockedPackages: Set<String>,
        timeoutSec: Int,
        nowMs: Long
    ): Boolean {
        if (foregroundPkg.isBlank()) return false
        if (foregroundPkg == ownPkg) return false
        if (foregroundPkg in ignoredPackages) return false
        if (launcherPkg != null && foregroundPkg == launcherPkg) return false
        if (foregroundPkg == "com.android.settings" && isSettingsGraceActive(nowMs)) return false
        if (foregroundPkg !in lockedPackages) return false

        val unlockedAt = temporaryUnlocks[foregroundPkg] ?: return true
        // If user never left the app yet, keep it unlocked until they switch away or screen turns off
        if (foregroundPkg == lastObservedForegroundPkg) return false
        if (timeoutSec <= 0) {
            temporaryUnlocks.remove(foregroundPkg)
            return true
        }
        val elapsed = nowMs - unlockedAt
        if (elapsed >= timeoutSec * 1000L) {
            temporaryUnlocks.remove(foregroundPkg)
            return true
        }
        return false
    }

    fun updateLastObservedForeground(pkg: String?, ownPkg: String, timeoutSec: Int) {
        if (pkg.isNullOrBlank()) return
        // Do NOT overwrite lastObservedForegroundPkg with our own package (e.g. AppLockOverlayActivity),
        // otherwise finishing the overlay after unlocking would look like leaving the locked app and
        // immediately re-lock it in an infinite loop when timeoutSec == 0.
        if (pkg == ownPkg) return
        val prev = lastObservedForegroundPkg
        if (prev != null && prev != pkg) {
            // When timeout is "Immediately", lock the previously unlocked app the instant user switches away
            if (timeoutSec <= 0) {
                temporaryUnlocks.remove(prev)
            }
        }
        lastObservedForegroundPkg = pkg
    }

    fun detectDefaultLauncherPackage(context: Context): String? {
        return runCatching {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val resolved = context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            resolved?.activityInfo?.packageName
        }.getOrNull()
    }

    fun queryLatestForegroundPackage(context: Context, lookbackMs: Long = DEFAULT_USAGE_LOOKBACK_MS): String? {
        if (!hasUsageStatsPermission(context)) return null
        return runCatching {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val end = System.currentTimeMillis()
            val start = end - lookbackMs
            val events = usm.queryEvents(start, end)
            val event = UsageEvents.Event()
            var latestPkg: String? = null
            var latestTime = 0L
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val isForeground = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    event.eventType == UsageEvents.Event.ACTIVITY_RESUMED
                } else {
                    @Suppress("DEPRECATION")
                    event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
                }
                if (isForeground && !event.packageName.isNullOrBlank() && event.timeStamp >= latestTime) {
                    latestTime = event.timeStamp
                    latestPkg = event.packageName
                }
            }
            if (latestPkg != null) {
                return@runCatching latestPkg
            }
            // Fallback when an OEM delays/omits UsageEvents or the user stayed in one app longer than lookbackMs.
            val stats = usm.queryUsageStats(
                UsageStatsManager.INTERVAL_DAILY,
                end - USAGE_STATS_FALLBACK_WINDOW_MS,
                end
            )
            stats
                ?.filter { it.lastTimeUsed > 0L && !it.packageName.isNullOrBlank() }
                ?.maxByOrNull { it.lastTimeUsed }
                ?.packageName
        }.onFailure { err ->
            Log.w(TAG, "queryLatestForegroundPackage failed: ${err.message}")
        }.getOrNull()
    }

    fun loadInstalledApps(context: Context, lockedPackages: Set<String>): List<InstalledAppInfo> {
        val pm = context.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(launcherIntent, PackageManager.ResolveInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(launcherIntent, 0)
            }
        }.getOrDefault(emptyList())

        val seen = mutableSetOf<String>()
        val result = mutableListOf<InstalledAppInfo>()
        activities.forEach { info ->
            val pkg = info.activityInfo?.packageName ?: return@forEach
            if (pkg == context.packageName || !seen.add(pkg)) return@forEach
            val appInfo = info.activityInfo.applicationInfo
            val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
            val label = runCatching { info.loadLabel(pm).toString() }.getOrDefault(pkg)
            result.add(
                InstalledAppInfo(
                    packageName = pkg,
                    appName = label.ifBlank { pkg },
                    isSystemApp = isSystem,
                    isLocked = pkg in lockedPackages,
                    isPopularCategory = pkg in PopularAppPackages.knownPackages
                )
            )
        }
        return result.sortedWith(
            compareByDescending<InstalledAppInfo> { it.isLocked }
                .thenByDescending { it.isPopularCategory }
                .thenBy { it.appName.lowercase() }
        )
    }

    fun shouldRunService(context: Context, settings: SecuritySettingsState): Boolean {
        return shouldRunService(settings, hasUsageStatsPermission(context))
    }

    fun shouldRunService(settings: SecuritySettingsState, hasUsageAccess: Boolean): Boolean {
        return settings.appLockServiceEnabled &&
            settings.hasPin &&
            settings.lockedAppPackages.isNotEmpty() &&
            hasUsageAccess
    }

    fun shouldRestartOnDestroy(
        stoppedIntentionally: Boolean,
        hasLoadedSettings: Boolean,
        settings: SecuritySettingsState
    ): Boolean {
        return !stoppedIntentionally &&
            hasLoadedSettings &&
            settings.appLockServiceEnabled &&
            settings.hasPin &&
            settings.lockedAppPackages.isNotEmpty()
    }

    fun shouldClearUnlocksOnScreenTransition(
        wasScreenInteractive: Boolean,
        isScreenInteractiveNow: Boolean,
        lockOnScreenOff: Boolean
    ): Boolean {
        return lockOnScreenOff && !wasScreenInteractive && isScreenInteractiveNow
    }

    fun scheduleWatchdogRestart(context: Context, delayMs: Long = DEFAULT_WATCHDOG_DELAY_MS): Boolean {
        return runCatching {
            val appCtx = context.applicationContext
            val alarmManager = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
                ?: return@runCatching false
            val restartIntent = Intent(appCtx, AppLockBootReceiver::class.java).apply {
                action = AppLockBootReceiver.ACTION_WATCHDOG_RESTART
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val pi = PendingIntent.getBroadcast(appCtx, WATCHDOG_REQUEST_CODE, restartIntent, flags)
            val triggerAt = SystemClock.elapsedRealtime() + delayMs.coerceAtLeast(1_000L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmManager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            } else {
                alarmManager.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            }
            Log.i(TAG, "Scheduled AppLock watchdog restart in ${delayMs}ms.")
            true
        }.onFailure { err ->
            Log.w(TAG, "Failed to schedule AppLock watchdog restart: ${err.javaClass.simpleName}: ${err.message}")
        }.getOrDefault(false)
    }

    fun cancelWatchdogRestart(context: Context) {
        runCatching {
            val appCtx = context.applicationContext
            val alarmManager = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val restartIntent = Intent(appCtx, AppLockBootReceiver::class.java).apply {
                action = AppLockBootReceiver.ACTION_WATCHDOG_RESTART
            }
            val flags = PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            val existing = PendingIntent.getBroadcast(appCtx, WATCHDOG_REQUEST_CODE, restartIntent, flags)
            if (existing != null) {
                alarmManager.cancel(existing)
                existing.cancel()
            }
        }
    }

    fun syncServiceState(context: Context, settings: SecuritySettingsState) {
        val hasUsage = hasUsageStatsPermission(context)
        val hasOverlay = hasOverlayPermission(context)
        val shouldRun = shouldRunService(settings, hasUsage)

        val intent = Intent(context, AppLockService::class.java)
        if (shouldRun) {
            if (!hasOverlay) {
                Log.w(TAG, "Starting AppLockService without SYSTEM_ALERT_WINDOW; Android 10+ may block overlay launches.")
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
                Log.i(TAG, "AppLockService start requested for ${settings.lockedAppPackages.size} locked app(s).")
            }.onFailure { err ->
                Log.w(TAG, "Failed to start AppLockService: ${err.javaClass.simpleName}: ${err.message}")
                // Schedule a retry (e.g., if Android 12–16 rejected background FGS start momentarily).
                scheduleWatchdogRestart(context, RETRY_WATCHDOG_DELAY_MS)
            }
        } else {
            cancelWatchdogRestart(context)
            Log.i(
                TAG,
                "AppLockService stopped/skipped (enabled=${settings.appLockServiceEnabled}, " +
                    "hasPin=${settings.hasPin}, lockedCount=${settings.lockedAppPackages.size}, usageAccess=$hasUsage)."
            )
            runCatching { context.stopService(intent) }
        }
    }
}
