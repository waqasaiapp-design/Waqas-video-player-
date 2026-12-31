package com.example.security

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.WaqasPlayerApp
import com.example.ui.screens.lockcenter.LockRecoveryDialog
import com.example.ui.screens.lockcenter.PremiumPinKeypad
import com.example.ui.screens.lockcenter.PulsingShieldBadge
import com.example.ui.theme.AzureBlue
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.SlateContainer
import com.example.ui.theme.WaqasPlayerTheme

/**
 * Native lock screen overlay shown when the user launches a protected app.
 * Pressing Back goes cleanly to the device Home screen to avoid lock loops.
 */
class AppLockOverlayActivity : FragmentActivity() {

    internal val targetPackageState = mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val initialTarget = intent?.getStringExtra(EXTRA_TARGET_PACKAGE).orEmpty()
        if (initialTarget.isBlank()) {
            finish()
            return
        }
        targetPackageState.value = initialTarget

        val prefs = (application as WaqasPlayerApp).container.securityPreferences
        val biometricCaps = BiometricAuthHelper.inspectCapabilities(this)

        setContent {
            WaqasPlayerTheme(themeMode = com.example.data.AppThemeMode.DARK) {
                val targetPackage = targetPackageState.value
                val appLabel = remember(targetPackage) {
                    runCatching {
                        val ai = packageManager.getApplicationInfo(targetPackage, 0)
                        packageManager.getApplicationLabel(ai).toString()
                    }.getOrDefault(targetPackage)
                }
                val state by prefs.stateFlow.collectAsStateWithLifecycle(initialValue = SecuritySettingsState())
                var statusError by remember(targetPackage) { mutableStateOf<String?>(null) }
                var showRecovery by remember(targetPackage) { mutableStateOf(false) }

                val biometricEnabled = (state.fingerprintEnabled && biometricCaps.isFingerprintReady) ||
                    (state.faceUnlockEnabled && biometricCaps.isFacePromptCompatible)

                fun triggerBiometric() {
                    val mode = when {
                        state.faceUnlockEnabled && biometricCaps.isFacePromptCompatible && !state.fingerprintEnabled ->
                            BiometricAuthHelper.PromptMode.FACE_PREFERRED
                        state.fingerprintEnabled && biometricCaps.isFingerprintReady && !state.faceUnlockEnabled ->
                            BiometricAuthHelper.PromptMode.FINGERPRINT_ONLY
                        else -> BiometricAuthHelper.PromptMode.ANY_ENABLED
                    }
                    BiometricAuthHelper.authenticate(
                        activity = this@AppLockOverlayActivity,
                        title = "Unlock $appLabel",
                        subtitle = "Protected by WAQAS Lock Center",
                        mode = mode
                    ) { outcome ->
                        when (outcome) {
                            BiometricAuthHelper.AuthOutcome.Success -> {
                                AppLockManager.markAppUnlocked(targetPackage)
                                finish()
                            }
                            is BiometricAuthHelper.AuthOutcome.FailedAttempt -> statusError = outcome.message
                            is BiometricAuthHelper.AuthOutcome.Error -> statusError = outcome.message
                            else -> Unit
                        }
                    }
                }

                LaunchedEffect(biometricEnabled, targetPackage) {
                    if (biometricEnabled) triggerBiometric()
                }

                BackHandler {
                    AppLockManager.clearOverlayLaunchThrottle(targetPackage)
                    val home = Intent(Intent.ACTION_MAIN).apply {
                        addCategory(Intent.CATEGORY_HOME)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(home)
                    finish()
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(ObsidianCanvas, SlateContainer.copy(alpha = 0.92f), ObsidianCanvas)
                            )
                        )
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(horizontal = 24.dp, vertical = 20.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        PulsingShieldBadge(size = 76.dp)
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = "$appLabel is Locked",
                            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                            color = ElectricCyan
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Authenticate to continue",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(18.dp))

                        PremiumPinKeypad(
                            pinLength = state.pinLength,
                            isSetupMode = false,
                            showBiometricButton = biometricEnabled,
                            isFacePreferred = state.faceUnlockEnabled && biometricCaps.isFacePromptCompatible,
                            lockoutUntilMs = state.lockoutUntilEpochMs,
                            externalError = statusError,
                            onBiometricClick = {
                                statusError = null
                                triggerBiometric()
                            },
                            onVerify = { pin ->
                                val ok = prefs.verifyPin(pin)
                                if (ok) {
                                    AppLockManager.markAppUnlocked(targetPackage)
                                    finish()
                                }
                                ok
                            },
                            onSetupComplete = {}
                        )

                        if (state.hasRecoveryCode) {
                            Spacer(modifier = Modifier.height(6.dp))
                            TextButton(onClick = { showRecovery = true }) {
                                Text("Forgot PIN? Use Recovery Code", color = AzureBlue)
                            }
                        }
                    }

                    if (showRecovery) {
                        LockRecoveryDialog(
                            onDismiss = { showRecovery = false },
                            onRecover = { code, newPin ->
                                val res = prefs.resetPinWithRecoveryCode(code, newPin)
                                if (res.isSuccess) {
                                    showRecovery = false
                                    AppLockManager.markAppUnlocked(targetPackage)
                                    finish()
                                }
                                res
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val nextTarget = intent.getStringExtra(EXTRA_TARGET_PACKAGE).orEmpty()
        if (nextTarget.isBlank()) {
            finish()
            return
        }
        targetPackageState.value = nextTarget
    }

    companion object {
        const val EXTRA_TARGET_PACKAGE = "extra_target_package"
    }
}
