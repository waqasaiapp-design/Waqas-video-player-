package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Gesture
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Update
import androidx.compose.material.icons.rounded.VideoSettings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.AppLanguage
import com.example.data.AppSettings
import com.example.data.AppThemeMode
import com.example.data.DecoderMode
import com.example.data.PlaybackEngine
import com.example.BuildConfig
import com.example.data.SubtitleStyleConfig
import com.example.update.AppUpdateUiState

@Composable
fun SettingsScreen(
    settings: AppSettings,
    onEngineChange: (PlaybackEngine) -> Unit,
    onDecoderChange: (DecoderMode) -> Unit,
    onSpeedChange: (Float) -> Unit,
    onGesturesChange: (Boolean) -> Unit,
    onBackgroundAudioChange: (Boolean) -> Unit,
    onAutoPipChange: (Boolean) -> Unit,
    onThemeChange: (AppThemeMode) -> Unit,
    onLanguageChange: (AppLanguage) -> Unit,
    onSubtitleStyleChange: (SubtitleStyleConfig) -> Unit,
    onRefreshLibrary: () -> Unit,
    onClearHistory: () -> Unit,
    onOpenPermissions: () -> Unit,
    onOpenPrivateFolder: () -> Unit = {},
    updateState: AppUpdateUiState = AppUpdateUiState(),
    onCheckForUpdates: () -> Unit = {},
    onDownloadUpdate: () -> Unit = {},
    onCancelUpdateDownload: () -> Unit = {},
    onInstallUpdate: () -> Unit = {},
    onSaveUpdateRepo: (String) -> Unit = {},
    onDismissUpdateDialog: () -> Unit = {},
    onBack: () -> Unit = {}
) {
    BackHandler(onBack = onBack)
    var showEngineDialog by remember { mutableStateOf(false) }
    var showDecoderDialog by remember { mutableStateOf(false) }
    var showThemeDialog by remember { mutableStateOf(false) }
    var showLangDialog by remember { mutableStateOf(false) }
    var showSpeedDialog by remember { mutableStateOf(false) }
    var showSubtitleDialog by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var showRepoDialog by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 110.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(bottom = 4.dp)
            ) {
                IconButton(onClick = onBack, modifier = Modifier.testTag("settings_back_btn")) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.action_back))
                }
                Column {
                    Text(
                        text = stringResource(R.string.nav_settings),
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "${stringResource(R.string.brand_full_name)} · ${stringResource(R.string.brand_developer)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        // Playback section
        item {
            SettingsCard(title = "Playback Engine") {
                SettingClickRow(
                    icon = Icons.Rounded.VideoSettings,
                    title = stringResource(R.string.settings_engine),
                    subtitle = when (settings.defaultEngine) {
                        PlaybackEngine.AUTO -> stringResource(R.string.settings_engine_auto)
                        PlaybackEngine.MEDIA3 -> "Media3 ExoPlayer"
                        PlaybackEngine.LIBVLC -> "LibVLC (Broad codec support)"
                    },
                    onClick = { showEngineDialog = true },
                    testTag = "setting_engine"
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp))
                SettingClickRow(
                    icon = Icons.Rounded.Memory,
                    title = stringResource(R.string.settings_decoder),
                    subtitle = when (settings.decoderMode) {
                        DecoderMode.AUTO -> stringResource(R.string.settings_decoder_auto)
                        DecoderMode.HARDWARE -> stringResource(R.string.settings_decoder_hw)
                        DecoderMode.SOFTWARE -> stringResource(R.string.settings_decoder_sw)
                    },
                    onClick = { showDecoderDialog = true }
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp))
                SettingClickRow(
                    icon = Icons.Rounded.Speed,
                    title = stringResource(R.string.settings_speed),
                    subtitle = "${settings.defaultSpeed}x",
                    onClick = { showSpeedDialog = true }
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp))
                SettingClickRow(
                    icon = Icons.Rounded.Subtitles,
                    title = stringResource(R.string.settings_subtitles),
                    subtitle = "Size ${settings.subtitleStyle.sizeSp.toInt()}sp · Offset ${settings.subtitleStyle.delayMs}ms",
                    onClick = { showSubtitleDialog = true }
                )
            }
        }

        // Controls & Background
        item {
            SettingsCard(title = "Controls & Background") {
                SettingSwitchRow(
                    icon = Icons.Rounded.Gesture,
                    title = stringResource(R.string.settings_gestures),
                    subtitle = "Brightness, volume, seek, double-tap",
                    checked = settings.gesturesEnabled,
                    onCheckedChange = onGesturesChange
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp))
                SettingSwitchRow(
                    icon = Icons.Rounded.Headphones,
                    title = stringResource(R.string.settings_background),
                    subtitle = "Continue audio when leaving the app",
                    checked = settings.backgroundPlaybackEnabled,
                    onCheckedChange = onBackgroundAudioChange
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp))
                SettingSwitchRow(
                    icon = Icons.Rounded.PictureInPictureAlt,
                    title = stringResource(R.string.settings_pip),
                    subtitle = "Enter Picture-in-Picture when pressing Home",
                    checked = settings.autoPipEnabled,
                    onCheckedChange = onAutoPipChange
                )
            }
        }

        // Appearance & Language
        item {
            SettingsCard(title = "Appearance & Language") {
                SettingClickRow(
                    icon = Icons.Rounded.Contrast,
                    title = stringResource(R.string.settings_theme),
                    subtitle = when (settings.themeMode) {
                        AppThemeMode.DARK -> stringResource(R.string.settings_theme_dark)
                        AppThemeMode.LIGHT -> stringResource(R.string.settings_theme_light)
                        AppThemeMode.SYSTEM -> stringResource(R.string.settings_theme_system)
                    },
                    onClick = { showThemeDialog = true },
                    testTag = "setting_theme"
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp))
                SettingClickRow(
                    icon = Icons.Rounded.Language,
                    title = stringResource(R.string.settings_language),
                    subtitle = if (settings.language == AppLanguage.URDU) {
                        stringResource(R.string.settings_lang_ur)
                    } else stringResource(R.string.settings_lang_en),
                    onClick = { showLangDialog = true },
                    testTag = "setting_language"
                )
            }
        }

        // Library & Privacy
        item {
            SettingsCard(title = "Library & Privacy") {
                SettingClickRow(
                    icon = Icons.Rounded.Lock,
                    title = stringResource(R.string.section_private_folder),
                    subtitle = stringResource(R.string.private_enter_title),
                    onClick = onOpenPrivateFolder,
                    testTag = "setting_private_folder"
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp))
                SettingClickRow(
                    icon = Icons.Rounded.Refresh,
                    title = stringResource(R.string.action_refresh),
                    subtitle = "Rescan local videos and audio files",
                    onClick = onRefreshLibrary
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp))
                SettingClickRow(
                    icon = Icons.Rounded.DeleteSweep,
                    title = stringResource(R.string.settings_clear_history),
                    subtitle = "Reset recent history and resume positions",
                    onClick = { showClearConfirm = true }
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp))
                SettingClickRow(
                    icon = Icons.Rounded.Security,
                    title = stringResource(R.string.settings_permissions),
                    subtitle = "Manage media and notification permissions",
                    onClick = onOpenPermissions
                )
            }
        }

        // App Updates section
        item {
            SettingsCard(title = stringResource(R.string.settings_updates_section)) {
                val repoLabel = updateState.activeRepo.ifBlank { "Tap to configure GitHub owner/repo" }
                val checkSub = when {
                    updateState.isChecking -> "Checking GitHub Releases…"
                    updateState.isDownloading -> "Downloading update… ${updateState.downloadPercent}%"
                    !updateState.statusMessage.isNullOrBlank() -> updateState.statusMessage
                    updateState.lastCheckedLabel.isNotBlank() -> "v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE}) · ${updateState.lastCheckedLabel}"
                    else -> "Installed: v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})"
                }
                SettingClickRow(
                    icon = Icons.Rounded.SystemUpdate,
                    title = stringResource(R.string.settings_check_updates),
                    subtitle = checkSub,
                    onClick = onCheckForUpdates,
                    testTag = "check_updates_btn"
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp))
                SettingClickRow(
                    icon = Icons.Rounded.Update,
                    title = stringResource(R.string.settings_update_source),
                    subtitle = repoLabel,
                    onClick = { showRepoDialog = true },
                    testTag = "update_source_btn"
                )
            }
        }

        // About card
        item {
            SettingsCard(title = stringResource(R.string.settings_about)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Info, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.brand_full_name),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                    Text(
                        text = stringResource(R.string.brand_developer),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Version ${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE}) · ${BuildConfig.APPLICATION_ID}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = stringResource(R.string.brand_tagline),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Dual Engine: AndroidX Media3 ExoPlayer 1.6.1 + LibVLC 3.6.5\n" +
                            "MX-style Volume Booster (100%–200%) · Frame-Only Screenshot · Advanced Lock Center",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    if (showEngineDialog) {
        RadioOptionDialog(
            title = stringResource(R.string.settings_engine),
            options = listOf(
                PlaybackEngine.AUTO to "Auto (Media3, fallback to LibVLC)",
                PlaybackEngine.MEDIA3 to "Media3 ExoPlayer",
                PlaybackEngine.LIBVLC to "LibVLC"
            ),
            selected = settings.defaultEngine,
            onSelect = { onEngineChange(it); showEngineDialog = false },
            onDismiss = { showEngineDialog = false }
        )
    }

    if (showDecoderDialog) {
        RadioOptionDialog(
            title = stringResource(R.string.settings_decoder),
            options = listOf(
                DecoderMode.AUTO to "Auto",
                DecoderMode.HARDWARE to "Hardware Accelerated",
                DecoderMode.SOFTWARE to "Software Decoding (LibVLC)"
            ),
            selected = settings.decoderMode,
            onSelect = { onDecoderChange(it); showDecoderDialog = false },
            onDismiss = { showDecoderDialog = false }
        )
    }

    if (showThemeDialog) {
        RadioOptionDialog(
            title = stringResource(R.string.settings_theme),
            options = listOf(
                AppThemeMode.DARK to stringResource(R.string.settings_theme_dark),
                AppThemeMode.LIGHT to stringResource(R.string.settings_theme_light),
                AppThemeMode.SYSTEM to stringResource(R.string.settings_theme_system)
            ),
            selected = settings.themeMode,
            onSelect = { onThemeChange(it); showThemeDialog = false },
            onDismiss = { showThemeDialog = false }
        )
    }

    if (showLangDialog) {
        RadioOptionDialog(
            title = stringResource(R.string.settings_language),
            options = listOf(
                AppLanguage.ENGLISH to stringResource(R.string.settings_lang_en),
                AppLanguage.URDU to stringResource(R.string.settings_lang_ur)
            ),
            selected = settings.language,
            onSelect = { onLanguageChange(it); showLangDialog = false },
            onDismiss = { showLangDialog = false }
        )
    }

    if (showSpeedDialog) {
        RadioOptionDialog(
            title = stringResource(R.string.settings_speed),
            options = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f).map { it to "${it}x" },
            selected = settings.defaultSpeed,
            onSelect = { onSpeedChange(it); showSpeedDialog = false },
            onDismiss = { showSpeedDialog = false }
        )
    }

    if (showSubtitleDialog) {
        val style = settings.subtitleStyle
        AlertDialog(
            onDismissRequest = { showSubtitleDialog = false },
            title = { Text(stringResource(R.string.settings_subtitles)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("${stringResource(R.string.sub_size)}: ${style.sizeSp.toInt()}sp")
                    Slider(
                        value = style.sizeSp,
                        onValueChange = { onSubtitleStyleChange(style.copy(sizeSp = it)) },
                        valueRange = 12f..32f
                    )
                    Text("${stringResource(R.string.sub_position)}: ${style.bottomPaddingDp.toInt()}dp")
                    Slider(
                        value = style.bottomPaddingDp,
                        onValueChange = { onSubtitleStyleChange(style.copy(bottomPaddingDp = it)) },
                        valueRange = 20f..180f
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showSubtitleDialog = false }) { Text(stringResource(R.string.action_close)) }
            }
        )
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text(stringResource(R.string.dialog_clear_history_title)) },
            text = { Text(stringResource(R.string.dialog_clear_history_msg)) },
            confirmButton = {
                Button(
                    onClick = { onClearHistory(); showClearConfirm = false },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(stringResource(R.string.action_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }

    if (updateState.showUpdateDialog) {
        AppUpdateStatusDialog(
            state = updateState,
            onDownload = onDownloadUpdate,
            onCancelDownload = onCancelUpdateDownload,
            onInstall = onInstallUpdate,
            onConfigureRepo = {
                onDismissUpdateDialog()
                showRepoDialog = true
            },
            onDismiss = onDismissUpdateDialog
        )
    }

    if (showRepoDialog) {
        ConfigureUpdateRepoDialog(
            currentRepo = updateState.activeRepo,
            onSave = {
                onSaveUpdateRepo(it)
                showRepoDialog = false
            },
            onDismiss = { showRepoDialog = false }
        )
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column { content() }
        }
    }
}

@Composable
private fun SettingClickRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    testTag: String? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .let { if (testTag != null) it.testTag(testTag) else it }
            .padding(horizontal = 14.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SettingSwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun <T> RadioOptionDialog(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                options.forEach { (value, label) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(value) }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = value == selected, onClick = { onSelect(value) })
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(label)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
        }
    )
}
