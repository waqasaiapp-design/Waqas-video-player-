package com.example.ui.screens.lockcenter

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.VideoCall
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.MediaItemModel
import com.example.data.formatDuration
import com.example.security.VaultEntry
import com.example.security.VaultRepository
import com.example.ui.components.VideoListRow
import com.example.ui.components.VideoThumbnail
import com.example.ui.theme.AzureBlue
import com.example.ui.theme.CyanContainer
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ErrorRed
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.SlateContainer
import com.example.ui.theme.SlateOutline
import kotlinx.coroutines.launch

@Composable
fun VaultVideoScreen(
    encryptedVideos: List<VaultEntry>,
    legacyPrivateVideos: List<MediaItemModel>,
    vaultRepository: VaultRepository,
    onImportVideos: (List<Uri>) -> Unit,
    onPlayDecryptedVideo: (MediaItemModel) -> Unit,
    onRestoreVaultVideo: (VaultEntry) -> Unit,
    onExportVideoCopy: (VaultEntry) -> Unit,
    onDeleteVaultVideo: (VaultEntry) -> Unit,
    onPlayLegacyVideo: (MediaItemModel, List<MediaItemModel>) -> Unit,
    onRestoreLegacyVideo: (MediaItemModel) -> Unit,
    onToggleLegacyFavorite: (MediaItemModel) -> Unit,
    onShareLegacy: (MediaItemModel) -> Unit,
    onRenameLegacy: (MediaItemModel) -> Unit,
    onDeleteLegacy: (MediaItemModel) -> Unit,
    onInfoLegacy: (MediaItemModel) -> Unit,
    onAddPlaylistLegacy: (MediaItemModel) -> Unit,
    onAddQueueLegacy: (MediaItemModel) -> Unit,
    onPlayAudioLegacy: (MediaItemModel, List<MediaItemModel>) -> Unit,
    entriesStillInGallery: Set<String> = emptySet(),
    onRemoveOriginalFromGallery: (VaultEntry) -> Unit = {},
    onRemoveAllOriginalsFromGallery: () -> Unit = {},
    libraryVideos: List<MediaItemModel> = emptyList(),
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var preparingEntry by remember { mutableStateOf<VaultEntry?>(null) }
    var prepareProgress by remember { mutableFloatStateOf(0f) }
    var prepareError by remember { mutableStateOf<String?>(null) }
    var restoreConfirm by remember { mutableStateOf<VaultEntry?>(null) }
    var deleteConfirm by remember { mutableStateOf<VaultEntry?>(null) }
    var showLibraryPicker by remember { mutableStateOf(false) }
    var selectedPickerUris by remember { mutableStateOf<Set<String>>(emptySet()) }

    val multiVideoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 25)
    ) { uris ->
        if (uris.isNotEmpty()) onImportVideos(uris)
    }

    val openVideoPicker: () -> Unit = {
        if (libraryVideos.isNotEmpty()) {
            selectedPickerUris = emptySet()
            showLibraryPicker = true
        } else {
            multiVideoPicker.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
            )
        }
    }

    fun launchSecurePlayback(entry: VaultEntry) {
        preparingEntry = entry
        prepareProgress = 0f
        prepareError = null
        scope.launch {
            vaultRepository.prepareVideoPlaybackFile(entry) { frac ->
                prepareProgress = frac
            }.onSuccess { sandboxFile ->
                preparingEntry = null
                val nowSec = entry.addedAtMs / 1000L
                val model = MediaItemModel(
                    id = "vault_${entry.id}",
                    uriString = Uri.fromFile(sandboxFile).toString(),
                    title = entry.originalName,
                    fileName = entry.originalName,
                    folderName = "Private Vault",
                    folderPath = sandboxFile.parent ?: "",
                    mimeType = entry.mimeType,
                    durationMs = entry.durationMs,
                    sizeBytes = entry.originalSizeBytes,
                    dateAddedSec = nowSec,
                    dateModifiedSec = nowSec,
                    isVideo = true,
                    width = entry.width,
                    height = entry.height,
                    isPrivate = true
                )
                onPlayDecryptedVideo(model)
            }.onFailure { err ->
                prepareError = err.message ?: "Unable to decrypt video for playback."
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianCanvas)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack, modifier = Modifier.testTag("video_vault_back")) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Video Vault",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "${encryptedVideos.size} encrypted video${if (encryptedVideos.size == 1) "" else "s"} · Chunked AES-256-GCM",
                        style = MaterialTheme.typography.labelSmall,
                        color = ElectricCyan
                    )
                }
            }

            if (encryptedVideos.isEmpty() && legacyPrivateVideos.isEmpty()) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    PulsingShieldBadge(size = 84.dp)
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = "No Locked Videos Yet",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Select one or multiple videos to encrypt in chunks and play securely inside WAQAS VIDEO PLAYER. Large 4K videos are streamed safely without crashing.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(18.dp))
                    Button(
                        onClick = openVideoPicker,
                        modifier = Modifier.testTag("video_vault_import_btn")
                    ) {
                        Icon(Icons.Rounded.VideoCall, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Lock Videos")
                    }
                }
            } else {
                val remainingGalleryVideos = remember(encryptedVideos, entriesStillInGallery) {
                    encryptedVideos.filter { it.id in entriesStillInGallery }
                }
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (remainingGalleryVideos.isNotEmpty()) {
                        item(key = "still_in_gallery_banner") {
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("video_vault_gallery_banner"),
                                shape = RoundedCornerShape(16.dp),
                                color = SlateContainer
                            ) {
                                Column(
                                    modifier = Modifier
                                        .border(
                                            1.dp,
                                            ElectricCyan.copy(alpha = 0.65f),
                                            RoundedCornerShape(16.dp)
                                        )
                                        .padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.WarningAmber,
                                            contentDescription = null,
                                            tint = ElectricCyan,
                                            modifier = Modifier.size(22.dp)
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "${remainingGalleryVideos.size} locked video${if (remainingGalleryVideos.size == 1) " is" else "s are"} still in Gallery",
                                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                            )
                                            Text(
                                                text = "Remove original${if (remainingGalleryVideos.size == 1) "" else "s"} from your mobile Gallery. Locked copies stay safe here.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    Button(
                                        onClick = onRemoveAllOriginalsFromGallery,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("video_vault_remove_all_gallery_btn")
                                    ) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null)
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text("Remove from Gallery")
                                    }
                                }
                            }
                        }
                    }
                    items(encryptedVideos, key = { it.id }) { entry ->
                        val stillInGallery = entry.id in entriesStillInGallery
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .clickable { launchSecurePlayback(entry) },
                            shape = RoundedCornerShape(16.dp),
                            color = SlateContainer
                        ) {
                            Column(
                                modifier = Modifier
                                    .border(1.dp, SlateOutline.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
                                    .padding(12.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .size(56.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(CyanContainer),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            Icons.Rounded.PlayCircle,
                                            contentDescription = null,
                                            tint = ElectricCyan,
                                            modifier = Modifier.size(30.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = entry.originalName,
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Spacer(modifier = Modifier.height(3.dp))
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                Icons.Rounded.Lock,
                                                contentDescription = null,
                                                tint = ElectricCyan,
                                                modifier = Modifier.size(12.dp)
                                            )
                                            Text(
                                                text = buildString {
                                                    append("AES-256")
                                                    if (entry.originalSizeBytes > 0) append(" · ${formatVaultBytes(entry.originalSizeBytes)}")
                                                    if (entry.durationMs > 0) append(" · ${formatDuration(entry.durationMs)}")
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        if (stillInGallery) {
                                            Text(
                                                text = "Still in mobile Gallery",
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                                color = ElectricCyan
                                            )
                                        }
                                    }
                                    IconButton(
                                        onClick = { restoreConfirm = entry },
                                        modifier = Modifier.testTag("video_vault_restore_${entry.id}")
                                    ) {
                                        Icon(Icons.Rounded.Restore, contentDescription = "Restore to gallery", tint = ElectricCyan)
                                    }
                                    IconButton(
                                        onClick = { deleteConfirm = entry },
                                        modifier = Modifier.testTag("video_vault_delete_${entry.id}")
                                    ) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete video", tint = ErrorRed)
                                    }
                                }
                                if (stillInGallery) {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    OutlinedButton(
                                        onClick = { onRemoveOriginalFromGallery(entry) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("video_vault_remove_gallery_${entry.id}")
                                    ) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Remove original from Gallery")
                                    }
                                }
                            }
                        }
                    }

                    if (legacyPrivateVideos.isNotEmpty()) {
                        item {
                            Spacer(modifier = Modifier.height(8.dp))
                            HorizontalDivider(color = SlateOutline.copy(alpha = 0.5f))
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Previously Hidden Videos (${legacyPrivateVideos.size})",
                                style = MaterialTheme.typography.labelLarge,
                                color = AzureBlue
                            )
                        }
                        items(legacyPrivateVideos, key = { "legacy_${it.id}" }) { item ->
                            VideoListRow(
                                item = item,
                                onClick = { onPlayLegacyVideo(item, legacyPrivateVideos) },
                                onFavoriteClick = { onToggleLegacyFavorite(item) },
                                onShareClick = { onShareLegacy(item) },
                                onRenameClick = { onRenameLegacy(item) },
                                onDeleteClick = { onDeleteLegacy(item) },
                                onInfoClick = { onInfoLegacy(item) },
                                onAddPlaylistClick = { onAddPlaylistLegacy(item) },
                                onAddQueueClick = { onAddQueueLegacy(item) },
                                onPlayAudioClick = { onPlayAudioLegacy(item, legacyPrivateVideos) },
                                onTogglePrivateClick = { onRestoreLegacyVideo(item) }
                            )
                        }
                    }
                }
            }
        }

        if (encryptedVideos.isNotEmpty() || legacyPrivateVideos.isNotEmpty()) {
            FloatingActionButton(
                onClick = openVideoPicker,
                containerColor = ElectricCyan,
                contentColor = ObsidianCanvas,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 20.dp, bottom = 24.dp)
                    .testTag("video_vault_fab")
            ) {
                Icon(Icons.Rounded.VideoCall, contentDescription = "Lock more videos")
            }
        }
    }

    if (preparingEntry != null) {
        AlertDialog(
            onDismissRequest = { if (prepareError != null) preparingEntry = null },
            containerColor = SlateContainer,
            title = { Text(if (prepareError != null) "Playback Error" else "Unlocking Video") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (prepareError != null) {
                        Text(prepareError!!, color = ErrorRed, style = MaterialTheme.typography.bodySmall)
                    } else {
                        Text(
                            "Decrypting \"${preparingEntry!!.originalName}\" into isolated app playback sandbox…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        LinearProgressIndicator(
                            progress = { prepareProgress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                            color = ElectricCyan
                        )
                    }
                }
            },
            confirmButton = {
                if (prepareError != null) {
                    TextButton(onClick = { preparingEntry = null }) { Text("Close") }
                }
            }
        )
    }

    restoreConfirm?.let { entry ->
        AlertDialog(
            onDismissRequest = { restoreConfirm = null },
            containerColor = SlateContainer,
            title = { Text("Restore or Export Video?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val targetFolder = entry.originalRelativePath.trim().trimEnd('/').ifBlank { "Movies/WAQAS RESTORED" }
                    Text(
                        "Choose how to save \"${entry.originalName}\" back to $targetFolder:",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedButton(
                        onClick = {
                            onExportVideoCopy(entry)
                            restoreConfirm = null
                        },
                        modifier = Modifier.fillMaxWidth().testTag("video_vault_export_copy_btn")
                    ) {
                        Text("Export Copy (Keep Locked in Vault)")
                    }
                }
            },
            dismissButton = { TextButton(onClick = { restoreConfirm = null }) { Text("Cancel") } },
            confirmButton = {
                Button(
                    onClick = {
                        onRestoreVaultVideo(entry)
                        restoreConfirm = null
                    },
                    modifier = Modifier.testTag("video_vault_restore_move_btn")
                ) { Text("Restore & Unlock") }
            }
        )
    }

    deleteConfirm?.let { entry ->
        AlertDialog(
            onDismissRequest = { deleteConfirm = null },
            containerColor = SlateContainer,
            title = { Text("Delete Private Video?") },
            text = {
                Text(
                    "\"${entry.originalName}\" will be permanently removed from your encrypted vault.",
                    style = MaterialTheme.typography.bodySmall
                )
            },
            dismissButton = { TextButton(onClick = { deleteConfirm = null }) { Text("Cancel") } },
            confirmButton = {
                Button(onClick = {
                    onDeleteVaultVideo(entry)
                    deleteConfirm = null
                }) { Text("Delete", color = ErrorRed) }
            }
        )
    }

    if (showLibraryPicker) {
        val visibleLibraryVideos = remember(libraryVideos) {
            libraryVideos.filter { it.uriString.isNotBlank() && !it.isPrivate }
        }
        AlertDialog(
            onDismissRequest = { showLibraryPicker = false },
            containerColor = SlateContainer,
            title = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Select Videos to Lock",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "Direct Gallery links ensure originals are removed cleanly after locking.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .testTag("video_vault_library_picker_list"),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(visibleLibraryVideos, key = { it.id }) { item ->
                            val isSelected = item.uriString in selectedPickerUris
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .border(
                                        width = 1.dp,
                                        color = if (isSelected) ElectricCyan else SlateOutline.copy(alpha = 0.45f),
                                        shape = RoundedCornerShape(12.dp)
                                    )
                                    .clickable {
                                        selectedPickerUris = if (isSelected) {
                                            selectedPickerUris - item.uriString
                                        } else {
                                            selectedPickerUris + item.uriString
                                        }
                                    }
                                    .testTag("video_vault_picker_item_${item.id}"),
                                color = if (isSelected) CyanContainer.copy(alpha = 0.35f) else ObsidianCanvas
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    VideoThumbnail(
                                        uriString = item.uriString,
                                        durationMs = item.durationMs,
                                        modifier = Modifier.size(width = 64.dp, height = 44.dp),
                                        isVideo = true
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.title.ifBlank { item.fileName },
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = buildString {
                                                if (item.folderName.isNotBlank()) append(item.folderName)
                                                if (item.sizeBytes > 0L) {
                                                    if (isNotEmpty()) append(" · ")
                                                    append(formatVaultBytes(item.sizeBytes))
                                                }
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Icon(
                                        imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                                        contentDescription = if (isSelected) "Selected" else "Not selected",
                                        tint = if (isSelected) ElectricCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            showLibraryPicker = false
                            multiVideoPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("video_vault_system_picker_btn")
                    ) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("System Picker")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showLibraryPicker = false }) {
                    Text("Cancel")
                }
            },
            confirmButton = {
                Button(
                    enabled = selectedPickerUris.isNotEmpty(),
                    onClick = {
                        val chosen = selectedPickerUris.mapNotNull { runCatching { Uri.parse(it) }.getOrNull() }
                        showLibraryPicker = false
                        selectedPickerUris = emptySet()
                        if (chosen.isNotEmpty()) {
                            onImportVideos(chosen)
                        }
                    },
                    modifier = Modifier.testTag("video_vault_picker_confirm_btn")
                ) {
                    Text(
                        if (selectedPickerUris.isEmpty()) "Lock & Remove"
                        else "Lock & Remove (${selectedPickerUris.size})"
                    )
                }
            }
        )
    }
}

private fun formatVaultBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(java.util.Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(java.util.Locale.US, "%.1f MB", mb)
    return String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0)
}
