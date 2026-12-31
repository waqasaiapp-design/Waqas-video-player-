package com.example.security

enum class VaultMediaType {
    PHOTO,
    VIDEO
}

data class VaultEntry(
    val id: String,
    val type: VaultMediaType,
    val originalName: String,
    val mimeType: String,
    val extension: String,
    val originalSizeBytes: Long,
    val encryptedFileName: String,
    val originalSha256: String,
    val addedAtMs: Long,
    val durationMs: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val originalUriString: String = "",
    val verifiedAtImport: Boolean = true,
    val originalRelativePath: String = ""
)

data class VaultImportProgress(
    val currentFileName: String = "",
    val completedCount: Int = 0,
    val totalCount: Int = 0,
    val fileFraction: Float = 0f,
    val statusLabel: String = ""
)

data class VaultImportResult(
    val imported: List<VaultEntry>,
    val failedNames: List<String>,
    val originalUrisReadyToDelete: List<String>,
    val skippedDuplicates: List<String> = emptyList(),
    val unresolvedOriginals: List<String> = emptyList()
)

data class UsageAccessDiagnostic(
    val hasUsageAccess: Boolean = false,
    val hasOverlayPermission: Boolean = false,
    val isSideloaded: Boolean = false,
    val installerPackage: String? = null,
    val sdkInt: Int = 0,
    val requiresRestrictedSettingsGuide: Boolean = false,
    val summaryMessage: String = ""
)

enum class RelockTimeoutOption(val seconds: Int, val label: String) {
    IMMEDIATELY(0, "Immediately"),
    SECONDS_30(30, "30 seconds"),
    MINUTE_1(60, "1 minute"),
    MINUTES_5(300, "5 minutes");

    companion object {
        fun fromSeconds(seconds: Int): RelockTimeoutOption {
            return entries.firstOrNull { it.seconds == seconds } ?: IMMEDIATELY
        }
    }
}

data class BiometricCapabilityStatus(
    val hasFingerprintHardware: Boolean = false,
    val hasFaceHardware: Boolean = false,
    val canAuthenticateStrong: Boolean = false,
    val canAuthenticateWeak: Boolean = false,
    val needsEnrollment: Boolean = false,
    val isFacePromptCompatible: Boolean = false,
    val isFingerprintReady: Boolean = false,
    val summaryMessage: String = "",
    val faceStatusMessage: String = "",
    val fingerprintStatusMessage: String = ""
) {
    val canUseAnyBiometric: Boolean
        get() = canAuthenticateStrong || canAuthenticateWeak
}

data class InstalledAppInfo(
    val packageName: String,
    val appName: String,
    val isSystemApp: Boolean,
    val isLocked: Boolean,
    val isPopularCategory: Boolean
)

enum class LockCenterSubScreen {
    HUB,
    PHOTO_VAULT,
    VIDEO_VAULT,
    APP_LOCK,
    BIOMETRICS,
    SECURITY_SETTINGS
}

data class SecuritySettingsState(
    val pinEnabled: Boolean = false,
    val hasPin: Boolean = false,
    val pinLength: Int = 4,
    val hasRecoveryCode: Boolean = false,
    val fingerprintEnabled: Boolean = false,
    val faceUnlockEnabled: Boolean = false,
    val appSelfLockEnabled: Boolean = false,
    val autoVaultLockEnabled: Boolean = true,
    val lockOnScreenOff: Boolean = true,
    val relockTimeoutSec: Int = 30,
    val appLockServiceEnabled: Boolean = false,
    val lockedAppPackages: Set<String> = emptySet(),
    val failedPinAttempts: Int = 0,
    val lockoutUntilEpochMs: Long = 0L
) {
    val relockTimeoutOption: RelockTimeoutOption
        get() = RelockTimeoutOption.fromSeconds(relockTimeoutSec)
}

object PopularAppPackages {
    val knownPackages: Set<String> = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b",
        "com.facebook.katana",
        "com.facebook.lite",
        "com.facebook.orca",
        "com.instagram.android",
        "com.zhiliaoapp.musically",
        "com.ss.android.ugc.trill",
        "com.google.android.youtube",
        "com.google.android.apps.photos",
        "com.android.gallery3d",
        "com.sec.android.gallery3d",
        "com.miui.gallery",
        "com.coloros.gallery3d",
        "com.vivo.gallery",
        "com.android.settings",
        "com.google.android.gm",
        "org.telegram.messenger",
        "com.snapchat.android"
    )
}
