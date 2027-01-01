package com.example.security

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.WaqasPlayerApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Restarts native App Lock protection after device reboot, app update, screen unlock,
 * or OS/OEM watchdog restart so user-selected locked apps remain protected persistently.
 */
class AppLockBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context?.applicationContext ?: return
        val action = intent?.action ?: return
        if (action !in SUPPORTED_ACTIONS) return

        val pendingResult = runCatching { goAsync() }.getOrNull()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                handleAction(ctx, action)
            } catch (err: Throwable) {
                Log.w(TAG, "Failed handling $action: ${err.javaClass.simpleName}: ${err.message}")
            } finally {
                runCatching { pendingResult?.finish() }
            }
        }
    }

    companion object {
        private const val TAG = "AppLockBootReceiver"
        const val ACTION_WATCHDOG_RESTART = "com.example.security.ACTION_WATCHDOG_RESTART"
        private const val ACTION_QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON"
        private const val ACTION_HTC_QUICKBOOT_POWERON = "com.htc.intent.action.QUICKBOOT_POWERON"

        val SUPPORTED_ACTIONS: Set<String> = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_USER_PRESENT,
            ACTION_QUICKBOOT_POWERON,
            ACTION_HTC_QUICKBOOT_POWERON,
            ACTION_WATCHDOG_RESTART
        )

        internal suspend fun handleAction(context: Context, action: String) {
            val app = context.applicationContext as? WaqasPlayerApp ?: return
            val state = app.container.securityPreferences.currentState()

            if (action == Intent.ACTION_USER_PRESENT && state.lockOnScreenOff && !AppLockService.isRunning.value) {
                // Only clear stale unlocks when the service wasn't already tracking the unlock transition.
                AppLockManager.clearTemporaryUnlocks()
            }

            if (AppLockManager.shouldRunService(context, state)) {
                Log.i(TAG, "Ensuring AppLockService is running for action=$action (${state.lockedAppPackages.size} locked apps).")
                AppLockManager.syncServiceState(context, state)
            } else {
                AppLockManager.cancelWatchdogRestart(context)
                Log.i(
                    TAG,
                    "AppLockService not needed for action=$action (enabled=${state.appLockServiceEnabled}, hasPin=${state.hasPin}, locked=${state.lockedAppPackages.size})."
                )
            }
        }
    }
}
