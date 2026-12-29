package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.R
import com.example.update.AppUpdateUiState
import com.example.update.UpdateCheckResult
import com.example.update.UpdateRepoUtils
import java.util.Locale

@Composable
fun AppUpdateStatusDialog(
    state: AppUpdateUiState,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onInstall: () -> Unit,
    onConfigureRepo: () -> Unit,
    onDismiss: () -> Unit
) {
    val result = state.checkResult
    val verified = state.verifiedApk

    AlertDialog(
        onDismissRequest = { if (!state.isDownloading) onDismiss() },
        icon = {
            when {
                state.isChecking -> CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                verified != null -> Icon(Icons.Rounded.VerifiedUser, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                result is UpdateCheckResult.UpdateAvailable -> Icon(Icons.Rounded.SystemUpdate, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                result is UpdateCheckResult.UpToDate -> Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                else -> Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error)
            }
        },
        title = {
            Text(
                when {
                    state.isChecking -> "Checking for Updates…"
                    verified != null -> "Update Ready to Install"
                    result is UpdateCheckResult.UpdateAvailable -> stringResource(R.string.update_available_title)
                    result is UpdateCheckResult.UpToDate -> stringResource(R.string.update_up_to_date_title)
                    result is UpdateCheckResult.NotConfigured -> "Configure Release Source"
                    else -> "Update Check Failed"
                }
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                when {
                    state.isChecking -> {
                        Text(
                            text = "Contacting GitHub Releases for ${state.activeRepo}…",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    verified != null -> {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "${verified.fileName} · v${verified.versionName} (Build ${verified.versionCode})",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                )
                                Text(
                                    text = "Size: ${formatUpdateBytes(verified.sizeBytes)}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                    text = "SHA-256: ${verified.sha256Hex.take(16)}…${verified.sha256Hex.takeLast(8)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                val checksumLabel = when (verified.checksumVerified) {
                                    true -> "Release SHA-256 matched"
                                    false -> "Checksum mismatch"
                                    null -> "ZIP, manifest & package verified"
                                }
                                Text(
                                    text = checksumLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = if (verified.signatureMatchesInstalled) {
                                        "Compatible signing key — updates without uninstalling."
                                    } else {
                                        "Warning: Signing certificate differs from installed app."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (verified.signatureMatchesInstalled) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.error
                                    }
                                )
                            }
                        }
                        if (state.showInstallPermissionNeeded) {
                            Text(
                                text = "Enable \"Install unknown apps\" for WAQAS VIDEO PLAYER in Settings, then return and tap Install Update.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        } else {
                            Text(
                                text = "Tap Install Update to open Android's official installer and approve the update.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    result is UpdateCheckResult.UpdateAvailable -> {
                        val rel = result.release
                        Text(
                            text = "Installed: v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})\n" +
                                "Latest: v${rel.versionName}" +
                                (rel.versionCode?.let { " (Build $it)" } ?: ""),
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                        )
                        rel.apkAsset?.let { asset ->
                            Text(
                                text = "Asset: ${asset.name} · ${formatUpdateBytes(asset.sizeBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        if (rel.notes.isNotBlank()) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.6f),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = rel.notes.take(1200),
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }
                        if (state.isDownloading) {
                            Spacer(modifier = Modifier.height(4.dp))
                            LinearProgressIndicator(
                                progress = { (state.downloadPercent / 100f).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "${state.downloadPercent}%",
                                    style = MaterialTheme.typography.labelMedium
                                )
                                Text(
                                    text = "${formatUpdateBytes(state.downloadedBytes)} / ${formatUpdateBytes(state.totalBytes)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    result is UpdateCheckResult.UpToDate -> {
                        Text(
                            text = "You are running the latest version: v${result.installedVersionName} (Build ${result.installedVersionCode}).",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        if (state.activeRepo.isNotBlank()) {
                            Text(
                                text = "Permanent download page:\n${UpdateRepoUtils.permanentDirectApkUrl(state.activeRepo)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    result is UpdateCheckResult.NotConfigured -> {
                        Text(
                            text = "Enter your GitHub repository (for example: yourname/waqas-video-player) to check official Releases and download verified updates directly.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    else -> {
                        Text(
                            text = state.errorMessage ?: "Could not check for updates.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
                if (verified == null && state.errorMessage != null && result is UpdateCheckResult.UpdateAvailable) {
                    Text(
                        text = state.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            when {
                verified != null -> {
                    Button(
                        onClick = onInstall,
                        modifier = Modifier.testTag("update_install_btn")
                    ) {
                        Icon(Icons.Rounded.InstallMobile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.update_install_btn))
                    }
                }
                result is UpdateCheckResult.UpdateAvailable && !state.isDownloading -> {
                    Button(
                        onClick = onDownload,
                        modifier = Modifier.testTag("update_download_btn")
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.update_download_btn))
                    }
                }
                result is UpdateCheckResult.NotConfigured -> {
                    Button(onClick = onConfigureRepo) {
                        Text("Set Repository")
                    }
                }
                state.isDownloading -> {
                    OutlinedButton(onClick = onCancelDownload) {
                        Text(stringResource(R.string.action_cancel))
                    }
                }
                else -> {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.action_close))
                    }
                }
            }
        },
        dismissButton = {
            if (verified != null || (result is UpdateCheckResult.UpdateAvailable && !state.isDownloading) || result is UpdateCheckResult.NotConfigured) {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.action_close))
                }
            }
        }
    )
}

@Composable
fun ConfigureUpdateRepoDialog(
    currentRepo: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var input by remember(currentRepo) { mutableStateOf(currentRepo) }
    val parsed = UpdateRepoUtils.parseGitHubRepo(input)
    val isValid = input.isBlank() || parsed != null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_update_source)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Paste your GitHub repository (owner/repo) or full GitHub URL. Builds published by GitHub Actions automatically fill this in.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("owner/repo or GitHub URL") },
                    placeholder = { Text("username/waqas-video-player") },
                    singleLine = true,
                    isError = !isValid,
                    modifier = Modifier.fillMaxWidth().testTag("update_repo_input")
                )
                if (parsed != null) {
                    Text(
                        text = "Direct APK link:\n${UpdateRepoUtils.permanentDirectApkUrl(parsed)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                } else if (input.isNotBlank()) {
                    Text(
                        text = "Enter a valid format like owner/repo or https://github.com/owner/repo",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(parsed.orEmpty()) },
                enabled = isValid
            ) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

private fun formatUpdateBytes(bytes: Long): String {
    if (bytes <= 0L) return "—"
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1.0) {
        String.format(Locale.US, "%.1f MB", mb)
    } else {
        String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    }
}
