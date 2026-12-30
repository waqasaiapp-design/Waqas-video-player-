package com.example.ui.screens.lockcenter

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.MediaItemModel
import com.example.security.AppLockManager
import com.example.security.BiometricAuthHelper
import com.example.security.LockCenterSubScreen
import com.example.security.LockCenterViewModel
import com.example.security.VaultMediaType
import com.example.ui.theme.AzureBlue
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.SlateContainer
import com.example.ui.theme.SlateOutline
import kotlinx.coroutines.delay

@Composable
fun LockCenterScreen(
    activity: FragmentActivity?,
    lockViewModel: LockCenterViewModel,
    legacyPrivateVideos: List<MediaItemModel>,
    onPlayVideo: (MediaItemModel, List<MediaItemModel>) -> Unit,
    onToggleLegacyFavorite: (MediaItemModel) -> Unit,
    onShareLegacy: (MediaItemModel) -> Unit,
    onRenameLegacy: (MediaItemModel) -> Unit,
    onDeleteLegacy: (MediaItemModel) -> Unit,
    onInfoLegacy: (MediaItemModel) -> Unit,
    onAddPlaylistLegacy: (MediaItemModel) -> Unit,
    onAddQueueLegacy: (MediaItemModel) -> Unit,
    onPlayAudioLegacy: (MediaItemModel, List<MediaItemModel>) -> Unit,
    onRestoreLegacyVideo: (MediaItemModel) -> Unit,
    onRequestDeleteOriginalUris: (List<Uri>) -> Unit,
    onBackToApp: () -> Unit
) {
    val settings by lockViewModel.settingsState.collectAsStateWithLifecycle()
    val ui by lockViewModel.uiState.collectAsStateWithLifecycle()
    val photos by lockViewModel.vaultPhotos.collectAsStateWithLifecycle()
    val videos by lockViewModel.vaultVideos.collectAsStateWithLifecycle()

    var authError by remember { mutableStateOf<String?>(null) }
    var showRecoveryDialog by remember { mutableStateOf(false) }

    val biometricReady = (settings.fingerprintEnabled && ui.biometricCaps.isFingerprintReady) ||
        (settings.faceUnlockEnabled && ui.biometricCaps.isFacePromptCompatible)

    fun launchBiometric(mode: BiometricAuthHelper.PromptMode, onSuccessAction: () -> Unit) {
        val host = activity ?: return
        authError = null
        BiometricAuthHelper.authenticate(
            activity = host,
            title = "Unlock Lock Center",
            subtitle = "Verify your identity to access protected items",
            mode = mode
        ) { outcome ->
            when (outcome) {
                BiometricAuthHelper.AuthOutcome.Success -> onSuccessAction()
                is BiometricAuthHelper.AuthOutcome.FailedAttempt -> authError = outcome.message
                is BiometricAuthHelper.AuthOutcome.Error -> authError = outcome.message
                else -> Unit
            }
        }
    }

    LaunchedEffect(ui.statusMessage) {
        if (ui.statusMessage != null) {
            delay(3000L)
            lockViewModel.clearStatusMessage()
        }
    }

    BackHandler {
        if (ui.subScreen != LockCenterSubScreen.HUB && ui.isVaultUnlocked) {
            lockViewModel.navigateBackToHub()
        } else {
            onBackToApp()
        }
    }

    // Gate access to Lock Center until unlocked (or setup PIN on first visit)
    val needsGate = !settings.hasPin || (settings.pinEnabled && !ui.isVaultUnlocked)

    if (needsGate) {
        LaunchedEffect(settings.hasPin, biometricReady) {
            if (settings.hasPin && biometricReady && !ui.isVaultUnlocked) {
                val mode = when {
                    settings.faceUnlockEnabled && ui.biometricCaps.isFacePromptCompatible && !settings.fingerprintEnabled ->
                        BiometricAuthHelper.PromptMode.FACE_PREFERRED
                    settings.fingerprintEnabled && ui.biometricCaps.isFingerprintReady && !settings.faceUnlockEnabled ->
                        BiometricAuthHelper.PromptMode.FINGERPRINT_ONLY
                    else -> BiometricAuthHelper.PromptMode.ANY_ENABLED
                }
                launchBiometric(mode) { lockViewModel.unlockVault() }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(ObsidianCanvas, SlateContainer.copy(alpha = 0.85f), ObsidianCanvas)
                    )
                )
                .padding(horizontal = 24.dp, vertical = 16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBackToApp, modifier = Modifier.testTag("lock_center_gate_back")) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                }
                Text(
                    text = "Lock Center",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                PulsingShieldBadge(size = 84.dp, isProtected = settings.hasPin)
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = if (settings.hasPin) "Enter Security PIN" else "Set Up Lock Center",
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                    color = ElectricCyan
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = if (settings.hasPin) {
                        "Protected by Keystore AES-256-GCM encryption"
                    } else {
                        "Create a PIN to protect private photos, videos, apps & settings."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(18.dp))
                PremiumPinKeypad(
                    pinLength = settings.pinLength,
                    isSetupMode = !settings.hasPin,
                    showBiometricButton = settings.hasPin && biometricReady,
                    isFacePreferred = settings.faceUnlockEnabled && ui.biometricCaps.isFacePromptCompatible,
                    lockoutUntilMs = settings.lockoutUntilEpochMs,
                    externalError = authError,
                    onBiometricClick = {
                        launchBiometric(BiometricAuthHelper.PromptMode.ANY_ENABLED) {
                            lockViewModel.unlockVault()
                        }
                    },
                    onVerify = { pin -> lockViewModel.verifyPin(pin) },
                    onSetupComplete = { newPin -> lockViewModel.setupNewPin(newPin) }
                )
                if (settings.hasPin && settings.hasRecoveryCode) {
                    TextButton(onClick = { showRecoveryDialog = true }) {
                        Text("Forgot PIN? Use Recovery Code", color = AzureBlue)
                    }
                }
            }
        }
    } else {
        when (ui.subScreen) {
            LockCenterSubScreen.HUB -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(ObsidianCanvas)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onBackToApp, modifier = Modifier.testTag("lock_center_back_btn")) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Lock Center",
                                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = "WAQAS Security Suite",
                                style = MaterialTheme.typography.labelSmall,
                                color = ElectricCyan
                            )
                        }
                        IconButton(
                            onClick = { lockViewModel.lockVaultNow() },
                            modifier = Modifier.testTag("lock_center_lock_now_btn")
                        ) {
                            Icon(Icons.Rounded.Lock, contentDescription = "Lock now", tint = ElectricCyan)
                        }
                    }

                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 100.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // Hero shield status banner
                        item {
                            Surface(
                                shape = RoundedCornerShape(22.dp),
                                color = SlateContainer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(1.dp, ElectricCyan.copy(alpha = 0.45f), RoundedCornerShape(22.dp))
                            ) {
                                Row(
                                    modifier = Modifier
                                        .background(
                                            Brush.horizontalGradient(
                                                listOf(ElectricCyan.copy(alpha = 0.14f), AzureBlue.copy(alpha = 0.12f), SlateContainer)
                                            )
                                        )
                                        .padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    PulsingShieldBadge(size = 64.dp, isProtected = true)
                                    Spacer(modifier = Modifier.width(14.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Vault Active & Encrypted",
                                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                            color = ElectricCyan
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = "Android Keystore AES-256-GCM • PBKDF2 PIN",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = "${photos.size} photos • ${videos.size + legacyPrivateVideos.size} videos • ${settings.lockedAppPackages.size} locked apps",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                            }
                        }

                        // 1. Photo Lock
                        item {
                            LockCenterFeatureCard(
                                title = "Photo Lock",
                                subtitle = "Encrypt & hide private photos with zoomable viewer",
                                badgeText = "${photos.size} encrypted photo${if (photos.size == 1) "" else "s"}",
                                icon = Icons.Rounded.PhotoLibrary,
                                accentColor = ElectricCyan,
                                onClick = { lockViewModel.navigateTo(LockCenterSubScreen.PHOTO_VAULT) },
                                modifier = Modifier.testTag("lock_card_photos")
                            )
                        }

                        // 2. Video Lock
                        item {
                            LockCenterFeatureCard(
                                title = "Video Lock",
                                subtitle = "Chunked encryption for private HD & 4K videos",
                                badgeText = "${videos.size + legacyPrivateVideos.size} protected video${if (videos.size + legacyPrivateVideos.size == 1) "" else "s"}",
                                icon = Icons.Rounded.VideoLibrary,
                                accentColor = AzureBlue,
                                onClick = { lockViewModel.navigateTo(LockCenterSubScreen.VIDEO_VAULT) },
                                modifier = Modifier.testTag("lock_card_videos")
                            )
                        }

                        // 3. App Lock
                        item {
                            val appLockActive = AppLockManager.isEnforcementActive(
                                settings = settings,
                                hasUsageAccess = ui.hasUsageAccess,
                                hasOverlayPermission = ui.hasOverlayPermission,
                                serviceRunning = ui.isAppLockServiceRunning
                            )
                            val appLockBadge = when {
                                appLockActive -> "Active • ${settings.lockedAppPackages.size} locked"
                                settings.appLockServiceEnabled && !ui.hasUsageAccess -> "Permission blocked • Tap to fix"
                                settings.appLockServiceEnabled && !ui.hasOverlayPermission -> "Overlay needed • Tap to fix"
                                settings.lockedAppPackages.isEmpty() -> "No apps selected"
                                else -> "Setup required • ${settings.lockedAppPackages.size} selected"
                            }
                            LockCenterFeatureCard(
                                title = "App Lock",
                                subtitle = "Protect WhatsApp, Facebook, Instagram, Gallery & more",
                                badgeText = appLockBadge,
                                icon = Icons.Rounded.Apps,
                                accentColor = ElectricCyan,
                                badgePositive = appLockActive,
                                onClick = { lockViewModel.navigateTo(LockCenterSubScreen.APP_LOCK) },
                                modifier = Modifier.testTag("lock_card_applock")
                            )
                        }

                        // 4. Fingerprint & Face Unlock
                        item {
                            LockCenterFeatureCard(
                                title = "Fingerprint & Face Unlock",
                                subtitle = "Native Android BiometricPrompt protection",
                                badgeText = when {
                                    settings.fingerprintEnabled && settings.faceUnlockEnabled -> "Fingerprint & Face enabled"
                                    settings.fingerprintEnabled -> "Fingerprint enabled"
                                    settings.faceUnlockEnabled -> "Face Unlock enabled"
                                    ui.biometricCaps.canUseAnyBiometric -> "Ready to enable"
                                    else -> "Check device support"
                                },
                                icon = Icons.Rounded.Fingerprint,
                                accentColor = AzureBlue,
                                badgePositive = settings.fingerprintEnabled || settings.faceUnlockEnabled,
                                onClick = { lockViewModel.navigateTo(LockCenterSubScreen.BIOMETRICS) },
                                modifier = Modifier.testTag("lock_card_biometrics")
                            )
                        }

                        // 5. Security Settings
                        item {
                            LockCenterFeatureCard(
                                title = "Security Settings",
                                subtitle = "App lock, relock timer, change PIN & recovery",
                                badgeText = if (settings.appSelfLockEnabled) {
                                    "App Lock ON • ${settings.relockTimeoutOption.label}"
                                } else {
                                    "Relock: ${settings.relockTimeoutOption.label}"
                                },
                                icon = Icons.Rounded.Security,
                                accentColor = ElectricCyan,
                                badgePositive = settings.appSelfLockEnabled,
                                onClick = { lockViewModel.navigateTo(LockCenterSubScreen.SECURITY_SETTINGS) },
                                modifier = Modifier.testTag("lock_card_settings")
                            )
                        }
                    }
                }
            }

            LockCenterSubScreen.PHOTO_VAULT -> {
                VaultPhotoScreen(
                    photos = photos,
                    vaultRepository = lockViewModel.vaultRepository,
                    onImportPhotos = { uris -> lockViewModel.importMedia(uris, VaultMediaType.PHOTO) },
                    onRestorePhoto = { lockViewModel.restoreVaultEntry(it) },
                    onExportPhotoCopy = { lockViewModel.exportVaultEntryCopy(it) },
                    onDeletePhoto = { lockViewModel.deleteVaultEntry(it) },
                    onBack = { lockViewModel.navigateBackToHub() }
                )
            }

            LockCenterSubScreen.VIDEO_VAULT -> {
                VaultVideoScreen(
                    encryptedVideos = videos,
                    legacyPrivateVideos = legacyPrivateVideos,
                    vaultRepository = lockViewModel.vaultRepository,
                    onImportVideos = { uris -> lockViewModel.importMedia(uris, VaultMediaType.VIDEO) },
                    onPlayDecryptedVideo = { model -> onPlayVideo(model, listOf(model)) },
                    onRestoreVaultVideo = { lockViewModel.restoreVaultEntry(it) },
                    onExportVideoCopy = { lockViewModel.exportVaultEntryCopy(it) },
                    onDeleteVaultVideo = { lockViewModel.deleteVaultEntry(it) },
                    onPlayLegacyVideo = onPlayVideo,
                    onRestoreLegacyVideo = onRestoreLegacyVideo,
                    onToggleLegacyFavorite = onToggleLegacyFavorite,
                    onShareLegacy = onShareLegacy,
                    onRenameLegacy = onRenameLegacy,
                    onDeleteLegacy = onDeleteLegacy,
                    onInfoLegacy = onInfoLegacy,
                    onAddPlaylistLegacy = onAddPlaylistLegacy,
                    onAddQueueLegacy = onAddQueueLegacy,
                    onPlayAudioLegacy = onPlayAudioLegacy,
                    onBack = { lockViewModel.navigateBackToHub() }
                )
            }

            LockCenterSubScreen.APP_LOCK -> {
                AppLockScreen(
                    settings = settings,
                    installedApps = ui.installedApps,
                    isLoading = ui.isLoadingApps,
                    hasUsageAccess = ui.hasUsageAccess,
                    hasOverlayPermission = ui.hasOverlayPermission,
                    usageDiagnostic = ui.usageDiagnostic,
                    isServiceRunning = ui.isAppLockServiceRunning,
                    onToggleServiceEnabled = { lockViewModel.setAppLockServiceEnabled(it) },
                    onToggleAppLocked = { pkg, locked -> lockViewModel.toggleLockedApp(pkg, locked) },
                    onRefreshPermissions = {
                        lockViewModel.refreshSystemStatuses()
                        lockViewModel.loadInstalledApps()
                    },
                    onBack = { lockViewModel.navigateBackToHub() }
                )
            }

            LockCenterSubScreen.BIOMETRICS -> {
                BiometricsSettingsScreen(
                    settings = settings,
                    caps = ui.biometricCaps,
                    onFingerprintToggle = { lockViewModel.setFingerprintEnabled(it) },
                    onFaceUnlockToggle = { lockViewModel.setFaceUnlockEnabled(it) },
                    onTestBiometric = { mode ->
                        launchBiometric(mode) {
                            // Verified successfully
                        }
                    },
                    onBack = { lockViewModel.navigateBackToHub() }
                )
            }

            LockCenterSubScreen.SECURITY_SETTINGS -> {
                SecuritySettingsScreen(
                    settings = settings,
                    caps = ui.biometricCaps,
                    hasUsageAccess = ui.hasUsageAccess,
                    hasOverlayPermission = ui.hasOverlayPermission,
                    onPinEnabledChange = { lockViewModel.setPinEnabled(it) },
                    onFingerprintChange = { lockViewModel.setFingerprintEnabled(it) },
                    onFaceUnlockChange = { lockViewModel.setFaceUnlockEnabled(it) },
                    onAppSelfLockChange = { lockViewModel.setAppSelfLockEnabled(it) },
                    onAutoVaultLockChange = { lockViewModel.setAutoVaultLockEnabled(it) },
                    onLockOnScreenOffChange = { lockViewModel.setLockOnScreenOff(it) },
                    onRelockTimeoutChange = { lockViewModel.setRelockTimeoutSec(it) },
                    onChangePin = { oldP, newP -> lockViewModel.changePin(oldP, newP) },
                    onRegenerateRecoveryCode = { lockViewModel.regenerateRecoveryCode() },
                    onOpenAppLock = { lockViewModel.navigateTo(LockCenterSubScreen.APP_LOCK) },
                    onBack = { lockViewModel.navigateBackToHub() }
                )
            }
        }
    }

    // Status toast overlay
    ui.statusMessage?.let { msg ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = 28.dp, start = 20.dp, end = 20.dp),
            contentAlignment = Alignment.BottomCenter
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = SlateContainer,
                shadowElevation = 6.dp,
                modifier = Modifier.border(1.dp, ElectricCyan.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
            ) {
                Text(
                    text = msg,
                    style = MaterialTheme.typography.labelMedium,
                    color = ElectricCyan,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                )
            }
        }
    }

    // Encryption import progress modal
    ui.importProgress?.let { progress ->
        VaultImportProgressDialog(progress = progress)
    }

    // Safe original deletion confirmation dialog (never delete originals silently!)
    if (ui.pendingOriginalDeleteUris.isNotEmpty()) {
        val unresolvedCount = ui.pendingUnresolvedOriginalNames.size
        AlertDialog(
            onDismissRequest = { lockViewModel.clearPendingOriginalDeletes() },
            containerColor = SlateContainer,
            title = { Text("Remove Original Copies?") },
            text = {
                Text(
                    buildString {
                        append("Your ${ui.pendingOriginalDeleteUris.size} imported file(s) have been encrypted with AES-256-GCM and verified by SHA-256 checksum.\n\n")
                        append("Would you like Android to ask your permission to remove the original unencrypted copies from your public gallery so they stay hidden?")
                        if (unresolvedCount > 0) {
                            append("\n\nNote: $unresolvedCount file(s) could not be linked to a local Gallery item (e.g., cloud photo) and must be removed manually if needed.")
                        }
                    },
                    style = MaterialTheme.typography.bodySmall
                )
            },
            dismissButton = {
                TextButton(onClick = { lockViewModel.clearPendingOriginalDeletes() }) {
                    Text("Keep Originals")
                }
            },
            confirmButton = {
                Button(onClick = {
                    val uris = ui.pendingOriginalDeleteUris.mapNotNull { runCatching { Uri.parse(it) }.getOrNull() }
                    lockViewModel.clearPendingOriginalDeletes()
                    if (uris.isNotEmpty()) onRequestDeleteOriginalUris(uris)
                }) {
                    Text("Hide & Remove Originals")
                }
            }
        )
    }

    ui.freshlyGeneratedRecoveryCode?.let { code ->
        RecoveryCodeDisplayDialog(
            recoveryCode = code,
            onDismiss = { lockViewModel.dismissRecoveryCodeBanner() }
        )
    }

    if (showRecoveryDialog) {
        LockRecoveryDialog(
            onDismiss = { showRecoveryDialog = false },
            onRecover = { code, newPin ->
                val res = lockViewModel.resetPinWithRecovery(code, newPin)
                if (res.isSuccess) showRecoveryDialog = false
                res
            }
        )
    }
}

@Composable
fun AppSelfLockGate(
    activity: FragmentActivity?,
    lockViewModel: LockCenterViewModel
) {
    val settings by lockViewModel.settingsState.collectAsStateWithLifecycle()
    val ui by lockViewModel.uiState.collectAsStateWithLifecycle()
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var showRecovery by remember { mutableStateOf(false) }

    val bioReady = (settings.fingerprintEnabled && ui.biometricCaps.isFingerprintReady) ||
        (settings.faceUnlockEnabled && ui.biometricCaps.isFacePromptCompatible)

    fun triggerBio() {
        val host = activity ?: return
        BiometricAuthHelper.authenticate(
            activity = host,
            title = "Unlock WAQAS VIDEO PLAYER",
            subtitle = "Verify your identity to access the app",
            mode = BiometricAuthHelper.PromptMode.ANY_ENABLED
        ) { outcome ->
            when (outcome) {
                BiometricAuthHelper.AuthOutcome.Success -> lockViewModel.unlockAppSelf()
                is BiometricAuthHelper.AuthOutcome.FailedAttempt -> errorMsg = outcome.message
                is BiometricAuthHelper.AuthOutcome.Error -> errorMsg = outcome.message
                else -> Unit
            }
        }
    }

    LaunchedEffect(bioReady) {
        if (bioReady) triggerBio()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(ObsidianCanvas, SlateContainer, ObsidianCanvas)
                )
            )
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            PulsingShieldBadge(size = 86.dp)
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = "WAQAS VIDEO PLAYER",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = ElectricCyan
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "App is locked — authenticate to continue",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(20.dp))
            PremiumPinKeypad(
                pinLength = settings.pinLength,
                isSetupMode = false,
                showBiometricButton = bioReady,
                isFacePreferred = settings.faceUnlockEnabled && ui.biometricCaps.isFacePromptCompatible,
                lockoutUntilMs = settings.lockoutUntilEpochMs,
                externalError = errorMsg,
                onBiometricClick = { errorMsg = null; triggerBio() },
                onVerify = { pin ->
                    val ok = lockViewModel.verifyPin(pin)
                    if (ok) lockViewModel.unlockAppSelf()
                    ok
                },
                onSetupComplete = {}
            )
            if (settings.hasRecoveryCode) {
                TextButton(onClick = { showRecovery = true }) {
                    Text("Forgot PIN? Use Recovery Code", color = AzureBlue)
                }
            }
        }
    }

    if (showRecovery) {
        LockRecoveryDialog(
            onDismiss = { showRecovery = false },
            onRecover = { code, newPin ->
                val res = lockViewModel.resetPinWithRecovery(code, newPin)
                if (res.isSuccess) showRecovery = false
                res
            }
        )
    }
}
