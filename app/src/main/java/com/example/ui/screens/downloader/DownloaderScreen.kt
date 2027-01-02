package com.example.ui.screens.downloader

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.DonutLarge
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.downloader.DownloadTask
import com.example.downloader.DownloadTaskStatus
import com.example.downloader.DownloadableMedia
import com.example.downloader.DownloaderTab
import com.example.downloader.DownloaderViewModel
import com.example.downloader.MediaKind
import com.example.downloader.ResolveResult
import com.example.downloader.SocialPlatform
import com.example.downloader.formatByteSize

@Composable
fun DownloaderScreen(
    viewModel: DownloaderViewModel,
    onPlayVideo: (Uri, String) -> Unit,
    onOpenPhotosGallery: () -> Unit,
    onShareMedia: (Uri, String, String) -> Unit,
    onBack: () -> Unit,
    onShowMessage: (String) -> Unit,
    onMediaSavedToGallery: (MediaKind) -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val tasks by viewModel.tasks.collectAsStateWithLifecycle()
    val activeCount = tasks.count { it.status.isActive }
    val context = LocalContext.current

    LaunchedEffect(uiState.snackbarMessage) {
        uiState.snackbarMessage?.let {
            onShowMessage(it)
            viewModel.clearSnackbar()
        }
    }

    BackHandler {
        if (uiState.activeTab != DownloaderTab.HOME) {
            viewModel.selectTab(DownloaderTab.HOME)
        } else {
            onBack()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("downloader_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back"
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Media Downloader",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "Videos • Reels • Status • Photos",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Surface(
                shape = RoundedCornerShape(50),
                color = if (activeCount > 0) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable { viewModel.selectTab(DownloaderTab.DOWNLOADS) }
                    .testTag("downloader_active_badge")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DownloadForOffline,
                        contentDescription = null,
                        tint = if (activeCount > 0) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = if (activeCount > 0) "$activeCount Active" else "${tasks.size} Saved",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (activeCount > 0) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        }
                    )
                }
            }
        }

        // Sleek 4-tab segmented switcher
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            DownloaderTab.entries.forEach { tab ->
                val selected = uiState.activeTab == tab
                val label = when (tab) {
                    DownloaderTab.HOME -> "Home"
                    DownloaderTab.BROWSER -> "Browser"
                    DownloaderTab.STATUS -> "Status"
                    DownloaderTab.DOWNLOADS -> if (activeCount > 0) "Queue($activeCount)" else "Queue"
                }
                val icon = when (tab) {
                    DownloaderTab.HOME -> Icons.Rounded.AutoAwesome
                    DownloaderTab.BROWSER -> Icons.Rounded.Language
                    DownloaderTab.STATUS -> Icons.Rounded.DonutLarge
                    DownloaderTab.DOWNLOADS -> Icons.Rounded.Download
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { viewModel.selectTab(tab) }
                        .testTag("downloader_tab_${tab.name.lowercase()}")
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 2.dp, vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // Active Tab Body
        Box(modifier = Modifier.weight(1f)) {
            when (uiState.activeTab) {
                DownloaderTab.HOME -> DownloaderHomeContent(
                    urlInput = uiState.urlInput,
                    isResolving = uiState.isResolving,
                    resolveResult = uiState.resolveResult,
                    autoDownloadEnabled = uiState.autoDownloadEnabled,
                    recentTasks = tasks.take(4),
                    onUrlChange = viewModel::updateUrlInput,
                    onToggleAutoDownload = viewModel::setAutoDownloadEnabled,
                    onPasteClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val rawPasted = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty().trim()
                        val cleaned = com.example.downloader.MediaUrlResolver.extractSafeHttpUrl(rawPasted) ?: rawPasted
                        if (cleaned.isNotEmpty()) {
                            viewModel.updateUrlInput(cleaned)
                            viewModel.resolveUrl(cleaned)
                        } else {
                            viewModel.showMessage("Clipboard is empty.")
                        }
                    },
                    onClearClick = viewModel::clearResult,
                    onFetchClick = { viewModel.resolveUrl() },
                    onOpenPlatform = viewModel::openPlatformInBrowser,
                    onOpenUrlInBrowser = viewModel::openUrlInBrowser,
                    onDownloadOne = viewModel::enqueueDownload,
                    onDownloadAll = viewModel::enqueueAll,
                    onOpenDownloadsTab = { viewModel.selectTab(DownloaderTab.DOWNLOADS) },
                    onOpenStatusTab = { viewModel.selectTab(DownloaderTab.STATUS) },
                    onPlayVideo = onPlayVideo,
                    onOpenPhotosGallery = onOpenPhotosGallery
                )

                DownloaderTab.BROWSER -> SmartBrowserTab(
                    initialUrl = uiState.browserUrl,
                    requestNonce = uiState.browserRequestNonce,
                    browserTitle = uiState.browserTitle,
                    progress = uiState.browserProgress,
                    detectedMedia = uiState.detectedBrowserMedia,
                    onMetaChanged = viewModel::updateBrowserMeta,
                    onMediaDetected = viewModel::onBrowserMediaDetected,
                    onClearDetected = viewModel::clearDetectedBrowserMedia,
                    onDownloadItem = viewModel::enqueueDownload,
                    onDownloadAll = viewModel::enqueueAll,
                    onShowMessage = onShowMessage
                )

                DownloaderTab.STATUS -> {
                    if (uiState.isStatusUnlocked) {
                        WhatsAppStatusTab(
                            onPlayVideo = onPlayVideo,
                            onShareMedia = onShareMedia,
                            onMediaSavedToGallery = onMediaSavedToGallery,
                            onShowMessage = onShowMessage
                        )
                    }
                }

                DownloaderTab.DOWNLOADS -> DownloadsQueueTab(
                    tasks = tasks,
                    selectedFilter = uiState.selectedFilter,
                    onSelectFilter = viewModel::selectFilter,
                    onPause = viewModel::pauseDownload,
                    onResume = viewModel::resumeDownload,
                    onCancel = viewModel::cancelDownload,
                    onDelete = viewModel::deleteTask,
                    onClearFinished = viewModel::clearFinished,
                    onPlayVideo = onPlayVideo,
                    onOpenPhotosGallery = onOpenPhotosGallery,
                    onShareMedia = onShareMedia,
                    onGoHome = { viewModel.selectTab(DownloaderTab.HOME) }
                )
            }
        }
    }
}

@Composable
private fun DownloaderHomeContent(
    urlInput: String,
    isResolving: Boolean,
    resolveResult: ResolveResult?,
    autoDownloadEnabled: Boolean,
    recentTasks: List<DownloadTask>,
    onUrlChange: (String) -> Unit,
    onToggleAutoDownload: (Boolean) -> Unit,
    onPasteClick: () -> Unit,
    onClearClick: () -> Unit,
    onFetchClick: () -> Unit,
    onOpenPlatform: (SocialPlatform) -> Unit,
    onOpenUrlInBrowser: (String) -> Unit,
    onDownloadOne: (DownloadableMedia) -> Unit,
    onDownloadAll: (List<DownloadableMedia>) -> Unit,
    onOpenDownloadsTab: () -> Unit,
    onOpenStatusTab: () -> Unit,
    onPlayVideo: (Uri, String) -> Unit,
    onOpenPhotosGallery: () -> Unit
) {
    val primaryGlow = MaterialTheme.colorScheme.primary
    val secondaryGlow = MaterialTheme.colorScheme.secondary

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Atmospheric Hero Card with URL Fetch Bar
        item {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .drawBehind {
                            drawCircle(
                                brush = Brush.radialGradient(
                                    colors = listOf(primaryGlow.copy(alpha = 0.22f), Color.Transparent),
                                    center = Offset(size.width * 0.9f, size.height * 0.08f),
                                    radius = size.width * 0.65f
                                )
                            )
                            drawCircle(
                                brush = Brush.radialGradient(
                                    colors = listOf(secondaryGlow.copy(alpha = 0.16f), Color.Transparent),
                                    center = Offset(size.width * 0.1f, size.height * 0.95f),
                                    radius = size.width * 0.55f
                                )
                            )
                        }
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    Brush.linearGradient(
                                        listOf(primaryGlow, secondaryGlow)
                                    )
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Download,
                                contentDescription = null,
                                tint = Color(0xFF001F26),
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Save Videos & Photos",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Paste a link from TikTok, Instagram, Facebook, YouTube or any direct URL.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = onUrlChange,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("downloader_url_input"),
                        placeholder = { Text("Paste link here (https://...)") },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest
                        ),
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        },
                        trailingIcon = {
                            if (urlInput.isNotBlank()) {
                                IconButton(
                                    onClick = onClearClick,
                                    modifier = Modifier.testTag("downloader_clear_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Clear link"
                                    )
                                }
                            }
                        }
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = onPasteClick,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("downloader_paste_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ContentPaste,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Paste")
                        }
                        Button(
                            onClick = onFetchClick,
                            enabled = !isResolving,
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("downloader_fetch_button")
                        ) {
                            if (isResolving) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Analyzing...")
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Fetch Media", fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onToggleAutoDownload(!autoDownloadEnabled) }
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Auto-download to Gallery",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "Save instantly when you paste or fetch a link",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Switch(
                            checked = autoDownloadEnabled,
                            onCheckedChange = onToggleAutoDownload,
                            modifier = Modifier.testTag("downloader_auto_download_switch")
                        )
                    }
                }
            }
        }

        // Resolution Result Card
        item {
            AnimatedVisibility(
                visible = resolveResult != null,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                when (resolveResult) {
                    is ResolveResult.Success -> ResolvedMediaCard(
                        result = resolveResult,
                        onDownloadOne = onDownloadOne,
                        onDownloadAll = onDownloadAll,
                        onOpenInBrowser = { onOpenUrlInBrowser(resolveResult.pageUrl) }
                    )
                    is ResolveResult.NeedsBrowser -> NeedsBrowserCard(
                        result = resolveResult,
                        onOpenInBrowser = { onOpenUrlInBrowser(resolveResult.url) }
                    )
                    is ResolveResult.Error -> ErrorResultCard(
                        result = resolveResult,
                        onOpenInBrowser = resolveResult.targetUrl?.let { target ->
                            { onOpenUrlInBrowser(target) }
                        }
                    )
                    null -> Unit
                }
            }
        }

        // 4 Branded Platform Quick Launch Tiles
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Browse & Capture Live",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    PlatformTile(
                        platform = SocialPlatform.TIKTOK,
                        subtitle = "Videos & Audio",
                        icon = Icons.Rounded.MusicNote,
                        modifier = Modifier.weight(1f),
                        onClick = { onOpenPlatform(SocialPlatform.TIKTOK) }
                    )
                    PlatformTile(
                        platform = SocialPlatform.INSTAGRAM,
                        subtitle = "Reels & Photos",
                        icon = Icons.Rounded.CameraAlt,
                        modifier = Modifier.weight(1f),
                        onClick = { onOpenPlatform(SocialPlatform.INSTAGRAM) }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    PlatformTile(
                        platform = SocialPlatform.FACEBOOK,
                        subtitle = "Reels & Watch",
                        icon = Icons.Rounded.Public,
                        modifier = Modifier.weight(1f),
                        onClick = { onOpenPlatform(SocialPlatform.FACEBOOK) }
                    )
                    PlatformTile(
                        platform = SocialPlatform.YOUTUBE,
                        subtitle = "Shorts & Video",
                        icon = Icons.Rounded.VideoLibrary,
                        modifier = Modifier.weight(1f),
                        onClick = { onOpenPlatform(SocialPlatform.YOUTUBE) }
                    )
                }
                val waGreen = Color(0xFF25D366)
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, waGreen.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .clickable(onClick = onOpenStatusTab)
                        .testTag("downloader_home_whatsapp_status_card")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.horizontalGradient(
                                    listOf(waGreen.copy(alpha = 0.16f), Color.Transparent)
                                )
                            )
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = waGreen.copy(alpha = 0.22f),
                            modifier = Modifier.size(44.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.DonutLarge,
                                    contentDescription = null,
                                    tint = waGreen,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "WhatsApp Status Saver",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "View & save WhatsApp and WA Business photos & videos",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = "Open WhatsApp Status Saver",
                            tint = waGreen,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }

        // Recent Downloads Strip
        if (recentTasks.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Recent Downloads",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    FilledTonalButton(
                        onClick = onOpenDownloadsTab,
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.height(48.dp)
                    ) {
                        Text("View All")
                    }
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    recentTasks.forEach { task ->
                        RecentTaskRow(
                            task = task,
                            onClick = {
                                if (task.status == DownloadTaskStatus.COMPLETED && task.savedUriString.isNotBlank()) {
                                    if (task.kind == MediaKind.PHOTO) {
                                        onOpenPhotosGallery()
                                    } else {
                                        onPlayVideo(Uri.parse(task.savedUriString), task.mimeType)
                                    }
                                } else {
                                    onOpenDownloadsTab()
                                }
                            }
                        )
                    }
                }
            }
        }

        // Friendly & Honest Info Footer
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Tip: If a site asks for login or hides the direct video URL, tap \"Open in Smart Browser\", play the video or view the photo, and tap the floating \"Found\" pill to save it. Videos save to Movies/WAQAS DOWNLOADS and photos save to Pictures/WAQAS DOWNLOADS.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(14.dp)
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun PlatformTile(
    platform: SocialPlatform,
    subtitle: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val accent = Color(platform.accentHex)
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.28f)),
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .testTag("platform_tile_${platform.name.lowercase()}")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = platform.displayName,
                    tint = accent,
                    modifier = Modifier.size(19.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = platform.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun ResolvedMediaCard(
    result: ResolveResult.Success,
    onDownloadOne: (DownloadableMedia) -> Unit,
    onDownloadAll: (List<DownloadableMedia>) -> Unit,
    onOpenInBrowser: () -> Unit
) {
    val accent = Color(result.platform.accentHex)
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (result.thumbnailUrl.isNotBlank()) {
                    AsyncImage(
                        model = result.thumbnailUrl,
                        contentDescription = result.pageTitle,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(64.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(accent.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Movie,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = accent.copy(alpha = 0.18f)
                    ) {
                        Text(
                            text = result.platform.displayName,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = accent,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                    Text(
                        text = result.pageTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (result.author.isNotBlank()) {
                        Text(
                            text = result.author,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (result.items.size > 1) {
                val photoItems = result.items.filter { it.kind == MediaKind.PHOTO }
                Button(
                    onClick = { onDownloadAll(if (photoItems.size > 1) photoItems else result.items) },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("downloader_download_all_button")
                ) {
                    Icon(Icons.Rounded.DownloadForOffline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (photoItems.size > 1) "Download All ${photoItems.size} Photos" else "Download All (${result.items.size})",
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            result.items.forEach { item ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        val icon = when (item.kind) {
                            MediaKind.PHOTO -> Icons.Rounded.Image
                            MediaKind.AUDIO -> Icons.Rounded.AudioFile
                            MediaKind.VIDEO -> Icons.Rounded.Movie
                        }
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.qualityLabel,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = buildString {
                                    append(item.formatLabel)
                                    if (item.sizeBytesEstimate > 0L) append(" • ${formatByteSize(item.sizeBytesEstimate)}")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        FilledTonalButton(
                            onClick = { onDownloadOne(item) },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.height(48.dp)
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Save")
                        }
                    }
                }
            }

            if (result.platform != SocialPlatform.DIRECT) {
                OutlinedButton(
                    onClick = onOpenInBrowser,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Icon(Icons.Rounded.OpenInBrowser, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Open in Smart Browser")
                }
            }
        }
    }
}

@Composable
private fun NeedsBrowserCard(
    result: ResolveResult.NeedsBrowser,
    onOpenInBrowser: () -> Unit
) {
    val accent = Color(result.platform.accentHex)
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (result.thumbnailUrl.isNotBlank()) {
                    AsyncImage(
                        model = result.thumbnailUrl,
                        contentDescription = result.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(12.dp))
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(accent.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.OpenInBrowser, contentDescription = null, tint = accent)
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = result.title.ifBlank { "${result.platform.displayName} Smart Capture" },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = result.reason,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Button(
                onClick = onOpenInBrowser,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("downloader_open_browser_button")
            ) {
                Icon(Icons.Rounded.OpenInBrowser, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Open in Smart Browser", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun ErrorResultCard(
    result: ResolveResult.Error,
    onOpenInBrowser: (() -> Unit)?
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                Text(
                    text = result.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.weight(1f)
                )
            }
            if (onOpenInBrowser != null) {
                OutlinedButton(
                    onClick = onOpenInBrowser,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Icon(Icons.Rounded.OpenInBrowser, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Open in Smart Browser")
                }
            }
        }
    }
}

@Composable
private fun RecentTaskRow(
    task: DownloadTask,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = when {
                    task.status == DownloadTaskStatus.COMPLETED -> Icons.Rounded.CheckCircle
                    task.kind == MediaKind.PHOTO -> Icons.Rounded.Image
                    else -> Icons.Rounded.PlayArrow
                },
                contentDescription = null,
                tint = if (task.status == DownloadTaskStatus.COMPLETED) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = task.fileName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${task.platform.displayName} • ${task.status.name.lowercase().replaceFirstChar { it.uppercase() }}" +
                        if (task.totalBytes > 0L) " • ${formatByteSize(task.totalBytes)}" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
