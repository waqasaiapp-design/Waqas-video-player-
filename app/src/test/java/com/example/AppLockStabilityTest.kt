package com.example

import android.app.AlarmManager
import android.app.AppOpsManager
import android.app.Notification
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.graphics.drawable.VectorDrawable
import android.os.Process
import android.view.WindowManager
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import com.example.security.AppLockBootReceiver
import com.example.security.AppLockManager
import com.example.security.AppLockOverlayActivity
import com.example.security.AppLockService
import com.example.security.SecuritySettingsState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppLockStabilityTest {

    @Before
    fun setUp() {
        AppLockManager.clearTemporaryUnlocks()
    }

    @Test
    fun notificationLockIcon_isValidVectorDrawable() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val drawable = ContextCompat.getDrawable(context, R.drawable.ic_notif_lock)
        assertNotNull(drawable)
        assertTrue("Expected VectorDrawable for ic_notif_lock", drawable is VectorDrawable)
    }

    @Test
    fun ownPkgOverlayTransition_doesNotCauseInfiniteRelockLoopAtZeroTimeout() {
        val own = "com.aistudio.waqasplayer.wqsvdp"
        val launcher = "com.android.launcher3"
        val target = "com.whatsapp"
        val locked = setOf(target)

        // User opens WhatsApp -> must lock
        assertTrue(AppLockManager.shouldLockForegroundPackage(target, own, launcher, locked, 0, 1_000L))
        AppLockManager.updateLastObservedForeground(target, own, 0)

        // AppLockOverlayActivity appears in foreground (ownPkg) -> must NOT overwrite lastObservedForegroundPkg
        AppLockManager.updateLastObservedForeground(own, own, 0)

        // User enters PIN -> overlay marks WhatsApp unlocked and finishes
        AppLockManager.markAppUnlocked(target, nowMs = 2_000L)

        // Polling briefly sees ownPkg again as overlay animates away -> must NOT break unlock state
        AppLockManager.updateLastObservedForeground(own, own, 0)

        // User returns to WhatsApp -> must stay UNLOCKED (no infinite relock loop!)
        assertFalse(AppLockManager.shouldLockForegroundPackage(target, own, launcher, locked, 0, 2_500L))

        // Now user goes Home -> must clear immediate unlock and re-lock next time WhatsApp opens
        AppLockManager.updateLastObservedForeground(launcher, own, 0)
        assertTrue(AppLockManager.shouldLockForegroundPackage(target, own, launcher, locked, 0, 3_000L))
    }

    @Test
    fun overlayLaunchThrottle_preventsSpamAndClearsOnUnlockOrBack() {
        val target = "com.instagram.android"
        AppLockManager.recordOverlayLaunched(target, nowMs = 10_000L)

        assertTrue(AppLockManager.shouldThrottleOverlayLaunch(target, nowMs = 10_500L))
        assertFalse(AppLockManager.shouldThrottleOverlayLaunch("com.whatsapp", nowMs = 10_500L))
        assertFalse(AppLockManager.shouldThrottleOverlayLaunch(target, nowMs = 12_000L))

        // Unlocking clears throttle for that package immediately
        AppLockManager.markAppUnlocked(target, nowMs = 12_100L)
        assertFalse(AppLockManager.shouldThrottleOverlayLaunch(target, nowMs = 12_200L))

        // Clearing throttle on Back/Home press also works immediately
        AppLockManager.recordOverlayLaunched(target, nowMs = 20_000L)
        assertTrue(AppLockManager.shouldThrottleOverlayLaunch(target, nowMs = 20_300L))
        AppLockManager.clearOverlayLaunchThrottle(target)
        assertFalse(AppLockManager.shouldThrottleOverlayLaunch(target, nowMs = 20_300L))
    }

    @Test
    fun shouldAutoEnableAppLock_onlyWhenHasPinLockingAndCurrentlyOff() {
        assertTrue(AppLockManager.shouldAutoEnableAppLock(hasPin = true, currentlyEnabled = false, lockingApp = true))
        assertFalse(AppLockManager.shouldAutoEnableAppLock(hasPin = false, currentlyEnabled = false, lockingApp = true))
        assertFalse(AppLockManager.shouldAutoEnableAppLock(hasPin = true, currentlyEnabled = true, lockingApp = true))
        assertFalse(AppLockManager.shouldAutoEnableAppLock(hasPin = true, currentlyEnabled = false, lockingApp = false))
    }

    @Test
    fun overlayActivity_updatesTargetOnNewIntentAndDoesNotSetFlagSecure() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val launchIntent = Intent(context, AppLockOverlayActivity::class.java).apply {
            putExtra(AppLockOverlayActivity.EXTRA_TARGET_PACKAGE, "com.whatsapp")
        }
        val controller = Robolectric.buildActivity(AppLockOverlayActivity::class.java, launchIntent).create()
        val activity = controller.get()

        assertEquals("com.whatsapp", activity.targetPackageState.value)
        assertFalse(activity.isFinishing)
        val flags = activity.window.attributes.flags
        assertEquals(
            "AppLockOverlayActivity must not set FLAG_SECURE so screen capture / emulator never blacks out",
            0,
            flags and WindowManager.LayoutParams.FLAG_SECURE
        )

        // Reuse via singleInstance onNewIntent for a second locked app
        val secondIntent = Intent(context, AppLockOverlayActivity::class.java).apply {
            putExtra(AppLockOverlayActivity.EXTRA_TARGET_PACKAGE, "com.facebook.katana")
        }
        controller.newIntent(secondIntent)
        assertEquals("com.facebook.katana", activity.targetPackageState.value)
        assertFalse(activity.isFinishing)

        // Empty intent must finish safely
        val emptyIntent = Intent(context, AppLockOverlayActivity::class.java)
        controller.newIntent(emptyIntent)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun appLockService_notificationUsesVectorIconAndReportsOverlayHonesty() {
        val service = Robolectric.buildService(AppLockService::class.java).get()

        val activeNotif = service.buildNotification(lockedCount = 2, hasOverlayPermission = true)
        assertEquals(R.drawable.ic_notif_lock, activeNotif.smallIcon.resId)
        assertEquals(
            "Protecting 2 selected apps",
            activeNotif.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        )

        val missingOverlayNotif = service.buildNotification(lockedCount = 2, hasOverlayPermission = false)
        assertEquals(R.drawable.ic_notif_lock, missingOverlayNotif.smallIcon.resId)
        val text = missingOverlayNotif.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertTrue("Expected honest overlay warning text, got: $text", text.contains("Display Over Other Apps"))
    }

    @Test
    fun queryLatestForegroundPackage_handlesExtendedLookbackWindow() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        Shadows.shadowOf(appOps).setMode(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            context.packageName,
            AppOpsManager.MODE_ALLOWED
        )

        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val shadowUsm = Shadows.shadowOf(usm)
        val now = System.currentTimeMillis()
        // Simulate event 90 seconds ago (older than old 30s cutoff, well within new 180s lookback)
        val eventTime = now - 90_000L
        shadowUsm.addEvent(
            "com.whatsapp",
            eventTime,
            UsageEvents.Event.ACTIVITY_RESUMED
        )

        val detected = AppLockManager.queryLatestForegroundPackage(context)
        assertEquals("com.whatsapp", detected)
    }

    @Test
    fun bootReceiver_isRegisteredForBootUpdateAndUnlockBroadcasts() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager
        val actions = listOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_USER_PRESENT
        )
        actions.forEach { action ->
            val receivers = pm.queryBroadcastReceivers(Intent(action), 0)
            val found = receivers.any { it.activityInfo.name == AppLockBootReceiver::class.java.name }
            assertTrue("Expected AppLockBootReceiver registered for $action", found)
        }
    }

    @Test
    fun bootReceiver_startsServiceOnlyWhenAppLockEnabledAndPermitted() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<WaqasPlayerApp>()
        val shadowApp = Shadows.shadowOf(app)
        val appOps = app.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        Shadows.shadowOf(appOps).setMode(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            app.packageName,
            AppOpsManager.MODE_ALLOWED
        )
        val prefs = app.container.securityPreferences

        // Case 1: Disabled -> must NOT start service
        prefs.setAppLockServiceEnabled(false)
        shadowApp.clearStartedServices()
        AppLockBootReceiver.handleAction(app, Intent.ACTION_BOOT_COMPLETED)
        assertNull(shadowApp.nextStartedService)

        // Case 2: PIN set + locked app + enabled -> MUST start AppLockService on reboot
        prefs.saveNewPin("1234")
        prefs.toggleLockedApp("com.whatsapp", true)
        prefs.setAppLockServiceEnabled(true)
        shadowApp.clearStartedServices()
        AppLockBootReceiver.handleAction(app, Intent.ACTION_BOOT_COMPLETED)
        val started = shadowApp.nextStartedService
        assertNotNull("Expected AppLockService to start on BOOT_COMPLETED", started)
        assertEquals(AppLockService::class.java.name, started.component?.className)
    }

    @Test
    fun watchdogAlarm_schedulesAndCancelsCleanly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val shadowAlarm = Shadows.shadowOf(alarmManager)

        AppLockManager.cancelWatchdogRestart(context)
        val scheduled = AppLockManager.scheduleWatchdogRestart(context, delayMs = 4_000L)
        assertTrue(scheduled)
        assertEquals(1, shadowAlarm.scheduledAlarms.size)

        AppLockManager.cancelWatchdogRestart(context)
        assertEquals(0, shadowAlarm.scheduledAlarms.size)
    }

    @Test
    fun shouldRestartOnDestroy_respectsIntentionalStopAndLoadedState() {
        val enabledState = SecuritySettingsState(
            hasPin = true,
            appLockServiceEnabled = true,
            lockedAppPackages = setOf("com.whatsapp")
        )
        assertTrue(AppLockManager.shouldRestartOnDestroy(false, true, enabledState))
        assertFalse(AppLockManager.shouldRestartOnDestroy(true, true, enabledState))
        assertFalse(AppLockManager.shouldRestartOnDestroy(false, false, enabledState))
        assertFalse(AppLockManager.shouldRestartOnDestroy(false, true, enabledState.copy(appLockServiceEnabled = false)))
        assertFalse(AppLockManager.shouldRestartOnDestroy(false, true, enabledState.copy(lockedAppPackages = emptySet())))
    }

    @Test
    fun screenTransitionAndUsageDenialGuards_behaveCorrectly() {
        assertTrue(AppLockManager.shouldClearUnlocksOnScreenTransition(false, true, true))
        assertFalse(AppLockManager.shouldClearUnlocksOnScreenTransition(true, true, true))
        assertFalse(AppLockManager.shouldClearUnlocksOnScreenTransition(false, false, true))
        assertFalse(AppLockManager.shouldClearUnlocksOnScreenTransition(false, true, false))

        assertFalse(AppLockService.shouldStopForUsageRevocation(1))
        assertFalse(AppLockService.shouldStopForUsageRevocation(AppLockService.MAX_CONSECUTIVE_USAGE_DENIALS - 1))
        assertTrue(AppLockService.shouldStopForUsageRevocation(AppLockService.MAX_CONSECUTIVE_USAGE_DENIALS))
    }

    @Test
    fun appLockService_returnsStartSticky() {
        val service = Robolectric.buildService(AppLockService::class.java).get()
        val result = service.onStartCommand(Intent(service, AppLockService::class.java), 0, 1)
        assertEquals(Service.START_STICKY, result)
    }
}
