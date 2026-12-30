package com.example.security

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import androidx.core.content.ContextCompat
import java.util.concurrent.ConcurrentHashMap

/**
 * Native App Lock state coordinator:
 * - Permission checks & Settings navigation (Usage Access, Overlay)
 * - Real installed app discovery with popular app categorization
 * - Loop-safe temporary unlock tracking & screen-off relocking
 */
object AppLockManager {

    private val temporaryUnlocks = ConcurrentHashMap<String, Long>()
    @Volatile private var settingsGraceUntilMs: Long = 0L
    @Volatile private var lastObservedForegroundPkg: String? = null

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
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(intent); true }.getOrDefault(false)
    }

    fun grantSettingsGracePeriod(durationMs: Long = 20_000L) {
        settingsGraceUntilMs = System.currentTimeMillis() + durationMs
    }

    fun isSettingsGraceActive(nowMs: Long = System.currentTimeMillis()): Boolean {
        return nowMs < settingsGraceUntilMs
    }

    fun markAppUnlocked(packageName: String, nowMs: Long = System.currentTimeMillis()) {
        temporaryUnlocks[packageName] = nowMs
    }

    fun clearTemporaryUnlocks() {
        temporaryUnlocks.clear()
        lastObservedForegroundPkg = null
    }

    fun clearUnlockForPackage(packageName: String) {
        temporaryUnlocks.remove(packageName)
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
        val prev = lastObservedForegroundPkg
        if (prev != null && prev != pkg && pkg != ownPkg) {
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

    fun queryLatestForegroundPackage(context: Context, lookbackMs: Long = 30_000L): String? {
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
                if (isForeground && event.timeStamp >= latestTime) {
                    latestTime = event.timeStamp
                    latestPkg = event.packageName
                }
            }
            latestPkg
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

    fun syncServiceState(context: Context, settings: SecuritySettingsState) {
        val shouldRun = settings.appLockServiceEnabled &&
            settings.hasPin &&
            settings.lockedAppPackages.isNotEmpty() &&
            hasUsageStatsPermission(context)

        val intent = Intent(context, AppLockService::class.java)
        if (shouldRun) {
            runCatching { ContextCompat.startForegroundService(context, intent) }
        } else {
            runCatching { context.stopService(intent) }
        }
    }
}
