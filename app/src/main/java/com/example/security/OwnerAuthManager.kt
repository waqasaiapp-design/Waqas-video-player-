package com.example.security

import org.json.JSONObject
import java.io.File
import javax.crypto.SecretKey

/**
 * Permanent Owner Authentication Core for WAQAS VIDEO PLAYER.
 *
 * Security design:
 * - Stores ONLY a precomputed salted PBKDF2-HMAC-SHA256 verifier (120,000 iterations, 256-bit key).
 *   The plaintext owner password is never stored in source files, UI resources, logs, analytics,
 *   DataStore, or APK bytecode.
 * - Uses constant-time comparison via [SecurityCrypto.verifySecret] (`MessageDigest.isEqual`).
 * - Persists failed-attempt counters, lockout cooldown timestamps, and relock timestamps inside a
 *   dedicated file sealed with Android Keystore AES-256-GCM authenticated encryption.
 * - If the sealed state file is altered or corrupted, authentication stays safely locked,
 *   a tamper flag is raised, and a protective cooldown is applied while preserving the permanent
 *   owner verifier.
 * - Intentionally provides NO change-password, remove-password, disable-lock, or ordinary reset API.
 */
data class OwnerAuthState(
    val failedAttempts: Int = 0,
    val lockoutUntilEpochMs: Long = 0L,
    val lastBackgroundedAtMs: Long = 0L,
    val lastUnlockedAtMs: Long = 0L,
    val credentialVersion: Int = OwnerAuthManager.OWNER_CREDENTIAL_VERSION,
    val tamperDetected: Boolean = false
)

sealed class OwnerVerifyResult {
    data object Success : OwnerVerifyResult()
    data class LockedOut(val remainingSeconds: Int) : OwnerVerifyResult()
    data class InvalidPassword(
        val failedAttempts: Int,
        val lockoutSeconds: Int
    ) : OwnerVerifyResult()
}

class OwnerAuthManager(
    private val stateFile: File,
    private val secretKeyProvider: () -> SecretKey = { SecurityCrypto.getOrCreateKeystoreMasterKey() },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val saltBase64: String = OWNER_SALT_BASE64,
    private val hashBase64: String = OWNER_HASH_BASE64,
    private val iterations: Int = OWNER_PBKDF2_ITERATIONS
) {

    @Synchronized
    fun loadState(): OwnerAuthState {
        if (!stateFile.exists()) {
            return OwnerAuthState(credentialVersion = OWNER_CREDENTIAL_VERSION)
        }
        return runCatching {
            val encrypted = stateFile.readBytes()
            val plain = SecurityCrypto.decryptSmallBytes(encrypted, secretKeyProvider())
            val json = JSONObject(String(plain, Charsets.UTF_8))
            val storedVersion = json.optInt("credentialVersion", OWNER_CREDENTIAL_VERSION)
            // Credential verifier is permanent and never downgraded or replaced across updates.
            OwnerAuthState(
                failedAttempts = json.optInt("failedAttempts", 0).coerceAtLeast(0),
                lockoutUntilEpochMs = json.optLong("lockoutUntilEpochMs", 0L).coerceAtLeast(0L),
                lastBackgroundedAtMs = json.optLong("lastBackgroundedAtMs", 0L).coerceAtLeast(0L),
                lastUnlockedAtMs = json.optLong("lastUnlockedAtMs", 0L).coerceAtLeast(0L),
                credentialVersion = maxOf(storedVersion, OWNER_CREDENTIAL_VERSION),
                tamperDetected = json.optBoolean("tamperDetected", false)
            )
        }.getOrElse {
            // Seal verification failed — treat as tamper event, keep locked, apply protective delay.
            val now = clockMs()
            val safeState = OwnerAuthState(
                failedAttempts = TAMPER_MIN_FAILED_ATTEMPTS,
                lockoutUntilEpochMs = now + TAMPER_LOCKOUT_MS,
                lastBackgroundedAtMs = now,
                lastUnlockedAtMs = 0L,
                credentialVersion = OWNER_CREDENTIAL_VERSION,
                tamperDetected = true
            )
            persistState(safeState)
            safeState
        }
    }

    @Synchronized
    fun verifyPassword(candidate: String): Pair<OwnerVerifyResult, OwnerAuthState> {
        val now = clockMs()
        val current = loadState()
        val remaining = remainingLockoutSeconds(current.lockoutUntilEpochMs, now)
        if (remaining > 0) {
            return OwnerVerifyResult.LockedOut(remaining) to current
        }

        val ok = SecurityCrypto.verifySecret(
            candidate = candidate,
            saltBase64 = saltBase64,
            hashBase64 = hashBase64,
            iterations = iterations
        )
        return if (ok) {
            val updated = OwnerAuthState(
                failedAttempts = 0,
                lockoutUntilEpochMs = 0L,
                lastBackgroundedAtMs = 0L,
                lastUnlockedAtMs = now,
                credentialVersion = OWNER_CREDENTIAL_VERSION,
                tamperDetected = false
            )
            persistState(updated)
            OwnerVerifyResult.Success to updated
        } else {
            val attempts = current.failedAttempts + 1
            val cooldownMs = computeLockoutCooldownMs(attempts)
            val updated = current.copy(
                failedAttempts = attempts,
                lockoutUntilEpochMs = if (cooldownMs > 0L) now + cooldownMs else 0L
            )
            persistState(updated)
            val lockoutSec = remainingLockoutSeconds(updated.lockoutUntilEpochMs, now)
            OwnerVerifyResult.InvalidPassword(
                failedAttempts = attempts,
                lockoutSeconds = lockoutSec
            ) to updated
        }
    }

    @Synchronized
    fun recordBiometricUnlock(): Pair<Boolean, OwnerAuthState> {
        val now = clockMs()
        val current = loadState()
        if (remainingLockoutSeconds(current.lockoutUntilEpochMs, now) > 0) {
            return false to current
        }
        val updated = current.copy(
            failedAttempts = 0,
            lockoutUntilEpochMs = 0L,
            lastBackgroundedAtMs = 0L,
            lastUnlockedAtMs = now,
            tamperDetected = false
        )
        persistState(updated)
        return true to updated
    }

    @Synchronized
    fun markLocked(reasonTimestampMs: Long = clockMs()): OwnerAuthState {
        val current = loadState()
        val updated = current.copy(lastBackgroundedAtMs = reasonTimestampMs)
        persistState(updated)
        return updated
    }

    @Synchronized
    fun remainingLockoutSecondsNow(): Int {
        val current = loadState()
        return remainingLockoutSeconds(current.lockoutUntilEpochMs, clockMs())
    }

    @Synchronized
    private fun persistState(state: OwnerAuthState) {
        runCatching {
            stateFile.parentFile?.mkdirs()
            val json = JSONObject().apply {
                put("failedAttempts", state.failedAttempts)
                put("lockoutUntilEpochMs", state.lockoutUntilEpochMs)
                put("lastBackgroundedAtMs", state.lastBackgroundedAtMs)
                put("lastUnlockedAtMs", state.lastUnlockedAtMs)
                put("credentialVersion", OWNER_CREDENTIAL_VERSION)
                put("tamperDetected", state.tamperDetected)
            }
            val encrypted = SecurityCrypto.encryptSmallBytes(
                json.toString().toByteArray(Charsets.UTF_8),
                secretKeyProvider()
            )
            val tempFile = File(stateFile.parentFile, "${stateFile.name}.tmp")
            tempFile.writeBytes(encrypted)
            if (!tempFile.renameTo(stateFile)) {
                stateFile.writeBytes(encrypted)
                tempFile.delete()
            }
        }
    }

    companion object {
        const val STATE_FILE_NAME = "waqas_owner_auth_state.bin"
        const val OWNER_CREDENTIAL_VERSION = 1
        const val OWNER_PBKDF2_ITERATIONS = 120_000
        private const val TAMPER_MIN_FAILED_ATTEMPTS = 5
        private const val TAMPER_LOCKOUT_MS = 30_000L

        // Precomputed salted PBKDF2-HMAC-SHA256 verifier (no plaintext password stored anywhere).
        private const val OWNER_SALT_BASE64 = "ixEMv78bhh4SJLERTn40Kw=="
        private const val OWNER_HASH_BASE64 = "nMOaMHZweHdJmhJ5mP7Bu9WCq2T9dWUgp+N95BriNG0="

        fun computeLockoutCooldownMs(failedAttempts: Int): Long {
            return when {
                failedAttempts < 3 -> 0L
                failedAttempts < 5 -> 5_000L
                failedAttempts < 8 -> 30_000L
                failedAttempts < 12 -> 60_000L
                else -> 120_000L
            }
        }

        fun remainingLockoutSeconds(lockoutUntilEpochMs: Long, nowMs: Long = System.currentTimeMillis()): Int {
            if (lockoutUntilEpochMs <= nowMs) return 0
            return (((lockoutUntilEpochMs - nowMs) + 999L) / 1000L).toInt()
        }

        /**
         * Determines whether the app must require owner authentication on lifecycle entry.
         * Whole-app lock ALWAYS locks on cold start, background return, and screen-off events.
         */
        fun shouldRequireUnlockOnResume(
            currentlyLocked: Boolean,
            wasBackgrounded: Boolean,
            screenTurnedOff: Boolean
        ): Boolean = currentlyLocked || wasBackgrounded || screenTurnedOff

        /**
         * Checks whether biometric unlock is genuinely eligible based on hardware capability,
         * enrollment, and owner preference — never enables unavailable sensors.
         */
        fun canUseFingerprintUnlock(
            caps: BiometricCapabilityStatus,
            userPrefEnabled: Boolean
        ): Boolean = userPrefEnabled && caps.hasFingerprintHardware && caps.isFingerprintReady

        fun canUseFaceUnlock(
            caps: BiometricCapabilityStatus,
            userPrefEnabled: Boolean
        ): Boolean = userPrefEnabled && caps.hasFaceHardware && caps.isFacePromptCompatible

        fun defaultStateFile(filesDir: File): File = File(filesDir, STATE_FILE_NAME)
    }
}
