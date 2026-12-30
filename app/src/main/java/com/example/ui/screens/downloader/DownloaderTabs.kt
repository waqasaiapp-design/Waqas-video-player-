package com.example.ui.screens.downloader

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.example.downloader.DownloadRecord
import com.example.downloader.DownloadStatus
import com.example.downloader.DownloaderSettings
import com.example.downloader.formatByteSize
import com.example.downloader.formatEta
import com.example.downloader.formatSpeed
import com.example.ui.theme.AzureBlue
import com.example.ui.theme.CinemaAmber
import com.example.ui.theme.CyanContainer
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ErrorRed
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.SlateContainer
import com.example.ui.theme.SlateOutline
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ActiveDownloadsTab(
    items: List<DownloadRecord>,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onCancel: (String) -> Unit,
    onRetry: (String) -> Unit,
    onGoHome: () -> Unit
) {
    if (items.isEmpty()) {
        DownloaderEmptyState(
            icon = Icons.Rounded.CloudDownload,
            title = "No Active Downloads",
            subtitle = "Paste an authorized direct video or image URL on the Home tab to start a real download.",
            actionLabel = "Paste Link",
            onAction = onGoHome
        )
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 100.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(items, key = { it.id }) { item ->
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = SlateContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, ElectricCyan.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(CyanContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (item.isImage) Icons.Rounded.Image else Icons.Rounded.VideoLibrary,
                                contentDescription = null,
                                tint = ElectricCyan,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.fileName,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${item.platform.displayName} · ${item.status.name}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (item.status == DownloadStatus.PAUSED) CinemaAmber else ElectricCyan
                            )
                        }
                        Text(
                            text = if (item.totalBytes > 0L) "${item.progressPercent}%" else "…",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = ElectricCyan
                        )
                    }

                    if (item.totalBytes > 0L) {
                        LinearProgressIndicator(
                            progress = { item.progressFraction },
                            color = if (item.status == DownloadStatus.PAUSED) CinemaAmber else ElectricCyan,
                            trackColor = ObsidianCanvas,
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                        )
                    } else {
                        LinearProgressIndicator(
                            color = ElectricCyan,
                            trackColor = ObsidianCanvas,
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val sizeText = if (item.totalBytes > 0L) {
                            "${formatByteSize(item.downloadedBytes)} / ${formatByteSize(item.totalBytes)}"
                        } else {
                            formatByteSize(item.downloadedBytes)
                        }
                        val speedText = formatSpeed(item.speedBytesPerSec)
                        val etaText = formatEta(item.etaSeconds)
                        Text(
                            text = listOf(sizeText, speedText, etaText).filter { it.isNotBlank() }.joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Row {
                            if (item.status == DownloadStatus.DOWNLOADING && item.supportsRangeResume) {
                                IconButton(onClick = { onPause(item.id) }) {
                                    Icon(Icons.Rounded.Pause, contentDescription = "Pause", tint = CinemaAmber)
                                }
                            } else if (item.status == DownloadStatus.PAUSED) {
                                IconButton(onClick = { onResume(item.id) }) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = "Resume", tint = ElectricCyan)
                                }
                            } else if (item.status == DownloadStatus.FAILED) {
                                IconButton(onClick = { onRetry(item.id) }) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = "Retry", tint = ElectricCyan)
                                }
                            }
                            IconButton(onClick = { onCancel(item.id) }) {
                                Icon(Icons.Rounded.Cancel, contentDescription = "Cancel", tint = ErrorRed)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CompletedVideosTab(
    items: List<DownloadRecord>,
    onPlay: (Uri, String) -> Unit,
    onShare: (Uri, String, String) -> Unit,
    onDelete: (String) -> Unit,
    onGoHome: () -> Unit
) {
    var pendingDelete by remember { mutableStateOf<DownloadRecord?>(null) }

    if (items.isEmpty()) {
        DownloaderEmptyState(
            icon = Icons.Rounded.VideoLibrary,
            title = "No Downloaded Videos Yet",
            subtitle = "Completed videos are saved to Movies/WAQAS VIDEO DOWNLOADS and appear automatically in your Gallery.",
            actionLabel = "Go to Home",
            onAction = onGoHome
        )
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 100.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(items, key = { it.id }) { item ->
            val fileUri = remember(item.savedUriString) { runCatching { Uri.parse(item.savedUriString) }.getOrNull() }
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = SlateContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, SlateOutline.copy(alpha = 0.6f), RoundedCornerShape(18.dp))
                    .clip(RoundedCornerShape(18.dp))
                    .clickable {
                        if (fileUri != null) onPlay(fileUri, item.mimeType)
                    }
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 76.dp, height = 56.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(ObsidianCanvas),
                        contentAlignment = Alignment.Center
                    ) {
                        if (fileUri != null) {
                            AsyncImage(
                                model = fileUri,
                                contentDescription = item.fileName,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        Icon(
                            Icons.Rounded.PlayCircle,
                            contentDescription = "Play video",
                            tint = ElectricCyan,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.fileName,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = listOf(item.formatLabel, item.qualityLabel, formatByteSize(item.totalBytes))
                                .filter { it.isNotBlank() && it != "Unknown" }
                                .joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall,
                            color = ElectricCyan
                        )
                        Text(
                            text = item.savedAbsolutePath.ifBlank { "Movies/WAQAS VIDEO DOWNLOADS" },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (fileUri != null) {
                        IconButton(onClick = { onShare(fileUri, item.mimeType, item.fileName) }) {
                            Icon(Icons.Rounded.Share, contentDescription = "Share video", tint = AzureBlue)
                        }
                    }
                    IconButton(onClick = { pendingDelete = item }) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete video", tint = ErrorRed)
                    }
                }
            }
        }
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = SlateContainer,
            title = { Text("Delete Downloaded Video?") },
            text = { Text("This will remove \"${target.fileName}\" from your device and download history.") },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } },
            confirmButton = {
                Button(onClick = {
                    onDelete(target.id)
                    pendingDelete = null
                }) { Text("Delete", color = ErrorRed) }
            }
        )
    }
}

@Composable
fun InstagramPhotosTab(
    items: List<DownloadRecord>,
    onShare: (Uri, String, String) -> Unit,
    onDelete: (String) -> Unit,
    onGoHome: () -> Unit
) {
    var viewingItem by remember { mutableStateOf<DownloadRecord?>(null) }
    var pendingDelete by remember { mutableStateOf<DownloadRecord?>(null) }

    if (items.isEmpty()) {
        DownloaderEmptyState(
            icon = Icons.Rounded.Image,
            title = "No Downloaded Photos Yet",
            subtitle = "Verified Instagram & direct images save in original quality to Pictures/WAQAS INSTAGRAM PHOTOS.",
            actionLabel = "Download Photo",
            onAction = onGoHome
        )
        return
    }

    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 100.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        items(items, key = { it.id }) { item ->
            val fileUri = remember(item.savedUriString) { runCatching { Uri.parse(item.savedUriString) }.getOrNull() }
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = SlateContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, SlateOutline.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { viewingItem = item }
            ) {
                Column {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .background(ObsidianCanvas),
                        contentAlignment = Alignment.Center
                    ) {
                        if (fileUri != null) {
                            AsyncImage(
                                model = fileUri,
                                contentDescription = item.fileName,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Icon(Icons.Rounded.Image, contentDescription = null, tint = ElectricCyan)
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 10.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.fileName,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = listOf(item.formatLabel, item.qualityLabel, formatByteSize(item.totalBytes))
                                    .filter { it.isNotBlank() && it != "Unknown" }
                                    .joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall,
                                color = ElectricCyan,
                                maxLines = 1
                            )
                        }
                        IconButton(onClick = { pendingDelete = item }) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete photo", tint = ErrorRed, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }

    viewingItem?.let { item ->
        val fileUri = remember(item.savedUriString) { runCatching { Uri.parse(item.savedUriString) }.getOrNull() }
        var scale by remember(item.id) { mutableFloatStateOf(1f) }
        var offset by remember(item.id) { mutableStateOf(Offset.Zero) }
        Dialog(
            onDismissRequest = { viewingItem = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .pointerInput(item.id) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val next = (scale * zoom).coerceIn(1f, 5f)
                            scale = next
                            offset = if (next > 1f) offset + pan else Offset.Zero
                        }
                    }
            ) {
                if (fileUri != null) {
                    AsyncImage(
                        model = fileUri,
                        contentDescription = item.fileName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer(
                                scaleX = scale,
                                scaleY = scale,
                                translationX = offset.x,
                                translationY = offset.y
                            )
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .background(Color.Black.copy(alpha = 0.65f))
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { viewingItem = null }) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close", tint = Color.White)
                    }
                    Text(
                        text = item.fileName,
                        color = Color.White,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (fileUri != null) {
                        IconButton(onClick = { onShare(fileUri, item.mimeType, item.fileName) }) {
                            Icon(Icons.Rounded.Share, contentDescription = "Share photo", tint = ElectricCyan)
                        }
                    }
                    IconButton(onClick = {
                        pendingDelete = item
                        viewingItem = null
                    }) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete", tint = ErrorRed)
                    }
                }
            }
        }
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = SlateContainer,
            title = { Text("Delete Downloaded Photo?") },
            text = { Text("This will remove \"${target.fileName}\" from your Gallery and download history.") },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } },
            confirmButton = {
                Button(onClick = {
                    onDelete(target.id)
                    pendingDelete = null
                }) { Text("Delete", color = ErrorRed) }
            }
        )
    }
}

@Composable
fun DownloadHistoryTab(
    items: List<DownloadRecord>,
    onRetry: (String) -> Unit,
    onDelete: (String) -> Unit,
    onClearAll: () -> Unit
) {
    var confirmClear by remember { mutableStateOf(false) }

    if (items.isEmpty()) {
        DownloaderEmptyState(
            icon = Icons.Rounded.History,
            title = "Download History is Empty",
            subtitle = "Completed, failed, and cancelled downloads will appear here.",
            actionLabel = null,
            onAction = {}
        )
        return
    }

    val fmt = remember { SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 100.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("${items.size} record(s)", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = { confirmClear = true }, modifier = Modifier.testTag("dl_clear_history_btn")) {
                    Icon(Icons.Rounded.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Clear History")
                }
            }
        }
        items(items, key = { it.id }) { item ->
            val accent = when (item.status) {
                DownloadStatus.COMPLETED -> ElectricCyan
                DownloadStatus.FAILED -> ErrorRed
                else -> CinemaAmber
            }
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = SlateContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, accent.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = when (item.status) {
                            DownloadStatus.COMPLETED -> Icons.Rounded.CheckCircle
                            DownloadStatus.FAILED -> Icons.Rounded.ErrorOutline
                            else -> Icons.Rounded.Cancel
                        },
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.fileName,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${item.platform.displayName} · ${item.status.name} · ${fmt.format(Date(item.updatedAtMs))}",
                            style = MaterialTheme.typography.labelSmall,
                            color = accent
                        )
                        if (!item.errorMessage.isNullOrBlank()) {
                            Text(
                                text = item.errorMessage,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2
                            )
                        }
                    }
                    if (item.status == DownloadStatus.FAILED || item.status == DownloadStatus.CANCELLED) {
                        IconButton(onClick = { onRetry(item.id) }) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Retry download", tint = ElectricCyan)
                        }
                    }
                    IconButton(onClick = { onDelete(item.id) }) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove from history", tint = ErrorRed)
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = SlateContainer,
            title = { Text("Clear Download History?") },
            text = { Text("This clears history records only. Already downloaded videos and photos stay safe in your Gallery.") },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
            confirmButton = {
                Button(onClick = {
                    onClearAll()
                    confirmClear = false
                }) { Text("Clear") }
            }
        )
    }
}

@Composable
fun DownloaderSettingsTab(
    settings: DownloaderSettings,
    onWifiOnlyChange: (Boolean) -> Unit,
    onNotificationsChange: (Boolean) -> Unit,
    onAutoRefreshChange: (Boolean) -> Unit,
    onMaxConcurrentChange: (Int) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 100.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            SettingToggleCard(
                title = "Wi-Fi Only Downloads",
                subtitle = "Pause or block new downloads when on mobile data.",
                checked = settings.wifiOnly,
                onCheckedChange = onWifiOnlyChange
            )
        }
        item {
            SettingToggleCard(
                title = "Download Notifications",
                subtitle = "Show real-time progress bar and Cancel button in notification shade.",
                checked = settings.notificationsEnabled,
                onCheckedChange = onNotificationsChange
            )
        }
        item {
            SettingToggleCard(
                title = "Auto-Refresh Media Gallery",
                subtitle = "Immediately update Videos & Photos Gallery after each completed download.",
                checked = settings.autoRefreshGallery,
                onCheckedChange = onAutoRefreshChange
            )
        }
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = SlateContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, SlateOutline.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Max Simultaneous Downloads", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(1, 2, 3).forEach { count ->
                            FilterChip(
                                selected = settings.maxConcurrentDownloads == count,
                                onClick = { onMaxConcurrentChange(count) },
                                label = { Text("$count at once") }
                            )
                        }
                    }
                }
            }
        }
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = SlateContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, ElectricCyan.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.Folder, contentDescription = null, tint = ElectricCyan, modifier = Modifier.size(20.dp))
                        Text("Save Locations", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                    }
                    Text("• Videos: Movies/WAQAS VIDEO DOWNLOADS", style = MaterialTheme.typography.bodySmall)
                    Text("• Photos: Pictures/WAQAS INSTAGRAM PHOTOS", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = SlateContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, SlateOutline.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
            ) {
                Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
                    Icon(Icons.Rounded.Shield, contentDescription = null, tint = AzureBlue, modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Built by WAQAS POS SOFTWARE. Respects platform policies and Android 14–16 MediaStore & foreground service rules. No cookies, login bypasses, hidden scrapers, or DRM circumvention are ever used.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingToggleCard(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = SlateContainer,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, SlateOutline.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(modifier = Modifier.width(10.dp))
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        }
    }
}

@Composable
private fun DownloaderEmptyState(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    actionLabel: String?,
    onAction: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(78.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(CyanContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = ElectricCyan, modifier = Modifier.size(38.dp))
        }
        Spacer(modifier = Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold), textAlign = TextAlign.Center)
        Spacer(modifier = Modifier.height(6.dp))
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (actionLabel != null) {
            Spacer(modifier = Modifier.height(18.dp))
            Button(onClick = onAction, modifier = Modifier.height(48.dp)) {
                Text(actionLabel)
            }
        }
    }
}
