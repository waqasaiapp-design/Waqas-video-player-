package com.example.security

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class LockCenterUiState(
    val subScreen: LockCenterSubScreen = LockCenterSubScreen.HUB,
    val isVaultUnlocked: Boolean = false,
    val isAppSelfLocked: Boolean = false,
    val biometricCaps: BiometricCapabilityStatus = BiometricCapabilityStatus(),
    val hasUsageAccess: Boolean = false,
    val hasOverlayPermission: Boolean = false,
    val usageDiagnostic: UsageAccessDiagnostic = UsageAccessDiagnostic(),
    val isAppLockServiceRunning: Boolean = false,
    val installedApps: List<InstalledAppInfo> = emptyList(),
    val isLoadingApps: Boolean = false,
    val importProgress: VaultImportProgress? = null,
    val pendingOriginalDeleteUris: List<String> = emptyList(),
    val pendingUnresolvedOriginalNames: List<String> = emptyList(),
    val entriesStillInGallery: Set<String> = emptySet(),
    val statusMessage: String? = null,
    val freshlyGeneratedRecoveryCode: String? = null
)

class LockCenterViewModel(
    application: Application,
    val securityPreferences: SecurityPreferences,
    val vaultRepository: VaultRepository
) : AndroidViewModel(application) {

    private val appContext = application.applicationContext

    val settingsState: StateFlow<SecuritySettingsState> = securityPreferences.stateFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = SecuritySettingsState()
    )

    val vaultPhotos: StateFlow<List<VaultEntry>> = vaultRepository.entries
        .map { list -> list.filter { it.type == VaultMediaType.PHOTO } }
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val vaultVideos: StateFlow<List<VaultEntry>> = vaultRepository.entries
        .map { list -> list.filter { it.type == VaultMediaType.VIDEO } }
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    private val _uiState = MutableStateFlow(LockCenterUiState())
    val uiState: StateFlow<LockCenterUiState> = _uiState.asStateFlow()

    @Volatile
    var onMediaRestoredToGallery: ((VaultMediaType) -> Unit)? = null

    init {
        viewModelScope.launch {
            AppLockService.isRunning.collect { running ->
                _uiState.update { it.copy(isAppLockServiceRunning = running) }
            }
        }
        viewModelScope.launch {
            vaultRepository.entries.collect { list ->
                refreshGalleryPresenceInternal(list)
            }
        }
        viewModelScope.launch {
            securityPreferences.migrateLegacyPinIfNeeded()
            vaultRepository.initializeAndLoad()
            val current = securityPreferences.currentState()
            if (current.appSelfLockEnabled && current.hasPin) {
                _uiState.update { it.copy(isAppSelfLocked = true) }
            }
            refreshSystemStatuses()
            AppLockManager.syncServiceState(appContext, current)
        }
    }

    fun refreshSystemStatuses() {
        val caps = BiometricAuthHelper.inspectCapabilities(appContext)
        val diag = AppLockManager.inspectUsageAccess(appContext)
        _uiState.update {
            it.copy(
                biometricCaps = caps,
                hasUsageAccess = diag.hasUsageAccess,
                hasOverlayPermission = diag.hasOverlayPermission,
                usageDiagnostic = diag,
                isAppLockServiceRunning = AppLockService.isRunning.value
            )
        }
        viewModelScope.launch {
            val persisted = securityPreferences.currentState()
            AppLockManager.syncServiceState(appContext, persisted)
        }
    }

    fun navigateTo(sub: LockCenterSubScreen) {
        _uiState.update { it.copy(subScreen = sub) }
        if (sub == LockCenterSubScreen.APP_LOCK) {
            loadInstalledApps()
            refreshSystemStatuses()
        } else if (sub == LockCenterSubScreen.BIOMETRICS || sub == LockCenterSubScreen.SECURITY_SETTINGS) {
            refreshSystemStatuses()
        } else if (sub == LockCenterSubScreen.VIDEO_VAULT || sub == LockCenterSubScreen.PHOTO_VAULT) {
            refreshGalleryPresence()
        }
    }

    fun navigateBackToHub() {
        _uiState.update { it.copy(subScreen = LockCenterSubScreen.HUB) }
    }

    fun unlockVault() {
        _uiState.update { it.copy(isVaultUnlocked = true) }
    }

    fun lockVaultNow() {
        vaultRepository.clearPlaybackTempFiles()
        _uiState.update { it.copy(isVaultUnlocked = false, subScreen = LockCenterSubScreen.HUB) }
    }

    fun unlockAppSelf() {
        _uiState.update { it.copy(isAppSelfLocked = false) }
    }

    fun lockAppSelfNow() {
        val state = settingsState.value
        if (state.hasPin && state.pinEnabled) {
            vaultRepository.clearPlaybackTempFiles()
            _uiState.update { it.copy(isAppSelfLocked = true, isVaultUnlocked = false) }
        }
    }

    fun onAppBackgrounded() {
        viewModelScope.launch {
            val state = settingsState.value
            securityPreferences.markAppBackgrounded(System.currentTimeMillis())
            if (state.autoVaultLockEnabled && state.relockTimeoutSec == 0) {
                vaultRepository.clearPlaybackTempFiles()
                _uiState.update { it.copy(isVaultUnlocked = false) }
            }
        }
    }

    fun onAppResumed() {
        refreshSystemStatuses()
        viewModelScope.launch {
            val state = settingsState.value
            val lastBg = securityPreferences.getLastBackgroundedAt()
            val now = System.currentTimeMillis()
            if (lastBg > 0L && SecurityPreferences.shouldRelock(lastBg, now, state.relockTimeoutSec)) {
                if (state.appSelfLockEnabled && state.hasPin && state.pinEnabled) {
                    _uiState.update { it.copy(isAppSelfLocked = true) }
                }
                if (state.autoVaultLockEnabled && state.hasPin && state.pinEnabled) {
                    vaultRepository.clearPlaybackTempFiles()
                    _uiState.update { it.copy(isVaultUnlocked = false) }
                }
            }
        }
    }

    fun onScreenTurnedOff() {
        val state = settingsState.value
        if (state.lockOnScreenOff) {
            AppLockManager.clearTemporaryUnlocks()
            vaultRepository.clearPlaybackTempFiles()
            _uiState.update {
                it.copy(
                    isVaultUnlocked = if (state.autoVaultLockEnabled) false else it.isVaultUnlocked,
                    isAppSelfLocked = if (state.appSelfLockEnabled && state.hasPin && state.pinEnabled) true else it.isAppSelfLocked
                )
            }
        }
    }

    fun setupNewPin(pin: String) {
        viewModelScope.launch {
            runCatching {
                securityPreferences.saveNewPin(pin)
            }.onSuccess { recoveryCode ->
                val updated = securityPreferences.currentState()
                if (updated.lockedAppPackages.isNotEmpty() && !updated.appLockServiceEnabled) {
                    securityPreferences.setAppLockServiceEnabled(true)
                }
                AppLockManager.syncServiceState(appContext, securityPreferences.currentState())
                _uiState.update {
                    it.copy(
                        isVaultUnlocked = true,
                        freshlyGeneratedRecoveryCode = recoveryCode,
                        statusMessage = "PIN saved securely. Store your recovery code safely."
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(statusMessage = err.message ?: "Unable to save PIN.") }
            }
        }
    }

    suspend fun verifyPin(pin: String): Boolean {
        val ok = securityPreferences.verifyPin(pin)
        if (ok) {
            _uiState.update { it.copy(isVaultUnlocked = true) }
        }
        return ok
    }

    suspend fun changePin(oldPin: String, newPin: String): Result<Unit> {
        return securityPreferences.changePin(oldPin, newPin).onSuccess {
            _uiState.update { it.copy(statusMessage = "PIN changed successfully.") }
        }
    }

    suspend fun resetPinWithRecovery(code: String, newPin: String): Result<String> {
        return securityPreferences.resetPinWithRecoveryCode(code, newPin).onSuccess { freshCode ->
            _uiState.update {
                it.copy(
                    isVaultUnlocked = true,
                    isAppSelfLocked = false,
                    freshlyGeneratedRecoveryCode = freshCode,
                    statusMessage = "PIN reset! Save your new recovery code."
                )
            }
        }
    }

    fun regenerateRecoveryCode() {
        viewModelScope.launch {
            val code = securityPreferences.regenerateRecoveryCode()
            _uiState.update {
                it.copy(
                    freshlyGeneratedRecoveryCode = code,
                    statusMessage = "New recovery code generated."
                )
            }
        }
    }

    fun dismissRecoveryCodeBanner() {
        _uiState.update { it.copy(freshlyGeneratedRecoveryCode = null) }
    }

    fun setPinEnabled(enabled: Boolean) {
        viewModelScope.launch { securityPreferences.setPinEnabled(enabled) }
    }

    fun setFingerprintEnabled(enabled: Boolean) {
        viewModelScope.launch {
            securityPreferences.setFingerprintEnabled(enabled)
            _uiState.update {
                it.copy(statusMessage = if (enabled) "Fingerprint unlock enabled." else "Fingerprint unlock disabled.")
            }
        }
    }

    fun setFaceUnlockEnabled(enabled: Boolean) {
        viewModelScope.launch {
            securityPreferences.setFaceUnlockEnabled(enabled)
            _uiState.update {
                it.copy(statusMessage = if (enabled) "Face Unlock preference enabled." else "Face Unlock disabled.")
            }
        }
    }

    fun setAppSelfLockEnabled(enabled: Boolean) {
        viewModelScope.launch {
            if (enabled && !settingsState.value.hasPin) {
                _uiState.update { it.copy(statusMessage = "Create a PIN first to lock WAQAS VIDEO PLAYER.") }
                return@launch
            }
            securityPreferences.setAppSelfLockEnabled(enabled)
        }
    }

    fun setAutoVaultLockEnabled(enabled: Boolean) {
        viewModelScope.launch { securityPreferences.setAutoVaultLockEnabled(enabled) }
    }

    fun setLockOnScreenOff(enabled: Boolean) {
        viewModelScope.launch { securityPreferences.setLockOnScreenOff(enabled) }
    }

    fun setRelockTimeoutSec(seconds: Int) {
        viewModelScope.launch { securityPreferences.setRelockTimeoutSec(seconds) }
    }

    fun setAppLockServiceEnabled(enabled: Boolean) {
        viewModelScope.launch {
            if (enabled && !settingsState.value.hasPin) {
                _uiState.update { it.copy(statusMessage = "Set up a PIN before enabling App Lock.") }
                return@launch
            }
            securityPreferences.setAppLockServiceEnabled(enabled)
            val current = securityPreferences.currentState()
            val diag = AppLockManager.inspectUsageAccess(appContext)
            _uiState.update {
                it.copy(
                    hasUsageAccess = diag.hasUsageAccess,
                    hasOverlayPermission = diag.hasOverlayPermission,
                    usageDiagnostic = diag
                )
            }
            AppLockManager.syncServiceState(appContext, current)
            if (enabled) {
                val msg = when {
                    !diag.hasUsageAccess && !diag.hasOverlayPermission ->
                        "Grant Usage Access & Display Over Other Apps to lock apps."
                    !diag.hasUsageAccess ->
                        "Grant Usage Access to monitor locked apps."
                    !diag.hasOverlayPermission ->
                        "Enable Display Over Other Apps so Android 10–16 allows the lock screen."
                    current.lockedAppPackages.isEmpty() ->
                        "Select at least one app below to lock."
                    else -> "App Lock protection enabled."
                }
                _uiState.update { it.copy(statusMessage = msg) }
            }
        }
    }

    fun loadInstalledApps() {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isLoadingApps = true) }
            val locked = settingsState.value.lockedAppPackages
            val list = AppLockManager.loadInstalledApps(appContext, locked)
            _uiState.update { it.copy(installedApps = list, isLoadingApps = false) }
        }
    }

    fun toggleLockedApp(packageName: String, locked: Boolean) {
        viewModelScope.launch {
            val before = securityPreferences.currentState()
            if (locked && !before.hasPin) {
                _uiState.update { it.copy(statusMessage = "Create a Lock Center PIN first to lock apps.") }
                return@launch
            }
            securityPreferences.toggleLockedApp(packageName, locked)
            if (!locked) {
                AppLockManager.clearUnlockForPackage(packageName)
            } else if (AppLockManager.shouldAutoEnableAppLock(
                    hasPin = before.hasPin,
                    currentlyEnabled = before.appLockServiceEnabled,
                    lockingApp = true
                )
            ) {
                securityPreferences.setAppLockServiceEnabled(true)
            }
            val updatedSettings = securityPreferences.currentState()
            val diag = AppLockManager.inspectUsageAccess(appContext)
            val updatedApps = _uiState.value.installedApps.map {
                if (it.packageName == packageName) it.copy(isLocked = locked) else it
            }.sortedWith(
                compareByDescending<InstalledAppInfo> { it.isLocked }
                    .thenByDescending { it.isPopularCategory }
                    .thenBy { it.appName.lowercase() }
            )
            val msg = if (locked) {
                when {
                    !diag.hasUsageAccess && !diag.hasOverlayPermission ->
                        "App added. Grant Usage Access & Display Over Other Apps to lock it."
                    !diag.hasUsageAccess ->
                        "App added. Grant Usage Access to activate App Lock."
                    !diag.hasOverlayPermission ->
                        "App added. Enable Display Over Other Apps so the lock screen opens."
                    else -> "App Lock active for selected app."
                }
            } else {
                "App unlocked."
            }
            _uiState.update {
                it.copy(
                    installedApps = updatedApps,
                    hasUsageAccess = diag.hasUsageAccess,
                    hasOverlayPermission = diag.hasOverlayPermission,
                    usageDiagnostic = diag,
                    statusMessage = msg
                )
            }
            AppLockManager.syncServiceState(appContext, updatedSettings)
        }
    }

    fun importMedia(uris: List<Uri>, type: VaultMediaType) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    importProgress = VaultImportProgress(
                        currentFileName = "",
                        completedCount = 0,
                        totalCount = uris.size,
                        fileFraction = 0f,
                        statusLabel = "Preparing encrypted import…"
                    )
                )
            }
            val result = vaultRepository.importMediaUris(uris, type) { progress ->
                _uiState.update { it.copy(importProgress = progress) }
            }
            val label = if (type == VaultMediaType.PHOTO) "photo" else "video"
            val msg = buildString {
                if (result.imported.isNotEmpty()) {
                    append("Encrypted & verified ${result.imported.size} $label${if (result.imported.size == 1) "" else "s"}.")
                }
                if (result.skippedDuplicates.isNotEmpty()) {
                    if (isNotEmpty()) append(" ")
                    append("Skipped ${result.skippedDuplicates.size} duplicate${if (result.skippedDuplicates.size == 1) "" else "s"}.")
                }
                if (result.unresolvedOriginals.isNotEmpty() && result.originalUrisReadyToDelete.isEmpty()) {
                    if (isNotEmpty()) append(" ")
                    append("Original could not be auto-removed from gallery; please remove manually if needed.")
                }
                if (result.failedNames.isNotEmpty()) {
                    if (isNotEmpty()) append(" ")
                    append("Failed: ${result.failedNames.size} (originals kept safe).")
                }
            }
            _uiState.update {
                it.copy(
                    importProgress = null,
                    pendingOriginalDeleteUris = result.originalUrisReadyToDelete,
                    pendingUnresolvedOriginalNames = result.unresolvedOriginals,
                    statusMessage = msg.ifBlank { "No files imported." }
                )
            }
        }
    }

    fun clearPendingOriginalDeletes() {
        _uiState.update {
            it.copy(
                pendingOriginalDeleteUris = emptyList(),
                pendingUnresolvedOriginalNames = emptyList()
            )
        }
    }

    fun refreshGalleryPresence() {
        viewModelScope.launch {
            refreshGalleryPresenceInternal(vaultRepository.entries.value)
        }
    }

    private suspend fun refreshGalleryPresenceInternal(entries: List<VaultEntry>) {
        if (entries.isEmpty()) {
            _uiState.update { it.copy(entriesStillInGallery = emptySet()) }
            return
        }
        val remaining = vaultRepository.findOriginalsStillInGallery(entries)
        _uiState.update { it.copy(entriesStillInGallery = remaining.keys.toSet()) }
    }

    fun requestRemoveOriginalFromGallery(entry: VaultEntry) {
        viewModelScope.launch(Dispatchers.IO) {
            val targetUri = vaultRepository.resolveExistingGalleryUri(entry)
                ?: vaultRepository.resolveBestCanonicalUri(entry)
            if (targetUri != null) {
                _uiState.update {
                    it.copy(pendingOriginalDeleteUris = listOf(targetUri.toString()))
                }
            } else {
                refreshGalleryPresenceInternal(vaultRepository.entries.value)
                _uiState.update {
                    it.copy(statusMessage = "Original could not be linked to mobile Gallery.")
                }
            }
        }
    }

    fun requestRemoveAllRemainingOriginalsFromGallery(type: VaultMediaType? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            val targetEntries = vaultRepository.entries.value.let { list ->
                if (type == null) list else list.filter { it.type == type }
            }
            val remainingMap = vaultRepository.findOriginalsStillInGallery(targetEntries)
            val uris = remainingMap.values.map { it.toString() }.distinct()
            if (uris.isNotEmpty()) {
                _uiState.update {
                    it.copy(
                        pendingOriginalDeleteUris = uris,
                        entriesStillInGallery = if (type == null) {
                            remainingMap.keys.toSet()
                        } else {
                            (it.entriesStillInGallery - targetEntries.map { e -> e.id }.toSet()) + remainingMap.keys
                        }
                    )
                }
            } else {
                refreshGalleryPresenceInternal(vaultRepository.entries.value)
                _uiState.update {
                    it.copy(statusMessage = "All locked files are already removed from mobile Gallery.")
                }
            }
        }
    }

    fun restoreVaultEntry(entry: VaultEntry, removeAfterRestore: Boolean = true) {
        viewModelScope.launch {
            vaultRepository.restoreToGallery(entry, removeAfterRestore)
                .onSuccess { path ->
                    onMediaRestoredToGallery?.invoke(entry.type)
                    refreshGalleryPresence()
                    val actionMsg = if (removeAfterRestore) {
                        "Restored to $path"
                    } else {
                        "Exported copy to $path (kept locked in vault)"
                    }
                    _uiState.update { it.copy(statusMessage = actionMsg) }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(statusMessage = err.message ?: "Restore failed — private copy kept safe.") }
                }
        }
    }

    fun exportVaultEntryCopy(entry: VaultEntry) {
        restoreVaultEntry(entry, removeAfterRestore = false)
    }

    fun deleteVaultEntry(entry: VaultEntry) {
        viewModelScope.launch {
            vaultRepository.deleteEntry(entry)
                .onSuccess { _uiState.update { it.copy(statusMessage = "Deleted from private vault.") } }
                .onFailure { err -> _uiState.update { it.copy(statusMessage = err.message ?: "Delete failed.") } }
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    class Factory(
        private val application: Application,
        private val securityPreferences: SecurityPreferences,
        private val vaultRepository: VaultRepository
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return LockCenterViewModel(application, securityPreferences, vaultRepository) as T
        }
    }
}
