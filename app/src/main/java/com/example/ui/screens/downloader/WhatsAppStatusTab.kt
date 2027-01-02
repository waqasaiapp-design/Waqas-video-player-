package com.example.ui.screens.downloader

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.DonutLarge
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.downloader.MediaKind
import com.example.downloader.StatusMediaFilter
import com.example.downloader.StatusSourceFilter
import com.example.downloader.WhatsAppRecoveryRepository
import com.example.downloader.WhatsAppSaverSection
import com.example.downloader.WhatsAppSource
import com.example.downloader.WhatsAppStatusItem
import com.example.downloader.WhatsAppStatusRepository
import com.example.downloader.formatByteSize
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import kotlinx.coroutines.launch

private val WhatsAppGreen = Color(0xFF25D366)

@Composable
fun WhatsAppStatusTab(
    onPlayVideo: (Uri, String) -> Unit,
    onShareMedia: (Uri, String, String) -> Unit,
    onMediaSavedToGallery: (MediaKind) -> Unit,
    onShowMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repository = remember(context) { WhatsAppStatusRepository(context.applicationContext) }
    val recoveryRepository = remember(context) { WhatsAppRecoveryRepository.getInstance(context.applicationContext) }

    var activeSection by remember { mutableStateOf(WhatsAppSaverSection.STATUSES) }
    var sourceFilter by remember { mutableStateOf(StatusSourceFilter.ALL) }
    var mediaFilter by remember { mutableStateOf(StatusMediaFilter.ALL) }
    var pendingSource by remember { mutableStateOf(WhatsAppSource.WHATSAPP) }

    var isLoading by remember { mutableStateOf(false) }
    var isSavingAll by remember { mutableStateOf(false) }
    var savingIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var statuses by remember { mutableStateOf<List<WhatsAppStatusItem>>(emptyList()) }
    var connectedSources by remember { mutableStateOf<Set<WhatsAppSource>>(emptySet()) }
    var needsFolderPermission by remember { mutableStateOf(true) }
    var previewItem by remember { mutableStateOf<WhatsAppStatusItem?>(null) }

    fun reloadStatuses(filter: StatusSourceFilter = sourceFilter) {
        scope.launch {
            isLoading = true
            val result = repository.loadStatuses(filter)
            statuses = result.items
            connectedSources = result.connectedSources
            needsFolderPermission = result.needsFolderPermission
            isLoading = false
        }
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val treeUri = result.data?.data
            if (treeUri != null) {
                val saved = repository.saveTreePermission(pendingSource, treeUri)
                if (saved) {
                    onShowMessage("${pendingSource.displayName} Status folder connected!")
                    reloadStatuses()
                } else {
                    onShowMessage("Could not save folder access. Please try again.")
                }
            }
        }
    }

    fun requestFolderFor(source: WhatsAppSource) {
        pendingSource = source
        runCatching {
            folderPickerLauncher.launch(repository.createOpenFolderIntent(source))
        }.onFailure {
            onShowMessage("Unable to open folder picker on this device.")
        }
    }

    fun saveOne(item: WhatsAppStatusItem) {
        if (item.id in savingIds) return
        scope.launch {
            savingIds = savingIds + item.id
            repository.saveStatusToGallery(item)
                .onSuccess { saved ->
                    statuses = statuses.map {
                        if (it.id == item.id) it.copy(isSaved = true) else it
                    }
                    if (previewItem?.id == item.id) {
                        previewItem = previewItem?.copy(isSaved = true)
                    }
                    onMediaSavedToGallery(saved.kind)
                    onShowMessage("Status saved to Gallery (${saved.displayPath})")
                }
                .onFailure { err ->
                    onShowMessage("Save failed: ${err.message ?: "unknown error"}")
                }
            savingIds = savingIds - item.id
        }
    }

    val filteredStatuses = remember(statuses, mediaFilter) {
        when (mediaFilter) {
            StatusMediaFilter.ALL -> statuses
            StatusMediaFilter.VIDEOS -> statuses.filter { it.kind == MediaKind.VIDEO }
            StatusMediaFilter.PHOTOS -> statuses.filter { it.kind == MediaKind.PHOTO }
        }
    }

    val unsavedVisible = remember(filteredStatuses) {
        filteredStatuses.filter { !it.isSaved }
    }

    fun saveAllVisible() {
        if (isSavingAll || unsavedVisible.isEmpty()) return
        scope.launch {
            isSavingAll = true
            var savedCount = 0
            val savedIds = mutableSetOf<String>()
            var lastKind = MediaKind.VIDEO
            unsavedVisible.forEach { item ->
                repository.saveStatusToGallery(item).onSuccess { res ->
                    savedCount++
                    savedIds.add(item.id)
                    lastKind = res.kind
                }
            }
            if (savedIds.isNotEmpty()) {
                statuses = statuses.map { if (it.id in savedIds) it.copy(isSaved = true) else it }
                onMediaSavedToGallery(lastKind)
                onMediaSavedToGallery(if (lastKind == MediaKind.VIDEO) MediaKind.PHOTO else MediaKind.VIDEO)
                onShowMessage("Saved $savedCount status item${if (savedCount == 1) "" else "s"} to Gallery!")
            } else {
                onShowMessage("Could not save statuses. Please reconnect the folder.")
            }
            isSavingAll = false
        }
    }

    LaunchedEffect(sourceFilter) {
        reloadStatuses(sourceFilter)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Section switcher: Statuses | Messages (Anti-Delete) | Media (Videos & Photos) | Voice Notes
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            WhatsAppSaverSection.entries.forEach { section ->
                val selected = activeSection == section
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (selected) WhatsAppGreen else MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(
                        1.dp,
                        if (selected) WhatsAppGreen else MaterialTheme.colorScheme.outlineVariant
                    ),
                    modifier = Modifier
                        .height(48.dp)
                        .clip(RoundedCornerShape(50))
                        .clickable { activeSection = section }
                        .testTag("wa_section_${section.name.lowercase()}")
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    ) {
                        Text(
                            text = section.label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) Color.Black else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        when (activeSection) {
            WhatsAppSaverSection.MESSAGES -> {
                WhatsAppMessagesView(
                    repository = recoveryRepository,
                    onShowMessage = onShowMessage
                )
            }
            WhatsAppSaverSection.MEDIA -> {
                WhatsAppRecoveredMediaView(
                    repository = recoveryRepository,
                    onPlayVideo = onPlayVideo,
                    onShareMedia = onShareMedia,
                    onMediaSavedToGallery = onMediaSavedToGallery,
                    onShowMessage = onShowMessage
                )
            }
            WhatsAppSaverSection.VOICE -> {
                WhatsAppVoiceNotesView(
                    repository = recoveryRepository,
                    onShareMedia = onShareMedia,
                    onMediaSavedToGallery = onMediaSavedToGallery,
                    onShowMessage = onShowMessage
                )
            }
            WhatsAppSaverSection.STATUSES -> {
        // Source switcher + Refresh
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            StatusSourceFilter.entries.forEach { filter ->
                val selected = sourceFilter == filter
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (selected) WhatsAppGreen.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(
                        1.dp,
                        if (selected) WhatsAppGreen else MaterialTheme.colorScheme.outlineVariant
                    ),
                    modifier = Modifier
                        .height(48.dp)
                        .clip(RoundedCornerShape(50))
                        .clickable { sourceFilter = filter }
                        .testTag("status_source_${filter.name.lowercase()}")
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = 14.dp)
                    ) {
                        Text(
                            text = filter.label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) WhatsAppGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.weight(1f))
            IconButton(
                onClick = { reloadStatuses() },
                modifier = Modifier.testTag("status_refresh_button")
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = WhatsAppGreen
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Refresh statuses",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        // Media filter chips + Save All button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            StatusMediaFilter.entries.forEach { filter ->
                val count = when (filter) {
                    StatusMediaFilter.ALL -> statuses.size
                    StatusMediaFilter.VIDEOS -> statuses.count { it.kind == MediaKind.VIDEO }
                    StatusMediaFilter.PHOTOS -> statuses.count { it.kind == MediaKind.PHOTO }
                }
                FilterChip(
                    selected = mediaFilter == filter,
                    onClick = { mediaFilter = filter },
                    label = {
                        Text(
                            text = if (count > 0) "${filter.label} ($count)" else filter.label,
                            maxLines = 1
                        )
                    },
                    modifier = Modifier.testTag("status_filter_${filter.name.lowercase()}")
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            if (unsavedVisible.size > 1) {
                FilledTonalButton(
                    onClick = { saveAllVisible() },
                    enabled = !isSavingAll,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("status_save_all_btn")
                ) {
                    if (isSavingAll) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Save All", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Folder permission / quick connect card
            if (needsFolderPermission || statuses.isEmpty()) {
                item(span = { GridItemSpan(2) }) {
                    StatusConnectCard(
                        connectedSources = connectedSources,
                        hasStatuses = statuses.isNotEmpty(),
                        isLoading = isLoading,
                        onConnectWhatsApp = { requestFolderFor(WhatsAppSource.WHATSAPP) },
                        onConnectBusiness = { requestFolderFor(WhatsAppSource.BUSINESS) },
                        onRefresh = { reloadStatuses() }
                    )
                }
            } else if (connectedSources.size < 2) {
                item(span = { GridItemSpan(2) }) {
                    val missing = if (WhatsAppSource.WHATSAPP in connectedSources) {
                        WhatsAppSource.BUSINESS
                    } else {
                        WhatsAppSource.WHATSAPP
                    }
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FolderOpen,
                                contentDescription = null,
                                tint = WhatsAppGreen,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Also connect ${missing.shortLabel} statuses?",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            TextButton(
                                onClick = { requestFolderFor(missing) },
                                modifier = Modifier.testTag("status_connect_extra_btn")
                            ) {
                                Text("Connect", color = WhatsAppGreen, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            if (filteredStatuses.isEmpty() && !needsFolderPermission && !isLoading) {
                item(span = { GridItemSpan(2) }) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 28.dp, horizontal = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DonutLarge,
                            contentDescription = null,
                            tint = WhatsAppGreen.copy(alpha = 0.7f),
                            modifier = Modifier.size(44.dp)
                        )
                        Text(
                            text = if (mediaFilter == StatusMediaFilter.ALL) {
                                "No statuses found yet"
                            } else {
                                "No ${mediaFilter.label.lowercase()} found"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = "Open WhatsApp, view the status you want, then come back and tap Refresh.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }

            items(filteredStatuses, key = { it.id }) { item ->
                StatusGridCard(
                    item = item,
                    isSaving = item.id in savingIds,
                    onClick = { previewItem = item },
                    onSaveClick = { saveOne(item) }
                )
            }
        }
            }
        }
    }

    previewItem?.let { item ->
        StatusPreviewDialog(
            item = item,
            isSaving = item.id in savingIds,
            onPlayVideo = {
                previewItem = null
                onPlayVideo(item.uri, item.mimeType)
            },
            onSaveClick = { saveOne(item) },
            onShareClick = { onShareMedia(item.uri, item.mimeType, item.fileName) },
            onDismiss = { previewItem = null }
        )
    }
}

@Composable
private fun StatusConnectCard(
    connectedSources: Set<WhatsAppSource>,
    hasStatuses: Boolean,
    isLoading: Boolean,
    onConnectWhatsApp: () -> Unit,
    onConnectBusiness: () -> Unit,
    onRefresh: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, WhatsAppGreen.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("status_connect_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            WhatsAppGreen.copy(alpha = 0.14f),
                            Color.Transparent
                        )
                    )
                )
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = WhatsAppGreen.copy(alpha = 0.2f),
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.DonutLarge,
                            contentDescription = null,
                            tint = WhatsAppGreen,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "WhatsApp Status Saver",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (connectedSources.isEmpty()) {
                            "Grant one-time folder access to view & save statuses"
                        } else {
                            "Folder connected — view a status in WhatsApp first"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "1. Open WhatsApp and watch the status you want.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "2. Tap below, select Android/media/com.whatsapp/WhatsApp/Media/.Statuses (or WhatsApp folder), and tap \"Use this folder\".",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onConnectWhatsApp,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = WhatsAppGreen,
                        contentColor = Color.Black
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("status_connect_wa_btn")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FolderOpen,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (WhatsAppSource.WHATSAPP in connectedSources) "Change WA" else "WhatsApp",
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                OutlinedButton(
                    onClick = onConnectBusiness,
                    border = BorderStroke(1.dp, WhatsAppGreen.copy(alpha = 0.7f)),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("status_connect_w4b_btn")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FolderOpen,
                        contentDescription = null,
                        tint = WhatsAppGreen,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (WhatsAppSource.BUSINESS in connectedSources) "Change Biz" else "WA Business",
                        color = WhatsAppGreen,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (connectedSources.isNotEmpty() && !hasStatuses) {
                FilledTonalButton(
                    onClick = onRefresh,
                    enabled = !isLoading,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("status_connect_refresh_btn")
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Refresh Statuses")
                }
            }
        }
    }
}

@Composable
private fun StatusGridCard(
    item: WhatsAppStatusItem,
    isSaving: Boolean,
    onClick: () -> Unit,
    onSaveClick: () -> Unit
) {
    val context = LocalContext.current
    val imageRequest = remember(item.uri) {
        ImageRequest.Builder(context)
            .data(item.uri)
            .crossfade(true)
            .build()
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            1.dp,
            if (item.isSaved) WhatsAppGreen.copy(alpha = 0.65f) else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(0.82f)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .testTag("status_card_${item.fileName}")
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            AsyncImage(
                model = imageRequest,
                contentDescription = item.fileName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )

            // Bottom gradient scrim for readable badges & button
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(78.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f))
                        )
                    )
            )

            // Top-left media type badge
            Surface(
                shape = RoundedCornerShape(50),
                color = Color.Black.copy(alpha = 0.6f),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = if (item.kind == MediaKind.VIDEO) Icons.Rounded.Movie else Icons.Rounded.Image,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = if (item.kind == MediaKind.VIDEO) "VIDEO" else "PHOTO",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // Center play indicator for video statuses
            if (item.kind == MediaKind.VIDEO) {
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.55f),
                    modifier = Modifier
                        .size(46.dp)
                        .align(Alignment.Center)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "Preview video status",
                            tint = Color.White,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }
            }

            // Bottom row: file size + Save button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .padding(start = 10.dp, end = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (item.source == WhatsAppSource.BUSINESS) "WA Biz" else "WhatsApp",
                        style = MaterialTheme.typography.labelSmall,
                        color = WhatsAppGreen,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                    Text(
                        text = formatByteSize(item.sizeBytes),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.85f),
                        maxLines = 1
                    )
                }
                IconButton(
                    onClick = onSaveClick,
                    enabled = !isSaving,
                    modifier = Modifier.testTag("status_save_btn_${item.fileName}")
                ) {
                    Surface(
                        shape = CircleShape,
                        color = if (item.isSaved) WhatsAppGreen else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            when {
                                isSaving -> CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = Color.Black
                                )
                                item.isSaved -> Icon(
                                    imageVector = Icons.Rounded.DownloadDone,
                                    contentDescription = "Saved to Gallery",
                                    tint = Color.Black,
                                    modifier = Modifier.size(20.dp)
                                )
                                else -> Icon(
                                    imageVector = Icons.Rounded.Download,
                                    contentDescription = "Download status",
                                    tint = Color.Black,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusPreviewDialog(
    item: WhatsAppStatusItem,
    isSaving: Boolean,
    onPlayVideo: () -> Unit,
    onSaveClick: () -> Unit,
    onShareClick: () -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            AsyncImage(
                model = item.uri,
                contentDescription = item.fileName,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .clickable {
                        if (item.kind == MediaKind.VIDEO) onPlayVideo()
                    }
            )

            if (item.kind == MediaKind.VIDEO) {
                Surface(
                    shape = CircleShape,
                    color = WhatsAppGreen.copy(alpha = 0.92f),
                    modifier = Modifier
                        .size(70.dp)
                        .align(Alignment.Center)
                        .clip(CircleShape)
                        .clickable(onClick = onPlayVideo)
                        .testTag("status_preview_play_btn")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "Play status video",
                            tint = Color.Black,
                            modifier = Modifier.size(40.dp)
                        )
                    }
                }
            }

            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.65f))
                    .padding(horizontal = 8.dp, vertical = 10.dp)
                    .align(Alignment.TopCenter),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close", tint = Color.White)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.source.displayName,
                        color = Color.White,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                    Text(
                        text = "${if (item.kind == MediaKind.VIDEO) "Video" else "Photo"} · ${formatByteSize(item.sizeBytes)}",
                        color = WhatsAppGreen,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }

            // Bottom action bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.78f))
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .align(Alignment.BottomCenter),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onShareClick,
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("status_preview_share_btn")
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Share", color = Color.White)
                }
                Button(
                    onClick = onSaveClick,
                    enabled = !isSaving,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (item.isSaved) WhatsAppGreen else MaterialTheme.colorScheme.primary,
                        contentColor = Color.Black
                    ),
                    modifier = Modifier
                        .weight(1.4f)
                        .height(48.dp)
                        .testTag("status_preview_save_btn")
                ) {
                    when {
                        isSaving -> CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = Color.Black
                        )
                        item.isSaved -> {
                            Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Saved", fontWeight = FontWeight.Bold)
                        }
                        else -> {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Save to Gallery", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}
