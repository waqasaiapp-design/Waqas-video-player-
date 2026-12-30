package com.example.ui.screens.downloader

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.OndemandVideo
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.downloader.DownloadPlatform
import com.example.downloader.DownloadRecord
import com.example.downloader.DownloadStatus
import com.example.downloader.DownloaderTab
import com.example.downloader.DownloaderViewModel
import com.example.downloader.LinkInspectionResult
import com.example.downloader.formatByteSize
import com.example.ui.theme.AzureBlue
import com.example.ui.theme.CinemaAmber
import com.example.ui.theme.CyanContainer
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ErrorRed
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.SlateContainer
import com.example.ui.theme.SlateContainerHigh
import com.example.ui.theme.SlateOutline
import com.example.ui.theme.SlateSurface
import kotlinx.coroutines.delay

@Composable
fun DownloaderScreen(
    viewModel: DownloaderViewModel,
    onPlayDownloadedVideo: (Uri, String) -> Unit,
    onShareDownloadedFile: (Uri, String, String) -> Unit,
    onBack: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val allDownloads by viewModel.downloads.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()

    val activeDownloads = remember(allDownloads) { allDownloads.filter { it.isActive } }
    val completedVideos = remember(allDownloads) {
        allDownloads.filter { it.status == DownloadStatus.COMPLETED && !it.isImage }
    }
    val completedPhotos = remember(allDownloads) {
        allDownloads.filter { it.status == DownloadStatus.COMPLETED && it.isImage }
    }
    val historyItems = remember(allDownloads) {
        allDownloads.filter {
            it.status == DownloadStatus.COMPLETED ||
                it.status == DownloadStatus.FAILED ||
                it.status == DownloadStatus.CANCELLED
        }
    }

    LaunchedEffect(uiState.statusMessage) {
        if (uiState.statusMessage != null) {
            delay(3200L)
            viewModel.clearMessages()
        }
    }

    BackHandler {
        if (uiState.activeTab != DownloaderTab.HOME) {
            viewModel.selectTab(DownloaderTab.HOME)
        } else {
            onBack()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(ObsidianCanvas, SlateSurface, ObsidianCanvas)
                )
            )
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Premium MX-inspired Hero Header
            DownloaderHeader(
                activeCount = activeDownloads.size,
                onOpenActive = { viewModel.selectTab(DownloaderTab.ACTIVE) }
            )

            // 6-Tab Pill Strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DownloaderTab.entries.forEach { tab ->
                    val count = when (tab) {
                        DownloaderTab.ACTIVE -> activeDownloads.size
                        DownloaderTab.VIDEOS -> completedVideos.size
                        DownloaderTab.PHOTOS -> completedPhotos.size
                        DownloaderTab.HISTORY -> historyItems.size
                        else -> 0
                    }
                    val selected = uiState.activeTab == tab
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) ElectricCyan else SlateContainer,
                        modifier = Modifier
                            .border(
                                width = 1.dp,
                                color = if (selected) ElectricCyan else SlateOutline.copy(alpha = 0.65f),
                                shape = RoundedCornerShape(14.dp)
                            )
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { viewModel.selectTab(tab) }
                            .testTag("dl_tab_${tab.name.lowercase()}")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = tab.label,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                ),
                                color = if (selected) ObsidianCanvas else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1
                            )
                            if (count > 0) {
                                Surface(
                                    shape = CircleShape,
                                    color = if (selected) ObsidianCanvas.copy(alpha = 0.2f) else CyanContainer
                                ) {
                                    Text(
                                        text = count.toString(),
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = if (selected) ObsidianCanvas else ElectricCyan,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            // Active Tab Content
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when (uiState.activeTab) {
                    DownloaderTab.HOME -> {
                        DownloaderHomeTab(
                            urlInput = uiState.urlInput,
                            detectedPlatform = uiState.detectedPlatform,
                            selectedPlatformHint = uiState.selectedPlatformHint,
                            preferPhotoMode = uiState.preferPhotoMode,
                            isChecking = uiState.isCheckingLink,
                            inspection = uiState.inspectionResult,
                            errorMessage = uiState.errorMessage,
                            onUrlChange = { viewModel.updateUrlInput(it) },
                            onClearUrl = { viewModel.clearInput() },
                            onSelectPlatform = { viewModel.selectPlatformCard(it) },
                            onCheckLink = { viewModel.checkLink() },
                            onDownloadNow = { viewModel.startDownloadFromPreview() },
                            onOpenOfficial = { url, pkg -> viewModel.openOfficialAppOrBrowser(url, pkg) }
                        )
                    }

                    DownloaderTab.ACTIVE -> {
                        ActiveDownloadsTab(
                            items = activeDownloads,
                            onPause = { viewModel.pauseDownload(it) },
                            onResume = { viewModel.resumeDownload(it) },
                            onCancel = { viewModel.cancelDownload(it) },
                            onRetry = { viewModel.retryDownload(it) },
                            onGoHome = { viewModel.selectTab(DownloaderTab.HOME) }
                        )
                    }

                    DownloaderTab.VIDEOS -> {
                        CompletedVideosTab(
                            items = completedVideos,
                            onPlay = onPlayDownloadedVideo,
                            onShare = onShareDownloadedFile,
                            onDelete = { id -> viewModel.deleteDownload(id, deleteFile = true) },
                            onGoHome = { viewModel.selectTab(DownloaderTab.HOME) }
                        )
                    }

                    DownloaderTab.PHOTOS -> {
                        InstagramPhotosTab(
                            items = completedPhotos,
                            onShare = onShareDownloadedFile,
                            onDelete = { id -> viewModel.deleteDownload(id, deleteFile = true) },
                            onGoHome = { viewModel.selectTab(DownloaderTab.HOME) }
                        )
                    }

                    DownloaderTab.HISTORY -> {
                        DownloadHistoryTab(
                            items = historyItems,
                            onRetry = { viewModel.retryDownload(it) },
                            onDelete = { id -> viewModel.deleteDownload(id, deleteFile = false) },
                            onClearAll = { viewModel.clearHistory() }
                        )
                    }

                    DownloaderTab.SETTINGS -> {
                        DownloaderSettingsTab(
                            settings = settings,
                            onWifiOnlyChange = { viewModel.setWifiOnly(it) },
                            onNotificationsChange = { viewModel.setNotificationsEnabled(it) },
                            onAutoRefreshChange = { viewModel.setAutoRefreshGallery(it) },
                            onMaxConcurrentChange = { viewModel.setMaxConcurrent(it) }
                        )
                    }
                }
            }
        }

        // Toast Feedback Banner
        AnimatedVisibility(
            visible = uiState.statusMessage != null,
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 18.dp, vertical = 14.dp)
        ) {
            uiState.statusMessage?.let { msg ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = SlateContainerHigh,
                    shadowElevation = 8.dp,
                    modifier = Modifier.border(1.dp, ElectricCyan.copy(alpha = 0.7f), RoundedCornerShape(14.dp))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = ElectricCyan, modifier = Modifier.size(18.dp))
                        Text(msg, style = MaterialTheme.typography.labelMedium, color = ElectricCyan)
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloaderHeader(
    activeCount: Int,
    onOpenActive: () -> Unit
) {
    Surface(
        color = Color.Transparent,
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.horizontalGradient(
                    listOf(CyanContainer.copy(alpha = 0.45f), SlateContainer.copy(alpha = 0.35f), Color.Transparent)
                )
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        Brush.linearGradient(listOf(ElectricCyan, AzureBlue))
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.CloudDownload,
                    contentDescription = "Download Center",
                    tint = ObsidianCanvas,
                    modifier = Modifier.size(26.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Download Center",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "WAQAS VIDEO PLAYER · WAQAS POS SOFTWARE",
                    style = MaterialTheme.typography.labelSmall,
                    color = ElectricCyan,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (activeCount > 0) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = CyanContainer,
                    modifier = Modifier
                        .border(1.dp, ElectricCyan.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = onOpenActive)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, tint = ElectricCyan, modifier = Modifier.size(16.dp))
                        Text("$activeCount", color = ElectricCyan, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold))
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloaderHomeTab(
    urlInput: String,
    detectedPlatform: DownloadPlatform,
    selectedPlatformHint: DownloadPlatform?,
    preferPhotoMode: Boolean,
    isChecking: Boolean,
    inspection: LinkInspectionResult?,
    errorMessage: String?,
    onUrlChange: (String) -> Unit,
    onClearUrl: () -> Unit,
    onSelectPlatform: (DownloadPlatform) -> Unit,
    onCheckLink: () -> Unit,
    onDownloadNow: () -> Unit,
    onOpenOfficial: (String, String?) -> Unit
) {
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current

    fun pasteFromClipboard() {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = cm?.primaryClip?.getItemAt(0)?.text?.toString()?.trim().orEmpty()
        if (clip.isNotEmpty()) {
            onUrlChange(clip)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 100.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Large Link Input Card
        item {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = SlateContainer,
                tonalElevation = 2.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, ElectricCyan.copy(alpha = 0.35f), RoundedCornerShape(22.dp))
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = if (preferPhotoMode) "Paste Instagram Photo / Image URL" else "Paste Video or Image Link",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                        if (detectedPlatform != DownloadPlatform.OTHER) {
                            PlatformBadgePill(platform = detectedPlatform)
                        }
                    }

                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = onUrlChange,
                        placeholder = {
                            Text(
                                text = if (preferPhotoMode) {
                                    "https://... (.jpg / .jpeg / .png or Instagram link)"
                                } else {
                                    "Paste TikTok, Facebook, Instagram, YouTube, or direct URL…"
                                },
                                maxLines = 2
                            )
                        },
                        leadingIcon = { Icon(Icons.Rounded.Link, contentDescription = null, tint = ElectricCyan) },
                        trailingIcon = {
                            if (urlInput.isNotEmpty()) {
                                IconButton(onClick = onClearUrl, modifier = Modifier.testTag("dl_clear_url_btn")) {
                                    Icon(Icons.Rounded.Close, contentDescription = "Clear link")
                                }
                            }
                        },
                        singleLine = false,
                        maxLines = 3,
                        shape = RoundedCornerShape(16.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = ElectricCyan,
                            unfocusedBorderColor = SlateOutline,
                            focusedContainerColor = ObsidianCanvas.copy(alpha = 0.6f),
                            unfocusedContainerColor = ObsidianCanvas.copy(alpha = 0.4f)
                        ),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Search
                        ),
                        keyboardActions = KeyboardActions(onSearch = {
                            keyboard?.hide()
                            onCheckLink()
                        }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("dl_url_input")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = { pasteFromClipboard() },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("dl_paste_btn")
                        ) {
                            Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Paste")
                        }
                        Button(
                            onClick = {
                                keyboard?.hide()
                                onCheckLink()
                            },
                            enabled = !isChecking && urlInput.isNotBlank(),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ElectricCyan,
                                contentColor = ObsidianCanvas
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("dl_check_link_btn")
                        ) {
                            if (isChecking) {
                                CircularProgressIndicator(
                                    color = ObsidianCanvas,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Checking…", fontWeight = FontWeight.Bold)
                            } else {
                                Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Check Link", fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    // Primary Download button (active ONLY after verified authorized inspection)
                    Button(
                        onClick = onDownloadNow,
                        enabled = inspection?.canDownloadDirectly == true && !isChecking,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AzureBlue,
                            contentColor = Color.White,
                            disabledContainerColor = SlateContainerHigh,
                            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("dl_download_btn")
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (inspection?.canDownloadDirectly == true) {
                                if (inspection.mediaKind == com.example.downloader.DownloadMediaKind.IMAGE) "Download Original Photo"
                                else "Download Video"
                            } else {
                                "Download (Check Authorized Link First)"
                            },
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        // Animated Inspection Preview Card
        item {
            AnimatedVisibility(
                visible = inspection != null,
                enter = fadeIn() + slideInVertically { it / 4 },
                exit = fadeOut()
            ) {
                inspection?.let { res ->
                    InspectionPreviewCard(
                        result = res,
                        onDownload = onDownloadNow,
                        onOpenOfficial = onOpenOfficial
                    )
                }
            }
        }

        // Clear inline error message when no preview card is showing
        if (errorMessage != null && inspection == null) {
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = SlateContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, ErrorRed.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = ErrorRed, modifier = Modifier.size(20.dp))
                        Text(errorMessage, style = MaterialTheme.typography.bodySmall, color = ErrorRed)
                    }
                }
            }
        }

        // Platform Cards Section
        item {
            Text(
                text = "Supported Platforms",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                modifier = Modifier.padding(top = 4.dp)
            )
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PlatformCard(
                        title = "TikTok",
                        subtitle = "Public / Creator Save",
                        icon = Icons.Rounded.MusicNote,
                        accent = ElectricCyan,
                        selected = selectedPlatformHint == DownloadPlatform.TIKTOK,
                        onClick = { onSelectPlatform(DownloadPlatform.TIKTOK) },
                        modifier = Modifier.weight(1f).testTag("dl_card_tiktok")
                    )
                    PlatformCard(
                        title = "Facebook",
                        subtitle = "Authorized Public",
                        icon = Icons.Rounded.Share,
                        accent = AzureBlue,
                        selected = selectedPlatformHint == DownloadPlatform.FACEBOOK,
                        onClick = { onSelectPlatform(DownloadPlatform.FACEBOOK) },
                        modifier = Modifier.weight(1f).testTag("dl_card_facebook")
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PlatformCard(
                        title = "Instagram",
                        subtitle = "Reels & Videos",
                        icon = Icons.Rounded.PlayCircle,
                        accent = Color(0xFFFF5C8A),
                        selected = selectedPlatformHint == DownloadPlatform.INSTAGRAM_VIDEO,
                        onClick = { onSelectPlatform(DownloadPlatform.INSTAGRAM_VIDEO) },
                        modifier = Modifier.weight(1f).testTag("dl_card_instagram")
                    )
                    PlatformCard(
                        title = "YouTube",
                        subtitle = "Official App Only",
                        icon = Icons.Rounded.OndemandVideo,
                        accent = ErrorRed,
                        selected = selectedPlatformHint == DownloadPlatform.YOUTUBE,
                        onClick = { onSelectPlatform(DownloadPlatform.YOUTUBE) },
                        modifier = Modifier.weight(1f).testTag("dl_card_youtube")
                    )
                }
                // Dedicated Instagram Photos Card
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = SlateContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(
                            width = if (selectedPlatformHint == DownloadPlatform.INSTAGRAM_PHOTO || preferPhotoMode) 1.5.dp else 1.dp,
                            color = if (selectedPlatformHint == DownloadPlatform.INSTAGRAM_PHOTO || preferPhotoMode) ElectricCyan else SlateOutline.copy(alpha = 0.65f),
                            shape = RoundedCornerShape(18.dp)
                        )
                        .clip(RoundedCornerShape(18.dp))
                        .clickable { onSelectPlatform(DownloadPlatform.INSTAGRAM_PHOTO) }
                        .testTag("dl_card_instagram_photos")
                ) {
                    Row(
                        modifier = Modifier
                            .background(
                                Brush.horizontalGradient(
                                    listOf(Color(0xFFFF5C8A).copy(alpha = 0.14f), ElectricCyan.copy(alpha = 0.10f), Color.Transparent)
                                )
                            )
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFFFF5C8A).copy(alpha = 0.2f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.PhotoCamera, contentDescription = null, tint = Color(0xFFFF5C8A), modifier = Modifier.size(26.dp))
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Instagram Photos Downloader",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = "Original JPG / JPEG / PNG → Pictures/WAQAS INSTAGRAM PHOTOS",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(Icons.Rounded.Image, contentDescription = null, tint = ElectricCyan, modifier = Modifier.size(22.dp))
                    }
                }
            }
        }

        // Honest Platform Policy Note
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = SlateContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, SlateOutline.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(Icons.Rounded.Shield, contentDescription = null, tint = AzureBlue, modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Honest Download Policy: Direct authorized video (.mp4, .mkv, .webm, .mov) and image (.jpg, .jpeg, .png, .webp) URLs download directly with real progress, pause/resume, and MediaStore Gallery sync. Platforms requiring login, DRM, or private access (such as YouTube, private Instagram/Facebook posts, or restricted TikTok links) are never scraped or bypassed — WAQAS clearly explains the restriction and offers the official app button.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun PlatformCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    accent: Color,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = SlateContainer,
        modifier = modifier
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) accent else SlateOutline.copy(alpha = 0.65f),
                shape = RoundedCornerShape(18.dp)
            )
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(accent.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = title, tint = accent, modifier = Modifier.size(22.dp))
            }
            Column {
                Text(title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold), maxLines = 1)
                Text(
                    subtitle,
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
private fun PlatformBadgePill(platform: DownloadPlatform) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = CyanContainer,
        modifier = Modifier.border(1.dp, ElectricCyan.copy(alpha = 0.5f), RoundedCornerShape(999.dp))
    ) {
        Text(
            text = platform.displayName,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = ElectricCyan,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun InspectionPreviewCard(
    result: LinkInspectionResult,
    onDownload: () -> Unit,
    onOpenOfficial: (String, String?) -> Unit
) {
    val accent = if (result.canDownloadDirectly) ElectricCyan else CinemaAmber
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = SlateContainer,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, accent.copy(alpha = 0.65f), RoundedCornerShape(20.dp))
            .testTag("dl_preview_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!result.thumbnailUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = result.thumbnailUrl,
                        contentDescription = result.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(width = 96.dp, height = 68.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(ObsidianCanvas)
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(accent.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (result.canDownloadDirectly) Icons.Rounded.CheckCircle else Icons.Rounded.Info,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = result.statusTitle,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = accent
                    )
                    Text(
                        text = result.title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (result.author.isNotBlank()) {
                        Text(result.author, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                }
            }

            // Metadata chips when available
            val metaParts = buildList {
                if (result.formatLabel.isNotBlank()) add(result.formatLabel)
                if (result.resolutionLabel.isNotBlank()) add(result.resolutionLabel)
                if (result.contentLengthBytes > 0L) add(formatByteSize(result.contentLengthBytes))
                if (result.supportsRangeResume) add("Pause/Resume")
            }
            if (metaParts.isNotEmpty()) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    metaParts.forEach { label ->
                        Surface(shape = RoundedCornerShape(8.dp), color = ObsidianCanvas) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                color = ElectricCyan,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            Text(
                text = result.message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (result.canDownloadDirectly) {
                Button(
                    onClick = onDownload,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = ElectricCyan, contentColor = ObsidianCanvas),
                    modifier = Modifier.fillMaxWidth().height(48.dp)
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Start Real Download", fontWeight = FontWeight.Bold)
                }
            } else if (result.officialAppLabel != null && result.resolvedUrl.isNotBlank()) {
                OutlinedButton(
                    onClick = { onOpenOfficial(result.resolvedUrl, result.officialAppPackage) },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().height(48.dp).testTag("dl_open_official_btn")
                ) {
                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(result.officialAppLabel)
                }
            }
        }
    }
}
