package com.example.ui.screens

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.R
import com.example.data.db.DownloadEntity
import com.example.downloader.DownloadSaveLocation
import com.example.downloader.DownloadStatus
import com.example.downloader.DownloaderPlatform
import com.example.downloader.DownloaderTab
import com.example.downloader.DownloaderViewModel
import com.example.downloader.LinkInspectionResult
import com.example.share.formatEta
import com.example.share.formatSpeed
import com.example.share.formatTransferSize
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DownloaderScreen(
    viewModel: DownloaderViewModel,
    onOpenInPlayer: (DownloadEntity) -> Unit,
    onShareDownloaded: (DownloadEntity) -> Unit,
    onOpenSettings: () -> Unit
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val downloads by viewModel.downloads.collectAsStateWithLifecycle()
    val storage by viewModel.storageStatus.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    val activeItems = remember(downloads) {
        downloads.filter {
            it.status == DownloadStatus.QUEUED.name ||
                it.status == DownloadStatus.DOWNLOADING.name ||
                it.status == DownloadStatus.PAUSED.name ||
                it.status == DownloadStatus.FAILED.name
        }
    }
    val completedItems = remember(downloads) {
        downloads.filter { it.status == DownloadStatus.COMPLETED.name }
    }

    LaunchedEffect(uiState.toastMessage) {
        val msg = uiState.toastMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearToast()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Brand Header
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.surfaceContainer,
                                MaterialTheme.colorScheme.background
                            )
                        )
                    )
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.downloader_title),
                                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = "${stringResource(R.string.brand_full_name)} · Authorized Links",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        if (storage.freeBytes > 0L) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (storage.hasLowSpace) {
                                    MaterialTheme.colorScheme.errorContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Rounded.Storage, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = "${formatTransferSize(storage.freeBytes)} free",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                        }
                        IconButton(onClick = onOpenSettings, modifier = Modifier.testTag("dl_open_settings_btn")) {
                            Icon(Icons.Rounded.Settings, contentDescription = stringResource(R.string.nav_settings))
                        }
                    }

                    // Sub-tabs
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val tabs = listOf(
                            DownloaderTab.HOME to "Home",
                            DownloaderTab.ACTIVE to "Active (${activeItems.size})",
                            DownloaderTab.COMPLETED to "Videos (${completedItems.size})",
                            DownloaderTab.HISTORY to "History",
                            DownloaderTab.SETTINGS to "Settings"
                        )
                        items(tabs) { (tab, label) ->
                            FilterChip(
                                selected = uiState.selectedTab == tab,
                                onClick = { viewModel.selectTab(tab) },
                                label = { Text(label) },
                                modifier = Modifier.testTag("dl_tab_${tab.name.lowercase()}")
                            )
                        }
                    }
                }
            }

            when (uiState.selectedTab) {
                DownloaderTab.HOME -> {
                    DownloaderHomeBody(
                        context = context,
                        urlInput = uiState.urlInput,
                        isInspecting = uiState.isInspecting,
                        inspectionResult = uiState.inspectionResult,
                        selectedFormatId = uiState.selectedFormatId,
                        customFileName = uiState.customFileName,
                        selectedSaveLocation = uiState.selectedSaveLocation,
                        activeCount = activeItems.size,
                        completedCount = completedItems.size,
                        historyCount = downloads.size,
                        onUrlChange = { viewModel.updateUrlInput(it) },
                        onAnalyze = { viewModel.analyzeUrl() },
                        onDismissResult = { viewModel.dismissInspection() },
                        onSelectFormat = { viewModel.selectFormat(it) },
                        onFileNameChange = { viewModel.updateCustomFileName(it) },
                        onSaveLocationChange = { viewModel.selectSaveLocation(it) },
                        onStartDownload = { viewModel.startSelectedDownload() },
                        onOpenTab = { viewModel.selectTab(it) }
                    )
                }
                DownloaderTab.ACTIVE -> {
                    ActiveDownloadsBody(
                        items = activeItems,
                        onPause = { viewModel.pauseDownload(it) },
                        onResume = { viewModel.resumeDownload(it) },
                        onRetry = { viewModel.retryDownload(it) },
                        onCancel = { viewModel.cancelDownload(it) },
                        onDelete = { viewModel.requestDelete(it) }
                    )
                }
                DownloaderTab.COMPLETED -> {
                    CompletedDownloadsBody(
                        items = completedItems,
                        onOpenInPlayer = onOpenInPlayer,
                        onShare = onShareDownloaded,
                        onDelete = { viewModel.requestDelete(it) }
                    )
                }
                DownloaderTab.HISTORY -> {
                    HistoryDownloadsBody(
                        items = downloads,
                        onOpenInPlayer = onOpenInPlayer,
                        onRetry = { viewModel.retryDownload(it) },
                        onClearFinished = { viewModel.clearFinishedHistory() },
                        onDelete = { viewModel.requestDelete(it) }
                    )
                }
                DownloaderTab.SETTINGS -> {
                    DownloaderSettingsBody(
                        settings = uiState.settings,
                        storageFreeBytes = storage.freeBytes,
                        storageTotalBytes = storage.totalBytes,
                        onUpdateSettings = { viewModel.updateSettings(it) }
                    )
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 12.dp)
        )
    }

    // Never delete downloaded files without confirmation
    uiState.pendingDelete?.let { target ->
        var deleteFileToo by remember(target.id) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { viewModel.dismissDelete() },
            title = { Text("Remove Download?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(target.fileName, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                    if (target.status == DownloadStatus.COMPLETED.name) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.clickable { deleteFileToo = !deleteFileToo }
                        ) {
                            Checkbox(checked = deleteFileToo, onCheckedChange = { deleteFileToo = it })
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Also delete file from phone storage", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.confirmDelete(deleteFileToo) },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Confirm")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissDelete() }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun DownloaderHomeBody(
    context: Context,
    urlInput: String,
    isInspecting: Boolean,
    inspectionResult: LinkInspectionResult?,
    selectedFormatId: String?,
    customFileName: String,
    selectedSaveLocation: DownloadSaveLocation,
    activeCount: Int,
    completedCount: Int,
    historyCount: Int,
    onUrlChange: (String) -> Unit,
    onAnalyze: () -> Unit,
    onDismissResult: () -> Unit,
    onSelectFormat: (String) -> Unit,
    onFileNameChange: (String) -> Unit,
    onSaveLocationChange: (DownloadSaveLocation) -> Unit,
    onStartDownload: () -> Unit,
    onOpenTab: (DownloaderTab) -> Unit
) {
    val focusManager = LocalFocusManager.current
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 128.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Paste Link Card
        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.dl_paste_hint),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = onUrlChange,
                        singleLine = false,
                        maxLines = 2,
                        leadingIcon = { Icon(Icons.Rounded.Link, contentDescription = null) },
                        trailingIcon = {
                            if (urlInput.isNotEmpty()) {
                                IconButton(onClick = { onUrlChange("") }) {
                                    Icon(Icons.Rounded.Close, contentDescription = "Clear")
                                }
                            } else {
                                IconButton(
                                    onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        if (cm?.hasPrimaryClip() == true) {
                                            val clipItem = cm.primaryClip?.getItemAt(0)
                                            val clipText = clipItem?.coerceToText(context)?.toString().orEmpty()
                                            if (clipText.isNotBlank()) onUrlChange(clipText.trim())
                                        }
                                    }
                                ) {
                                    Icon(Icons.Rounded.ContentPaste, contentDescription = "Paste link")
                                }
                            }
                        },
                        placeholder = { Text("Paste Facebook, TikTok, or direct .mp4 URL") },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("dl_url_input")
                    )
                    Text(
                        text = "Tip: You can also tap Share → Waqas Player directly from Facebook, TikTok, or your browser.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = {
                            focusManager.clearFocus()
                            onAnalyze()
                        },
                        enabled = !isInspecting,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("dl_analyze_btn")
                    ) {
                        if (isInspecting) {
                            CircularProgressIndicator(
                                color = MaterialTheme.colorScheme.onPrimary,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Checking link…")
                        } else {
                            Icon(Icons.Rounded.Download, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.dl_button))
                        }
                    }
                }
            }
        }

        // Inspection Result Card (honest server response or platform restriction)
        inspectionResult?.let { result ->
            item {
                when (result) {
                    is LinkInspectionResult.Downloadable -> {
                        val opt = result.options.firstOrNull { it.id == selectedFormatId } ?: result.options.first()
                        Card(
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = Color(0xFF4ADE80))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Authorized Download Ready",
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                        )
                                        Text(
                                            text = "${result.platform.label} · ${result.contentKind.label}" +
                                                (result.httpStatus?.let { " · HTTP $it" } ?: ""),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                                        )
                                    }
                                    IconButton(onClick = onDismissResult) {
                                        Icon(Icons.Rounded.Close, contentDescription = "Dismiss")
                                    }
                                }
                                if (!result.title.isNullOrBlank() || !result.thumbnailUrl.isNullOrBlank()) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(Color.Black.copy(alpha = 0.16f))
                                            .padding(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (!result.thumbnailUrl.isNullOrBlank()) {
                                            AsyncImage(
                                                model = result.thumbnailUrl,
                                                contentDescription = result.title ?: result.platform.label,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier
                                                    .size(width = 88.dp, height = 54.dp)
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(Color.Black)
                                            )
                                            Spacer(modifier = Modifier.width(10.dp))
                                        }
                                        if (!result.title.isNullOrBlank()) {
                                            Text(
                                                text = result.title,
                                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                }
                                if (result.options.size > 1) {
                                    Text("Select format:", style = MaterialTheme.typography.labelSmall)
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        items(result.options) { candidate ->
                                            FilterChip(
                                                selected = candidate.id == opt.id,
                                                onClick = { onSelectFormat(candidate.id) },
                                                label = {
                                                    Text(
                                                        "${candidate.formatLabel}" +
                                                            if (candidate.sizeBytes > 0L) " · ${formatTransferSize(candidate.sizeBytes)}" else ""
                                                    )
                                                }
                                            )
                                        }
                                    }
                                }
                                OutlinedTextField(
                                    value = customFileName,
                                    onValueChange = onFileNameChange,
                                    singleLine = true,
                                    label = { Text("File name") },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Text(
                                    text = "${opt.formatLabel} · ${opt.resolutionLabel}" +
                                        (if (opt.sizeBytes > 0L) " · ${formatTransferSize(opt.sizeBytes)}" else " · Size unknown") +
                                        if (opt.supportsRangeResume) " · Pause/Resume OK" else " · Single-stream",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    DownloadSaveLocation.entries.forEach { loc ->
                                        FilterChip(
                                            selected = selectedSaveLocation == loc,
                                            onClick = { onSaveLocationChange(loc) },
                                            label = {
                                                Text(
                                                    if (loc == DownloadSaveLocation.MOVIES) "Movies/WAQAS VIDEO DOWNLOADS"
                                                    else "Downloads"
                                                )
                                            }
                                        )
                                    }
                                }
                                Button(
                                    onClick = onStartDownload,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp)
                                        .testTag("dl_start_confirmed_btn")
                                ) {
                                    Icon(Icons.Rounded.Download, contentDescription = null)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Start Real Download")
                                }
                            }
                        }
                    }

                    is LinkInspectionResult.RestrictedByPlatform -> {
                        Card(
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = if (result.isVerifiedAvailable) {
                                    MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f)
                                } else {
                                    MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f)
                                }
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = if (result.isVerifiedAvailable) Icons.Rounded.Info else Icons.Rounded.WarningAmber,
                                        contentDescription = null,
                                        tint = if (result.isVerifiedAvailable) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = when {
                                                result.loginRequired -> "${result.contentKind.label} Requires Login"
                                                result.isVerifiedAvailable -> "${result.contentKind.label} Verified (Official Save Only)"
                                                else -> "${result.contentKind.label} Restricted"
                                            },
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                        )
                                        if (result.diagnostics.isNotBlank()) {
                                            Text(
                                                text = result.diagnostics,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    IconButton(onClick = onDismissResult) {
                                        Icon(Icons.Rounded.Close, contentDescription = "Dismiss")
                                    }
                                }

                                // Real verified public metadata (title, creator, thumbnail)
                                if (!result.title.isNullOrBlank() || !result.thumbnailUrl.isNullOrBlank()) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(Color.Black.copy(alpha = 0.18f))
                                            .padding(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (!result.thumbnailUrl.isNullOrBlank()) {
                                            AsyncImage(
                                                model = result.thumbnailUrl,
                                                contentDescription = result.title ?: result.platform.label,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier
                                                    .size(width = 96.dp, height = 60.dp)
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(Color.Black)
                                            )
                                            Spacer(modifier = Modifier.width(10.dp))
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            if (!result.title.isNullOrBlank()) {
                                                Text(
                                                    text = result.title,
                                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            if (!result.authorName.isNullOrBlank()) {
                                                Text(
                                                    text = result.authorName,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.primary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }

                                if (result.resolvedUrl.isNotBlank() && result.resolvedUrl != result.originalUrl) {
                                    Text(
                                        text = "Resolved URL: ${result.resolvedUrl}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                Text(
                                    text = result.reason,
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                    text = "Not marked as downloaded: no authorized direct MP4 file was returned. Direct authorized links save to Movies/WAQAS VIDEO DOWNLOADS.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Button(
                                        onClick = {
                                            runCatching {
                                                val target = result.resolvedUrl.ifBlank {
                                                    result.originalUrl.ifBlank { result.platform.officialUrl }
                                                }
                                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)))
                                            }
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(Icons.Rounded.OpenInBrowser, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Open ${result.platform.label}", maxLines = 1)
                                    }
                                    OutlinedButton(onClick = onAnalyze) {
                                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Retry")
                                    }
                                }
                            }
                        }
                    }

                    is LinkInspectionResult.Error -> {
                        Card(
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(verticalAlignment = Alignment.Top) {
                                    Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(
                                        text = result.message,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(onClick = onDismissResult) {
                                        Icon(Icons.Rounded.Close, contentDescription = "Dismiss")
                                    }
                                }
                                Row(
                                    horizontalArrangement = Arrangement.End,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    OutlinedButton(onClick = onAnalyze) {
                                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Retry")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Quick counters row
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                QuickStatCard("Active", activeCount.toString(), Icons.Rounded.Download, { onOpenTab(DownloaderTab.ACTIVE) }, Modifier.weight(1f))
                QuickStatCard("Saved", completedCount.toString(), Icons.Rounded.VideoFile, { onOpenTab(DownloaderTab.COMPLETED) }, Modifier.weight(1f))
                QuickStatCard("History", historyCount.toString(), Icons.Rounded.History, { onOpenTab(DownloaderTab.HISTORY) }, Modifier.weight(1f))
            }
        }

        // Separate Platform Sections
        item {
            Text(
                text = "Platforms & Policies",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                modifier = Modifier.padding(top = 6.dp)
            )
        }
        items(DownloaderPlatform.entries) { platform ->
            PlatformPolicyCard(
                platform = platform,
                onOpenOfficial = {
                    if (platform.officialUrl.isNotBlank()) {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(platform.officialUrl)))
                        }
                    }
                }
            )
        }
    }
}

@Composable
private fun QuickStatCard(
    label: String,
    count: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(icon, contentDescription = label, tint = MaterialTheme.colorScheme.primary)
            Text(count, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PlatformPolicyCard(
    platform: DownloaderPlatform,
    onOpenOfficial: () -> Unit
) {
    val accent = when (platform) {
        DownloaderPlatform.YOUTUBE -> Color(0xFFEF4444)
        DownloaderPlatform.TIKTOK -> Color(0xFF06B6D4)
        DownloaderPlatform.FACEBOOK -> Color(0xFF3B82F6)
        DownloaderPlatform.INSTAGRAM -> Color(0xFFEC4899)
        DownloaderPlatform.DIRECT -> Color(0xFF10B981)
    }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(accent)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = platform.label,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = when (platform) {
                        DownloaderPlatform.DIRECT -> "Direct OK"
                        DownloaderPlatform.FACEBOOK, DownloaderPlatform.TIKTOK -> "Resolve + Authorized"
                        else -> "Policy Restricted"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = when (platform) {
                        DownloaderPlatform.DIRECT -> Color(0xFF4ADE80)
                        DownloaderPlatform.FACEBOOK, DownloaderPlatform.TIKTOK -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
            Text(
                text = platform.policyNote,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (platform.officialUrl.isNotBlank()) {
                TextButton(
                    onClick = onOpenOfficial,
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 2.dp)
                ) {
                    Icon(Icons.Rounded.OpenInBrowser, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Open ${platform.label}")
                }
            }
        }
    }
}

@Composable
private fun ActiveDownloadsBody(
    items: List<DownloadEntity>,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onRetry: (String) -> Unit,
    onCancel: (String) -> Unit,
    onDelete: (DownloadEntity) -> Unit
) {
    if (items.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
            Text(
                text = "No active downloads in queue. Paste an authorized Facebook, TikTok, or direct MP4/WebM/MP3 link in Home to start.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 100.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(items, key = { it.id }) { item ->
            val progress = if (item.totalBytes > 0L) {
                (item.downloadedBytes.toFloat() / item.totalBytes.toFloat()).coerceIn(0f, 1f)
            } else -1f
            val pctText = if (progress >= 0f) "${(progress * 100).toInt()}%" else "…"
            val isFailed = item.status == DownloadStatus.FAILED.name
            val isPaused = item.status == DownloadStatus.PAUSED.name
            val isActive = item.status == DownloadStatus.DOWNLOADING.name || item.status == DownloadStatus.QUEUED.name
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            if (item.isAudioOnly) Icons.Rounded.Audiotrack else Icons.Rounded.VideoFile,
                            contentDescription = null,
                            tint = if (isFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                item.fileName,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${item.status} · ${item.platform} · ${item.formatLabel}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh
                        ) {
                            Text(
                                text = pctText,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                    if (!item.errorMessage.isNullOrBlank()) {
                        Text(
                            text = item.errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (progress >= 0f) {
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(999.dp))
                        )
                    } else if (item.status == DownloadStatus.DOWNLOADING.name) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(999.dp))
                        )
                    }
                    Text(
                        text = "${formatTransferSize(item.downloadedBytes)}" +
                            (if (item.totalBytes > 0L) " / ${formatTransferSize(item.totalBytes)}" else "") +
                            if (item.status == DownloadStatus.DOWNLOADING.name) " · ${formatSpeed(item.speedBytesPerSec)} · ETA ${formatEta(item.etaSeconds)}" else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isActive) {
                            OutlinedButton(
                                onClick = { onPause(item.id) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Pause")
                            }
                            OutlinedButton(
                                onClick = { onCancel(item.id) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Rounded.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Cancel")
                            }
                        } else {
                            Button(
                                onClick = { if (isFailed) onRetry(item.id) else onResume(item.id) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    if (isFailed) Icons.Rounded.Refresh else Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(if (isFailed) "Retry" else if (isPaused) "Resume" else "Restart")
                            }
                            OutlinedButton(
                                onClick = { onDelete(item) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Remove")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompletedDownloadsBody(
    items: List<DownloadEntity>,
    onOpenInPlayer: (DownloadEntity) -> Unit,
    onShare: (DownloadEntity) -> Unit,
    onDelete: (DownloadEntity) -> Unit
) {
    if (items.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
            Text(
                text = "No completed downloads yet. Saved videos automatically appear here and inside the Videos page.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 100.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(items, key = { it.id }) { item ->
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            if (item.isAudioOnly) Icons.Rounded.Audiotrack else Icons.Rounded.VideoFile,
                            contentDescription = null,
                            tint = Color(0xFF4ADE80)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.fileName, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                text = "${formatTransferSize(item.totalBytes)} · ${item.savedAbsolutePath}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onOpenInPlayer(item) }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Open in Player")
                        }
                        IconButton(onClick = { onShare(item) }) {
                            Icon(Icons.Rounded.Share, contentDescription = "Share")
                        }
                        IconButton(onClick = { onDelete(item) }) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryDownloadsBody(
    items: List<DownloadEntity>,
    onOpenInPlayer: (DownloadEntity) -> Unit,
    onRetry: (String) -> Unit,
    onClearFinished: () -> Unit,
    onDelete: (DownloadEntity) -> Unit
) {
    val sdf = remember { SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault()) }
    Column(modifier = Modifier.fillMaxSize()) {
        if (items.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.End
            ) {
                OutlinedButton(onClick = onClearFinished) {
                    Icon(Icons.Rounded.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Clear Finished")
                }
            }
        }
        if (items.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Download history is empty.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 100.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(items, key = { it.id }) { item ->
                    val isDone = item.status == DownloadStatus.COMPLETED.name
                    val canRetry = item.status == DownloadStatus.FAILED.name || item.status == DownloadStatus.CANCELLED.name
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = isDone) { onOpenInPlayer(item) }
                    ) {
                        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = when {
                                    isDone -> Icons.Rounded.CheckCircle
                                    item.status == DownloadStatus.FAILED.name -> Icons.Rounded.ErrorOutline
                                    else -> Icons.Rounded.Info
                                },
                                contentDescription = null,
                                tint = when {
                                    isDone -> Color(0xFF4ADE80)
                                    item.status == DownloadStatus.FAILED.name -> MaterialTheme.colorScheme.error
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.fileName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    text = "${item.status} · ${item.platform} · ${formatTransferSize(item.totalBytes)} · ${sdf.format(Date(item.updatedAtMs))}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (!item.errorMessage.isNullOrBlank()) {
                                    Text(
                                        text = item.errorMessage,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (canRetry) {
                                IconButton(onClick = { onRetry(item.id) }) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = "Retry")
                                }
                            }
                            IconButton(onClick = { onDelete(item) }) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloaderSettingsBody(
    settings: com.example.downloader.DownloadSettings,
    storageFreeBytes: Long,
    storageTotalBytes: Long,
    onUpdateSettings: (com.example.downloader.DownloadSettings) -> Unit
) {
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 100.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Default Download Folder", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                    }
                    DownloadSaveLocation.entries.forEach { loc ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onUpdateSettings(settings.copy(defaultLocation = loc)) }
                        ) {
                            RadioButton(
                                selected = settings.defaultLocation == loc,
                                onClick = { onUpdateSettings(settings.copy(defaultLocation = loc)) }
                            )
                            Text(loc.label, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
        item {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Concurrent Downloads Queue", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(1, 2, 3).forEach { count ->
                            FilterChip(
                                selected = settings.maxConcurrentDownloads == count,
                                onClick = { onUpdateSettings(settings.copy(maxConcurrentDownloads = count)) },
                                label = { Text("$count at once") }
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Auto-add to Videos library", style = MaterialTheme.typography.bodyMedium)
                            Text("Rescan phone media when a download completes", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = settings.autoScanToLibrary,
                            onCheckedChange = { onUpdateSettings(settings.copy(autoScanToLibrary = it)) }
                        )
                    }
                }
            }
        }
        item {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Device Storage", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                    Text(
                        text = "${formatTransferSize(storageFreeBytes)} available of ${formatTransferSize(storageTotalBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Compliance: Downloads only authorized direct HTTP/HTTPS media links. Does not bypass DRM, logins, or platform restrictions. Downloaded files are stored locally and never uploaded.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
