package com.example.security

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * Real Android BiometricPrompt wrapper supporting BOTH registered Fingerprint AND eligible
 * system Face Unlock without ever storing biometric templates or faking camera recognition.
 */
object BiometricAuthHelper {

    enum class PromptMode {
        FINGERPRINT_ONLY,
        FACE_PREFERRED,
        ANY_ENABLED
    }

    sealed class AuthOutcome {
        data object Success : AuthOutcome()
        data object UsePinFallback : AuthOutcome()
        data object Cancelled : AuthOutcome()
        data class FailedAttempt(val message: String) : AuthOutcome()
        data class Error(val code: Int, val message: String, val isLockout: Boolean) : AuthOutcome()
    }

    fun inspectCapabilities(context: Context): BiometricCapabilityStatus {
        val pm = context.packageManager
        val hasFingerprintHw = pm.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)
        val hasFaceHw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            pm.hasSystemFeature(PackageManager.FEATURE_FACE)
        } else {
            false
        }

        val biometricManager = BiometricManager.from(context)
        val strongRes = biometricManager.canAuthenticate(BIOMETRIC_STRONG)
        val weakRes = biometricManager.canAuthenticate(BIOMETRIC_WEAK)

        val canStrong = strongRes == BiometricManager.BIOMETRIC_SUCCESS
        val canWeak = weakRes == BiometricManager.BIOMETRIC_SUCCESS
        val needsEnroll = strongRes == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ||
            weakRes == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED

        val fpReady = hasFingerprintHw && (canStrong || canWeak)
        val faceCompatible = hasFaceHw && (canStrong || canWeak)

        val fpMsg = when {
            !hasFingerprintHw -> "This phone does not have a fingerprint sensor."
            fpReady -> "Fingerprint sensor is ready and enrolled."
            needsEnroll -> "No fingerprint registered yet. Add one in Android Settings."
            else -> "Fingerprint authentication is currently unavailable on this device."
        }

        val faceMsg = when {
            !hasFaceHw -> "This phone does not expose Android biometric Face Unlock hardware. Use Fingerprint or PIN instead."
            faceCompatible && canStrong -> "Eligible biometric Face Unlock (Class 3) is ready via Android BiometricPrompt."
            faceCompatible && canWeak -> "Device Face Unlock (Class 2) is available via Android BiometricPrompt with PIN/fingerprint fallback."
            needsEnroll -> "Face hardware detected, but no face or biometric is enrolled. Register it in Android Settings."
            else -> "Face Unlock on this device is not compatible with Android BiometricPrompt. Use Fingerprint or PIN."
        }

        val summary = when {
            canStrong -> "Strong biometric protection is available."
            canWeak -> "Biometric unlock is available (PIN fallback enabled)."
            needsEnroll -> "Biometric hardware found — register a fingerprint or face in Settings."
            else -> "Biometric hardware unavailable. PIN protection remains active."
        }

        return BiometricCapabilityStatus(
            hasFingerprintHardware = hasFingerprintHw,
            hasFaceHardware = hasFaceHw,
            canAuthenticateStrong = canStrong,
            canAuthenticateWeak = canWeak,
            needsEnrollment = needsEnroll,
            isFacePromptCompatible = faceCompatible,
            isFingerprintReady = fpReady,
            summaryMessage = summary,
            faceStatusMessage = faceMsg,
            fingerprintStatusMessage = fpMsg
        )
    }

    fun openBiometricEnrollSettings(context: Context) {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(Settings.ACTION_BIOMETRIC_ENROLL).apply {
                putExtra(
                    Settings.EXTRA_BIOMETRIC_AUTHENTICATORS_ALLOWED,
                    BIOMETRIC_STRONG or BIOMETRIC_WEAK
                )
            }
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS)
        }.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
            .onFailure {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
    }

    fun authenticate(
        activity: FragmentActivity,
        title: String,
        subtitle: String,
        description: String? = null,
        mode: PromptMode,
        onOutcome: (AuthOutcome) -> Unit
    ) {
        val caps = inspectCapabilities(activity)
        val allowWeak = mode != PromptMode.FINGERPRINT_ONLY || !caps.canAuthenticateStrong
        val authenticators = if (allowWeak && caps.canAuthenticateWeak) {
            BIOMETRIC_WEAK
        } else {
            BIOMETRIC_STRONG
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                onOutcome(AuthOutcome.Success)
            }

            override fun onAuthenticationFailed() {
                onOutcome(AuthOutcome.FailedAttempt("Biometric not recognized. Try again or use PIN."))
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                when (errorCode) {
                    BiometricPrompt.ERROR_NEGATIVE_BUTTON -> onOutcome(AuthOutcome.UsePinFallback)
                    BiometricPrompt.ERROR_USER_CANCELED,
                    BiometricPrompt.ERROR_CANCELED -> onOutcome(AuthOutcome.Cancelled)
                    BiometricPrompt.ERROR_LOCKOUT,
                    BiometricPrompt.ERROR_LOCKOUT_PERMANENT -> onOutcome(
                        AuthOutcome.Error(errorCode, errString.toString(), isLockout = true)
                    )
                    else -> onOutcome(
                        AuthOutcome.Error(errorCode, errString.toString(), isLockout = false)
                    )
                }
            }
        }

        val prompt = BiometricPrompt(activity, executor, callback)
        val infoBuilder = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButtonText("Use PIN")
            .setAllowedAuthenticators(authenticators)
            .setConfirmationRequired(mode == PromptMode.FACE_PREFERRED)

        if (!description.isNullOrBlank()) {
            infoBuilder.setDescription(description)
        }

        runCatching {
            prompt.authenticate(infoBuilder.build())
        }.onFailure { err ->
            onOutcome(
                AuthOutcome.Error(
                    code = -1,
                    message = err.message ?: "Unable to start biometric prompt.",
                    isLockout = false
                )
            )
        }
    }
}
