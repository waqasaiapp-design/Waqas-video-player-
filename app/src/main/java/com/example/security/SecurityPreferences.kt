package com.example.security

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.SettingsDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.securityDataStore by preferencesDataStore(name = "waqas_security_prefs")

class SecurityPreferences(
    private val context: Context,
    private val legacySettingsStore: SettingsDataStore? = null
) {
    private object Keys {
        val PIN_ENABLED = booleanPreferencesKey("pin_enabled")
        val PIN_HASH = stringPreferencesKey("pin_hash")
        val PIN_SALT = stringPreferencesKey("pin_salt")
        val PIN_ITERATIONS = intPreferencesKey("pin_iterations")
        val PIN_LENGTH = intPreferencesKey("pin_length")
        val RECOVERY_HASH = stringPreferencesKey("recovery_code_hash")
        val RECOVERY_SALT = stringPreferencesKey("recovery_code_salt")
        val FINGERPRINT_ENABLED = booleanPreferencesKey("fingerprint_enabled")
        val FACE_UNLOCK_ENABLED = booleanPreferencesKey("face_unlock_enabled")
        val APP_SELF_LOCK_ENABLED = booleanPreferencesKey("app_self_lock_enabled")
        val AUTO_VAULT_LOCK_ENABLED = booleanPreferencesKey("auto_vault_lock_enabled")
        val LOCK_ON_SCREEN_OFF = booleanPreferencesKey("lock_on_screen_off")
        val RELOCK_TIMEOUT_SEC = intPreferencesKey("relock_timeout_sec")
        val APP_LOCK_SERVICE_ENABLED = booleanPreferencesKey("app_lock_service_enabled")
        val LOCKED_APP_PACKAGES = stringSetPreferencesKey("locked_app_packages")
        val FAILED_PIN_ATTEMPTS = intPreferencesKey("failed_pin_attempts")
        val LOCKOUT_UNTIL_MS = longPreferencesKey("lockout_until_ms")
        val LAST_BACKGROUNDED_AT_MS = longPreferencesKey("last_backgrounded_at_ms")
    }

    val stateFlow: Flow<SecuritySettingsState> = context.securityDataStore.data.map { prefs ->
        val hasPin = !prefs[Keys.PIN_HASH].isNullOrBlank() && !prefs[Keys.PIN_SALT].isNullOrBlank()
        SecuritySettingsState(
            pinEnabled = if (hasPin) (prefs[Keys.PIN_ENABLED] ?: true) else false,
            hasPin = hasPin,
            pinLength = (prefs[Keys.PIN_LENGTH] ?: 4).coerceIn(4, 8),
            hasRecoveryCode = !prefs[Keys.RECOVERY_HASH].isNullOrBlank() && !prefs[Keys.RECOVERY_SALT].isNullOrBlank(),
            fingerprintEnabled = prefs[Keys.FINGERPRINT_ENABLED] ?: false,
            faceUnlockEnabled = prefs[Keys.FACE_UNLOCK_ENABLED] ?: false,
            appSelfLockEnabled = prefs[Keys.APP_SELF_LOCK_ENABLED] ?: false,
            autoVaultLockEnabled = prefs[Keys.AUTO_VAULT_LOCK_ENABLED] ?: true,
            lockOnScreenOff = prefs[Keys.LOCK_ON_SCREEN_OFF] ?: true,
            relockTimeoutSec = prefs[Keys.RELOCK_TIMEOUT_SEC] ?: 30,
            appLockServiceEnabled = prefs[Keys.APP_LOCK_SERVICE_ENABLED] ?: false,
            lockedAppPackages = prefs[Keys.LOCKED_APP_PACKAGES] ?: emptySet(),
            failedPinAttempts = prefs[Keys.FAILED_PIN_ATTEMPTS] ?: 0,
            lockoutUntilEpochMs = prefs[Keys.LOCKOUT_UNTIL_MS] ?: 0L
        )
    }

    suspend fun currentState(): SecuritySettingsState = stateFlow.first()

    /**
     * Migrates any legacy 4-digit PIN saved in SettingsDataStore transparently so existing
     * users never lose access to their Private Folder when upgrading to Lock Center.
     */
    suspend fun migrateLegacyPinIfNeeded() {
        val current = currentState()
        if (current.hasPin) return
        val legacy = legacySettingsStore ?: return
        val legacyData = legacy.readLegacyPinHashAndSalt() ?: return
        context.securityDataStore.edit { prefs ->
            if (prefs[Keys.PIN_HASH].isNullOrBlank()) {
                prefs[Keys.PIN_HASH] = legacyData.first
                prefs[Keys.PIN_SALT] = legacyData.second
                prefs[Keys.PIN_ITERATIONS] = SecurityCrypto.LEGACY_PIN_PBKDF2_ITERATIONS
                prefs[Keys.PIN_LENGTH] = 4
                prefs[Keys.PIN_ENABLED] = true
            }
        }
    }

    suspend fun saveNewPin(pin: String): String {
        val clean = pin.filter { it.isDigit() }
        require(clean.length in 4..8) { "PIN must be 4 to 8 digits." }
        val derived = SecurityCrypto.hashSecret(clean, SecurityCrypto.PIN_PBKDF2_ITERATIONS)
        val recoveryCode = SecurityCrypto.generateRecoveryCode()
        val normalizedRecovery = SecurityCrypto.normalizeRecoveryCode(recoveryCode)
        val recoveryDerived = SecurityCrypto.hashSecret(normalizedRecovery, SecurityCrypto.PIN_PBKDF2_ITERATIONS)

        context.securityDataStore.edit { prefs ->
            prefs[Keys.PIN_HASH] = derived.hashBase64
            prefs[Keys.PIN_SALT] = derived.saltBase64
            prefs[Keys.PIN_ITERATIONS] = derived.iterations
            prefs[Keys.PIN_LENGTH] = clean.length
            prefs[Keys.PIN_ENABLED] = true
            prefs[Keys.RECOVERY_HASH] = recoveryDerived.hashBase64
            prefs[Keys.RECOVERY_SALT] = recoveryDerived.saltBase64
            prefs[Keys.FAILED_PIN_ATTEMPTS] = 0
            prefs[Keys.LOCKOUT_UNTIL_MS] = 0L
        }
        return recoveryCode
    }

    suspend fun regenerateRecoveryCode(): String {
        val recoveryCode = SecurityCrypto.generateRecoveryCode()
        val normalized = SecurityCrypto.normalizeRecoveryCode(recoveryCode)
        val derived = SecurityCrypto.hashSecret(normalized, SecurityCrypto.PIN_PBKDF2_ITERATIONS)
        context.securityDataStore.edit { prefs ->
            prefs[Keys.RECOVERY_HASH] = derived.hashBase64
            prefs[Keys.RECOVERY_SALT] = derived.saltBase64
        }
        return recoveryCode
    }

    suspend fun verifyPin(pin: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        migrateLegacyPinIfNeeded()
        val prefs = context.securityDataStore.data.first()
        val lockoutUntil = prefs[Keys.LOCKOUT_UNTIL_MS] ?: 0L
        if (lockoutUntil > nowMs) return false

        val hash = prefs[Keys.PIN_HASH]
        val salt = prefs[Keys.PIN_SALT]
        val iterations = prefs[Keys.PIN_ITERATIONS] ?: SecurityCrypto.PIN_PBKDF2_ITERATIONS

        val ok = SecurityCrypto.verifySecret(pin, salt, hash, iterations)
        if (ok) {
            context.securityDataStore.edit { edit ->
                edit[Keys.FAILED_PIN_ATTEMPTS] = 0
                edit[Keys.LOCKOUT_UNTIL_MS] = 0L
                // Upgrade legacy 12,000-iteration hashes to 120,000 iterations transparently
                if (iterations < SecurityCrypto.PIN_PBKDF2_ITERATIONS) {
                    val upgraded = SecurityCrypto.hashSecret(pin, SecurityCrypto.PIN_PBKDF2_ITERATIONS)
                    edit[Keys.PIN_HASH] = upgraded.hashBase64
                    edit[Keys.PIN_SALT] = upgraded.saltBase64
                    edit[Keys.PIN_ITERATIONS] = upgraded.iterations
                }
            }
        } else {
            val attempts = (prefs[Keys.FAILED_PIN_ATTEMPTS] ?: 0) + 1
            val cooldownMs = computeLockoutCooldownMs(attempts)
            context.securityDataStore.edit { edit ->
                edit[Keys.FAILED_PIN_ATTEMPTS] = attempts
                if (cooldownMs > 0L) {
                    edit[Keys.LOCKOUT_UNTIL_MS] = nowMs + cooldownMs
                }
            }
        }
        return ok
    }

    suspend fun verifyRecoveryCode(rawCode: String): Boolean {
        val normalized = SecurityCrypto.normalizeRecoveryCode(rawCode)
        if (normalized.length < 8) return false
        val prefs = context.securityDataStore.data.first()
        return SecurityCrypto.verifySecret(
            candidate = normalized,
            saltBase64 = prefs[Keys.RECOVERY_SALT],
            hashBase64 = prefs[Keys.RECOVERY_HASH],
            iterations = SecurityCrypto.PIN_PBKDF2_ITERATIONS
        )
    }

    suspend fun resetPinWithRecoveryCode(rawCode: String, newPin: String): Result<String> {
        if (!verifyRecoveryCode(rawCode)) {
            return Result.failure(IllegalArgumentException("Recovery code does not match."))
        }
        val clean = newPin.filter { it.isDigit() }
        if (clean.length !in 4..8) {
            return Result.failure(IllegalArgumentException("New PIN must be 4 to 8 digits."))
        }
        val freshRecovery = saveNewPin(clean)
        return Result.success(freshRecovery)
    }

    suspend fun changePin(oldPin: String, newPin: String): Result<Unit> {
        if (!verifyPin(oldPin)) {
            return Result.failure(IllegalArgumentException("Current PIN is incorrect."))
        }
        val clean = newPin.filter { it.isDigit() }
        if (clean.length !in 4..8) {
            return Result.failure(IllegalArgumentException("New PIN must be 4 to 8 digits."))
        }
        val derived = SecurityCrypto.hashSecret(clean, SecurityCrypto.PIN_PBKDF2_ITERATIONS)
        context.securityDataStore.edit { prefs ->
            prefs[Keys.PIN_HASH] = derived.hashBase64
            prefs[Keys.PIN_SALT] = derived.saltBase64
            prefs[Keys.PIN_ITERATIONS] = derived.iterations
            prefs[Keys.PIN_LENGTH] = clean.length
            prefs[Keys.PIN_ENABLED] = true
            prefs[Keys.FAILED_PIN_ATTEMPTS] = 0
            prefs[Keys.LOCKOUT_UNTIL_MS] = 0L
        }
        return Result.success(Unit)
    }

    suspend fun setPinEnabled(enabled: Boolean) {
        context.securityDataStore.edit {
            it[Keys.PIN_ENABLED] = enabled
            if (!enabled) {
                it[Keys.APP_SELF_LOCK_ENABLED] = false
            }
        }
    }

    suspend fun setFingerprintEnabled(enabled: Boolean) {
        context.securityDataStore.edit { it[Keys.FINGERPRINT_ENABLED] = enabled }
    }

    suspend fun setFaceUnlockEnabled(enabled: Boolean) {
        context.securityDataStore.edit { it[Keys.FACE_UNLOCK_ENABLED] = enabled }
    }

    suspend fun setAppSelfLockEnabled(enabled: Boolean) {
        context.securityDataStore.edit { it[Keys.APP_SELF_LOCK_ENABLED] = enabled }
    }

    suspend fun setAutoVaultLockEnabled(enabled: Boolean) {
        context.securityDataStore.edit { it[Keys.AUTO_VAULT_LOCK_ENABLED] = enabled }
    }

    suspend fun setLockOnScreenOff(enabled: Boolean) {
        context.securityDataStore.edit { it[Keys.LOCK_ON_SCREEN_OFF] = enabled }
    }

    suspend fun setRelockTimeoutSec(seconds: Int) {
        context.securityDataStore.edit { it[Keys.RELOCK_TIMEOUT_SEC] = seconds.coerceAtLeast(0) }
    }

    suspend fun setAppLockServiceEnabled(enabled: Boolean) {
        context.securityDataStore.edit { it[Keys.APP_LOCK_SERVICE_ENABLED] = enabled }
    }

    suspend fun toggleLockedApp(packageName: String, locked: Boolean) {
        context.securityDataStore.edit { prefs ->
            val current = (prefs[Keys.LOCKED_APP_PACKAGES] ?: emptySet()).toMutableSet()
            if (locked) current.add(packageName) else current.remove(packageName)
            prefs[Keys.LOCKED_APP_PACKAGES] = current
        }
    }

    suspend fun markAppBackgrounded(timestampMs: Long = System.currentTimeMillis()) {
        context.securityDataStore.edit { it[Keys.LAST_BACKGROUNDED_AT_MS] = timestampMs }
    }

    suspend fun getLastBackgroundedAt(): Long {
        return context.securityDataStore.data.first()[Keys.LAST_BACKGROUNDED_AT_MS] ?: 0L
    }

    suspend fun clearLockout() {
        context.securityDataStore.edit {
            it[Keys.FAILED_PIN_ATTEMPTS] = 0
            it[Keys.LOCKOUT_UNTIL_MS] = 0L
        }
    }

    companion object {
        fun computeLockoutCooldownMs(failedAttempts: Int): Long {
            return when {
                failedAttempts < 5 -> 0L
                failedAttempts < 8 -> 30_000L
                failedAttempts < 12 -> 60_000L
                else -> 120_000L
            }
        }

        fun shouldRelock(lastBackgroundedAtMs: Long, nowMs: Long, timeoutSec: Int): Boolean {
            if (timeoutSec <= 0) return true
            if (lastBackgroundedAtMs <= 0L) return true
            return (nowMs - lastBackgroundedAtMs) >= timeoutSec * 1000L
        }

        fun remainingLockoutSeconds(lockoutUntilMs: Long, nowMs: Long = System.currentTimeMillis()): Int {
            if (lockoutUntilMs <= nowMs) return 0
            return (((lockoutUntilMs - nowMs) + 999L) / 1000L).toInt()
        }
    }
}
