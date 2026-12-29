package com.example.ui.screens.lockcenter

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Face
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockClock
import androidx.compose.material.icons.rounded.Pin
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.security.AppLockManager
import com.example.security.BiometricAuthHelper
import com.example.security.BiometricCapabilityStatus
import com.example.security.RelockTimeoutOption
import com.example.security.SecuritySettingsState
import com.example.ui.theme.AzureBlue
import com.example.ui.theme.CinemaAmber
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.SlateContainer
import com.example.ui.theme.SlateOutline

@Composable
fun BiometricsSettingsScreen(
    settings: SecuritySettingsState,
    caps: BiometricCapabilityStatus,
    onFingerprintToggle: (Boolean) -> Unit,
    onFaceUnlockToggle: (Boolean) -> Unit,
    onTestBiometric: (BiometricAuthHelper.PromptMode) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current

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
            IconButton(onClick = onBack, modifier = Modifier.testTag("biometrics_back_btn")) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
            }
            Text(
                text = "Fingerprint & Face Unlock",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
            )
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = SlateContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, ElectricCyan.copy(alpha = 0.45f), RoundedCornerShape(20.dp))
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        PulsingShieldBadge(size = 72.dp, isProtected = caps.canUseAnyBiometric)
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = caps.summaryMessage,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Biometric templates never leave Android's secure hardware. WAQAS VIDEO PLAYER never stores fingerprint data or face images.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Fingerprint card
            item {
                BiometricToggleCard(
                    title = "Fingerprint Unlock",
                    status = caps.fingerprintStatusMessage,
                    ready = caps.isFingerprintReady,
                    checked = settings.fingerprintEnabled,
                    enabled = caps.hasFingerprintHardware,
                    icon = Icons.Rounded.Fingerprint,
                    onCheckedChange = onFingerprintToggle,
                    onTest = if (caps.isFingerprintReady) {
                        { onTestBiometric(BiometricAuthHelper.PromptMode.FINGERPRINT_ONLY) }
                    } else null
                )
            }

            // Face Unlock card
            item {
                BiometricToggleCard(
                    title = "Face Unlock (BiometricPrompt)",
                    status = caps.faceStatusMessage,
                    ready = caps.isFacePromptCompatible,
                    checked = settings.faceUnlockEnabled,
                    enabled = caps.hasFaceHardware || caps.canUseAnyBiometric,
                    icon = Icons.Rounded.Face,
                    onCheckedChange = onFaceUnlockToggle,
                    onTest = if (caps.isFacePromptCompatible) {
                        { onTestBiometric(BiometricAuthHelper.PromptMode.FACE_PREFERRED) }
                    } else null
                )
            }

            item {
                OutlinedButton(
                    onClick = { BiometricAuthHelper.openBiometricEnrollSettings(context) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Open Android Biometric Settings")
                }
            }
        }
    }
}

@Composable
private fun BiometricToggleCard(
    title: String,
    status: String,
    ready: Boolean,
    checked: Boolean,
    enabled: Boolean,
    icon: ImageVector,
    onCheckedChange: (Boolean) -> Unit,
    onTest: (() -> Unit)?
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = SlateContainer,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, if (ready) ElectricCyan.copy(alpha = 0.4f) else SlateOutline, RoundedCornerShape(18.dp))
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = if (ready) ElectricCyan else CinemaAmber, modifier = Modifier.size(28.dp))
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    modifier = Modifier.weight(1f)
                )
                Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
            }
            Text(
                text = status,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (onTest != null) {
                OutlinedButton(onClick = onTest) {
                    Text("Test Authentication")
                }
            }
        }
    }
}

@Composable
fun SecuritySettingsScreen(
    settings: SecuritySettingsState,
    caps: BiometricCapabilityStatus,
    hasUsageAccess: Boolean,
    hasOverlayPermission: Boolean,
    onPinEnabledChange: (Boolean) -> Unit,
    onFingerprintChange: (Boolean) -> Unit,
    onFaceUnlockChange: (Boolean) -> Unit,
    onAppSelfLockChange: (Boolean) -> Unit,
    onAutoVaultLockChange: (Boolean) -> Unit,
    onLockOnScreenOffChange: (Boolean) -> Unit,
    onRelockTimeoutChange: (Int) -> Unit,
    onChangePin: suspend (String, String) -> Result<Unit>,
    onRegenerateRecoveryCode: () -> Unit,
    onOpenAppLock: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    var showChangePin by remember { mutableStateOf(false) }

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
            IconButton(onClick = onBack, modifier = Modifier.testTag("security_settings_back")) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
            }
            Text(
                text = "Security Settings",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
            )
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                SettingsGroupCard(title = "Authentication") {
                    SettingSwitchRow(
                        icon = Icons.Rounded.Pin,
                        title = "PIN Lock",
                        subtitle = if (settings.hasPin) "${settings.pinLength}-digit PBKDF2 hashed PIN active" else "Not configured yet",
                        checked = settings.pinEnabled,
                        enabled = settings.hasPin,
                        onCheckedChange = onPinEnabledChange
                    )
                    HorizontalDivider(color = SlateOutline.copy(alpha = 0.4f))
                    SettingSwitchRow(
                        icon = Icons.Rounded.Fingerprint,
                        title = "Fingerprint Unlock",
                        subtitle = caps.fingerprintStatusMessage,
                        checked = settings.fingerprintEnabled,
                        enabled = caps.hasFingerprintHardware,
                        onCheckedChange = onFingerprintChange
                    )
                    HorizontalDivider(color = SlateOutline.copy(alpha = 0.4f))
                    SettingSwitchRow(
                        icon = Icons.Rounded.Face,
                        title = "Face Unlock",
                        subtitle = caps.faceStatusMessage,
                        checked = settings.faceUnlockEnabled,
                        enabled = caps.hasFaceHardware || caps.canUseAnyBiometric,
                        onCheckedChange = onFaceUnlockChange
                    )
                }
            }

            item {
                SettingsGroupCard(title = "Auto-Lock & Relock Delay") {
                    SettingSwitchRow(
                        icon = Icons.Rounded.Security,
                        title = "Lock WAQAS VIDEO PLAYER",
                        subtitle = "Require PIN or biometric when opening or resuming the entire app",
                        checked = settings.appSelfLockEnabled,
                        enabled = settings.hasPin && settings.pinEnabled,
                        onCheckedChange = onAppSelfLockChange
                    )
                    HorizontalDivider(color = SlateOutline.copy(alpha = 0.4f))
                    SettingSwitchRow(
                        icon = Icons.Rounded.Lock,
                        title = "Automatic Vault Lock",
                        subtitle = "Lock Photo & Video Vault automatically after going to background",
                        checked = settings.autoVaultLockEnabled,
                        enabled = true,
                        onCheckedChange = onAutoVaultLockChange
                    )
                    HorizontalDivider(color = SlateOutline.copy(alpha = 0.4f))
                    SettingSwitchRow(
                        icon = Icons.Rounded.LockClock,
                        title = "Lock on Screen Off",
                        subtitle = "Immediately relock vault & app locks when phone screen turns off",
                        checked = settings.lockOnScreenOff,
                        enabled = true,
                        onCheckedChange = onLockOnScreenOffChange
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Relock Timeout",
                        style = MaterialTheme.typography.labelLarge,
                        color = ElectricCyan
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        RelockTimeoutOption.entries.forEach { opt ->
                            FilterChip(
                                selected = settings.relockTimeoutSec == opt.seconds,
                                onClick = { onRelockTimeoutChange(opt.seconds) },
                                label = { Text(opt.label) }
                            )
                        }
                    }
                }
            }

            item {
                SettingsGroupCard(title = "PIN & Recovery") {
                    Button(
                        onClick = { showChangePin = true },
                        enabled = settings.hasPin,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.Pin, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Change PIN (Confirm Old PIN)")
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onRegenerateRecoveryCode,
                        enabled = settings.hasPin,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.Key, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(if (settings.hasRecoveryCode) "Generate New Recovery Code" else "Create Recovery Code")
                    }
                }
            }

            item {
                SettingsGroupCard(title = "Protected Apps & Permissions") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onOpenAppLock)
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Protected Apps (${settings.lockedAppPackages.size})",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Text("Manage", color = AzureBlue, style = MaterialTheme.typography.labelLarge)
                    }
                    HorizontalDivider(color = SlateOutline.copy(alpha = 0.4f))
                    PermissionMiniRow("Usage Access", hasUsageAccess) { AppLockManager.openUsageAccessSettings(context) }
                    PermissionMiniRow("Display Over Other Apps", hasOverlayPermission) { AppLockManager.openOverlaySettings(context) }
                    PermissionMiniRow("Biometric Hardware", caps.canUseAnyBiometric) { BiometricAuthHelper.openBiometricEnrollSettings(context) }
                }
            }
        }
    }

    if (showChangePin) {
        ChangePinDialog(
            onDismiss = { showChangePin = false },
            onChangePin = onChangePin
        )
    }
}

@Composable
private fun SettingsGroupCard(title: String, content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = SlateContainer,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, SlateOutline.copy(alpha = 0.6f), RoundedCornerShape(18.dp))
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                color = ElectricCyan
            )
            content()
        }
    }
}

@Composable
private fun SettingSwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = AzureBlue, modifier = Modifier.size(22.dp))
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
private fun PermissionMiniRow(label: String, granted: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
            contentDescription = null,
            tint = if (granted) ElectricCyan else CinemaAmber,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        Text(
            text = if (granted) "Ready" else "Grant",
            style = MaterialTheme.typography.labelSmall,
            color = if (granted) ElectricCyan else CinemaAmber
        )
    }
}
