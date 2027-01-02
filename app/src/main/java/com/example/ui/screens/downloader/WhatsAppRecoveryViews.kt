package com.example.ui.screens.downloader

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.media.MediaPlayer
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.downloader.MediaKind
import com.example.downloader.RecoveryMediaFilter
import com.example.downloader.RecoveryMediaType
import com.example.downloader.RecoveryMessageFilter
import com.example.downloader.WhatsAppCapturedMessage
import com.example.downloader.WhatsAppRecoveredMedia
import com.example.downloader.WhatsAppRecoveryRepository
import com.example.downloader.WhatsAppSource
import com.example.downloader.formatByteSize
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val RecoveryGreen = Color(0xFF25D366)
private val DeletedRed = Color(0xFFFF5A5F)

@Composable
fun WhatsAppMessagesView(
    repository: WhatsAppRecoveryRepository,
    onShowMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val messages by repository.messages.collectAsState()

    var accessGranted by remember { mutableStateOf(repository.isNotificationAccessGranted()) }
    var filter by remember { mutableStateOf(RecoveryMessageFilter.ALL) }
    var query by remember { mutableStateOf("") }
    var showClearConfirm by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                accessGranted = repository.isNotificationAccessGranted()
                repository.refreshFromDisk()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val deletedCount = remember(messages) { messages.count { it.isDeleted } }
    val filtered = remember(messages, filter, query) {
        val q = query.trim().lowercase(Locale.US)
        messages.filter { msg ->
            val matchFilter = filter == RecoveryMessageFilter.ALL || msg.isDeleted
            val matchQuery = q.isEmpty() ||
                msg.sender.lowercase(Locale.US).contains(q) ||
                msg.conversationTitle.lowercase(Locale.US).contains(q) ||
                msg.text.lowercase(Locale.US).contains(q)
            matchFilter && matchQuery
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Status & permission card
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(
                1.dp,
                if (accessGranted) RecoveryGreen.copy(alpha = 0.55f) else DeletedRed.copy(alpha = 0.55f)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .testTag("wa_messages_permission_card")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(
                        imageVector = if (accessGranted) Icons.Rounded.NotificationsActive else Icons.Rounded.NotificationsOff,
                        contentDescription = null,
                        tint = if (accessGranted) RecoveryGreen else DeletedRed,
                        modifier = Modifier.size(22.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (accessGranted) "Anti-Delete Active" else "Enable Notification Access",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (accessGranted) {
                                "Incoming WhatsApp & WA Business messages are saved locally before deletion."
                            } else {
                                "Grant Notification Access so new WhatsApp messages stay saved here even if deleted."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (!accessGranted) {
                    Button(
                        onClick = {
                            runCatching {
                                context.startActivity(repository.createNotificationAccessSettingsIntent())
                            }.onFailure {
                                onShowMessage("Open Settings → Notification Access and enable this app.")
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = RecoveryGreen, contentColor = Color.Black),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("wa_enable_notif_access_btn")
                    ) {
                        Text("Allow Notification Access", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // Filter row + Clear button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            RecoveryMessageFilter.entries.forEach { item ->
                val count = if (item == RecoveryMessageFilter.ALL) messages.size else deletedCount
                FilterChip(
                    selected = filter == item,
                    onClick = { filter = item },
                    label = { Text(if (count > 0) "${item.label} ($count)" else item.label, maxLines = 1) },
                    modifier = Modifier.testTag("wa_msg_filter_${item.name.lowercase(Locale.US)}")
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            IconButton(
                onClick = {
                    accessGranted = repository.isNotificationAccessGranted()
                    repository.refreshFromDisk()
                },
                modifier = Modifier.testTag("wa_msg_refresh_btn")
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Refresh messages", tint = MaterialTheme.colorScheme.primary)
            }
            if (messages.isNotEmpty()) {
                IconButton(
                    onClick = { showClearConfirm = true },
                    modifier = Modifier.testTag("wa_msg_clear_btn")
                ) {
                    Icon(Icons.Rounded.DeleteSweep, contentDescription = "Clear all messages", tint = DeletedRed)
                }
            }
        }

        if (messages.isNotEmpty()) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                placeholder = { Text("Search sender or message…") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = if (query.isNotEmpty()) {
                    {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                        }
                    }
                } else null,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .testTag("wa_msg_search_input")
            )
        }

        if (filtered.isEmpty()) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.NotificationsActive,
                    contentDescription = null,
                    tint = RecoveryGreen.copy(alpha = 0.65f),
                    modifier = Modifier.size(44.dp)
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = if (filter == RecoveryMessageFilter.DELETED) "No deleted messages yet" else "No saved messages yet",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Only messages received while Notification Access is ON can be saved here.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filtered, key = { it.id }) { msg ->
                    MessageHistoryCard(
                        message = msg,
                        onCopy = {
                            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cb?.setPrimaryClip(ClipData.newPlainText("WhatsApp Message", msg.text))
                            onShowMessage("Message copied.")
                        },
                        onDelete = { repository.deleteMessage(msg.id) }
                    )
                }
            }
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("Clear Saved Messages?") },
            text = { Text("This deletes the saved message history inside this app only.") },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) { Text("Cancel") }
            },
            confirmButton = {
                Button(
                    onClick = {
                        repository.clearAllMessages()
                        showClearConfirm = false
                        onShowMessage("Saved messages cleared.")
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = DeletedRed, contentColor = Color.White)
                ) { Text("Clear") }
            }
        )
    }
}

@Composable
private fun MessageHistoryCard(
    message: WhatsAppCapturedMessage,
    onCopy: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            1.dp,
            if (message.isDeleted) DeletedRed.copy(alpha = 0.65f) else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("wa_msg_card_${message.id}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, top = 12.dp, end = 6.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(end = 8.dp)
            ) {
                Text(
                    text = message.displaySender,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (message.isDeleted) {
                    DeletedBadge()
                }
                Surface(
                    shape = RoundedCornerShape(50),
                    color = RecoveryGreen.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = message.sourceLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = RecoveryGreen,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }
            Text(
                text = message.text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(end = 8.dp)
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = formatRecoveryTimestamp(message.timestampMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onCopy) {
                    Icon(
                        Icons.Rounded.ContentCopy,
                        contentDescription = "Copy message",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Rounded.DeleteOutline,
                        contentDescription = "Delete saved message",
                        tint = DeletedRed,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun WhatsAppRecoveredMediaView(
    repository: WhatsAppRecoveryRepository,
    onPlayVideo: (Uri, String) -> Unit,
    onShareMedia: (Uri, String, String) -> Unit,
    onMediaSavedToGallery: (MediaKind) -> Unit,
    onShowMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val allRecovered by repository.recoveredMedia.collectAsState()

    var pendingSource by remember { mutableStateOf(WhatsAppSource.WHATSAPP) }
    var connectedSources by remember { mutableStateOf(repository.getConnectedMediaSources()) }
    var needsFolderPermission by remember { mutableStateOf(false) }
    var isSyncing by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf(RecoveryMediaFilter.ALL) }
    var savingIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var previewItem by remember { mutableStateOf<WhatsAppRecoveredMedia?>(null) }

    fun syncNow() {
        if (isSyncing) return
        scope.launch {
            isSyncing = true
            val res = repository.syncMediaBackup()
            connectedSources = res.connectedMediaSources
            needsFolderPermission = res.needsMediaFolderPermission
            isSyncing = false
            if (res.newlyBackedUp > 0 || res.newlyMarkedDeleted > 0) {
                onShowMessage("Saved ${res.newlyBackedUp} new file(s) · ${res.newlyMarkedDeleted} deleted detected.")
            } else if (res.storageCapReached) {
                onShowMessage("Backup storage limit (2 GB) reached. Delete old items to save more.")
            }
        }
    }

    val mediaFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val uri = result.data?.data
            if (uri != null && repository.saveMediaTreePermission(pendingSource, uri)) {
                connectedSources = repository.getConnectedMediaSources()
                onShowMessage("${pendingSource.displayName} Media folder connected!")
                syncNow()
            } else {
                onShowMessage("Could not save folder access. Please try again.")
            }
        }
    }

    fun requestMediaFolder(source: WhatsAppSource) {
        pendingSource = source
        runCatching {
            mediaFolderLauncher.launch(repository.createOpenMediaFolderIntent(source))
        }.onFailure {
            onShowMessage("Unable to open folder picker on this device.")
        }
    }

    fun saveToGallery(entry: WhatsAppRecoveredMedia) {
        if (entry.id in savingIds) return
        scope.launch {
            savingIds = savingIds + entry.id
            repository.saveRecoveredToPublicGallery(entry)
                .onSuccess { saved ->
                    onMediaSavedToGallery(saved.kind)
                    onShowMessage("Saved to Gallery (${saved.displayPath})")
                }
                .onFailure { err ->
                    onShowMessage("Save failed: ${err.message ?: "error"}")
                }
            savingIds = savingIds - entry.id
        }
    }

    LaunchedEffect(Unit) {
        syncNow()
    }

    val visualMedia = remember(allRecovered) {
        allRecovered.filter { it.mediaType == RecoveryMediaType.VIDEO || it.mediaType == RecoveryMediaType.PHOTO }
    }
    val filtered = remember(visualMedia, filter) {
        when (filter) {
            RecoveryMediaFilter.ALL -> visualMedia
            RecoveryMediaFilter.DELETED -> visualMedia.filter { it.wasDeletedFromSource }
            RecoveryMediaFilter.VIDEOS -> visualMedia.filter { it.mediaType == RecoveryMediaType.VIDEO }
            RecoveryMediaFilter.PHOTOS -> visualMedia.filter { it.mediaType == RecoveryMediaType.PHOTO }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            RecoveryMediaFilter.entries.forEach { item ->
                val count = when (item) {
                    RecoveryMediaFilter.ALL -> visualMedia.size
                    RecoveryMediaFilter.DELETED -> visualMedia.count { it.wasDeletedFromSource }
                    RecoveryMediaFilter.VIDEOS -> visualMedia.count { it.mediaType == RecoveryMediaType.VIDEO }
                    RecoveryMediaFilter.PHOTOS -> visualMedia.count { it.mediaType == RecoveryMediaType.PHOTO }
                }
                FilterChip(
                    selected = filter == item,
                    onClick = { filter = item },
                    label = { Text(if (count > 0) "${item.label} ($count)" else item.label, maxLines = 1) },
                    modifier = Modifier.testTag("wa_media_filter_${item.name.lowercase(Locale.US)}")
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            IconButton(onClick = { syncNow() }, modifier = Modifier.testTag("wa_media_sync_btn")) {
                if (isSyncing) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = RecoveryGreen)
                } else {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Sync media backup", tint = MaterialTheme.colorScheme.primary)
                }
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (needsFolderPermission || connectedSources.isEmpty()) {
                item(span = { GridItemSpan(2) }) {
                    MediaFolderConnectCard(
                        title = "Auto-Backup Videos, Photos & Voice",
                        subtitle = "Select Android/media/com.whatsapp/WhatsApp/Media once. New media is copied safely inside this app so sender deletes can't remove it.",
                        connectedSources = connectedSources,
                        onConnectWhatsApp = { requestMediaFolder(WhatsAppSource.WHATSAPP) },
                        onConnectBusiness = { requestMediaFolder(WhatsAppSource.BUSINESS) }
                    )
                }
            }

            if (filtered.isEmpty() && !needsFolderPermission && !isSyncing) {
                item(span = { GridItemSpan(2) }) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 28.dp, horizontal = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Movie,
                            contentDescription = null,
                            tint = RecoveryGreen.copy(alpha = 0.65f),
                            modifier = Modifier.size(44.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "No backed-up media yet",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Tap Refresh after receiving a video or photo on WhatsApp to keep a safe copy here.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }

            items(filtered, key = { it.id }) { entry ->
                val file = remember(entry.backupFileName) { repository.getBackupFile(entry) }
                val shareUri = remember(entry.id) { runCatching { repository.getShareUri(entry) }.getOrElse { Uri.fromFile(file) } }
                RecoveredMediaGridCard(
                    entry = entry,
                    previewModel = file,
                    isSaving = entry.id in savingIds,
                    onClick = { previewItem = entry },
                    onSaveClick = { saveToGallery(entry) },
                    onShareClick = { onShareMedia(shareUri, entry.mimeType, entry.originalName) }
                )
            }
        }
    }

    previewItem?.let { item ->
        val file = remember(item.backupFileName) { repository.getBackupFile(item) }
        val shareUri = remember(item.id) { runCatching { repository.getShareUri(item) }.getOrElse { Uri.fromFile(file) } }
        RecoveredMediaPreviewDialog(
            entry = item,
            previewModel = file,
            isSaving = item.id in savingIds,
            onPlayVideo = {
                previewItem = null
                onPlayVideo(shareUri, item.mimeType)
            },
            onSave = { saveToGallery(item) },
            onShare = { onShareMedia(shareUri, item.mimeType, item.originalName) },
            onDelete = {
                repository.deleteRecoveredMedia(item.id)
                previewItem = null
                onShowMessage("Removed backup copy.")
            },
            onDismiss = { previewItem = null }
        )
    }
}

@Composable
fun WhatsAppVoiceNotesView(
    repository: WhatsAppRecoveryRepository,
    onShareMedia: (Uri, String, String) -> Unit,
    onMediaSavedToGallery: (MediaKind) -> Unit,
    onShowMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val allRecovered by repository.recoveredMedia.collectAsState()

    var pendingSource by remember { mutableStateOf(WhatsAppSource.WHATSAPP) }
    var connectedSources by remember { mutableStateOf(repository.getConnectedMediaSources()) }
    var needsFolderPermission by remember { mutableStateOf(false) }
    var isSyncing by remember { mutableStateOf(false) }
    var savingIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    // Inline MediaPlayer state for instant voice message playback (.opus / .ogg / .m4a / .mp3)
    var playingId by remember { mutableStateOf<String?>(null) }
    var isPlaying by remember { mutableStateOf(false) }
    var durationMs by remember { mutableIntStateOf(0) }
    var positionMs by remember { mutableIntStateOf(0) }
    val playerHolder = remember { arrayOfNulls<MediaPlayer>(1) }

    fun stopAudio() {
        runCatching {
            playerHolder[0]?.stop()
            playerHolder[0]?.release()
        }
        playerHolder[0] = null
        playingId = null
        isPlaying = false
        durationMs = 0
        positionMs = 0
    }

    DisposableEffect(Unit) {
        onDispose { stopAudio() }
    }

    LaunchedEffect(playingId, isPlaying) {
        while (playingId != null && isPlaying) {
            val mp = playerHolder[0]
            if (mp != null) {
                runCatching {
                    positionMs = mp.currentPosition
                    if (mp.duration > 0) durationMs = mp.duration
                }
            }
            delay(250L)
        }
    }

    fun togglePlay(entry: WhatsAppRecoveredMedia) {
        val currentMp = playerHolder[0]
        if (playingId == entry.id && currentMp != null) {
            if (isPlaying) {
                runCatching { currentMp.pause() }
                isPlaying = false
            } else {
                runCatching { currentMp.start() }
                isPlaying = true
            }
            return
        }
        stopAudio()
        val file = repository.getBackupFile(entry)
        if (!file.exists()) {
            onShowMessage("Voice note file is missing.")
            return
        }
        runCatching {
            val mp = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener {
                    isPlaying = false
                    positionMs = 0
                }
                prepare()
                start()
            }
            playerHolder[0] = mp
            playingId = entry.id
            isPlaying = true
            durationMs = mp.duration.coerceAtLeast(0)
            positionMs = 0
        }.onFailure { err ->
            onShowMessage("Unable to play voice note: ${err.message ?: "unsupported format"}")
        }
    }

    fun syncNow() {
        if (isSyncing) return
        scope.launch {
            isSyncing = true
            val res = repository.syncMediaBackup()
            connectedSources = res.connectedMediaSources
            needsFolderPermission = res.needsMediaFolderPermission
            isSyncing = false
            if (res.newlyBackedUp > 0 || res.newlyMarkedDeleted > 0) {
                onShowMessage("Synced ${res.newlyBackedUp} new file(s) · ${res.newlyMarkedDeleted} deleted detected.")
            }
        }
    }

    val mediaFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val uri = result.data?.data
            if (uri != null && repository.saveMediaTreePermission(pendingSource, uri)) {
                connectedSources = repository.getConnectedMediaSources()
                onShowMessage("${pendingSource.displayName} Media folder connected!")
                syncNow()
            }
        }
    }

    fun requestMediaFolder(source: WhatsAppSource) {
        pendingSource = source
        runCatching {
            mediaFolderLauncher.launch(repository.createOpenMediaFolderIntent(source))
        }.onFailure {
            onShowMessage("Unable to open folder picker on this device.")
        }
    }

    fun saveVoice(entry: WhatsAppRecoveredMedia) {
        if (entry.id in savingIds) return
        scope.launch {
            savingIds = savingIds + entry.id
            repository.saveRecoveredToPublicGallery(entry)
                .onSuccess { saved ->
                    onMediaSavedToGallery(saved.kind)
                    onShowMessage("Voice note saved to ${saved.displayPath}")
                }
                .onFailure { err ->
                    onShowMessage("Save failed: ${err.message ?: "error"}")
                }
            savingIds = savingIds - entry.id
        }
    }

    LaunchedEffect(Unit) {
        syncNow()
    }

    val voiceItems = remember(allRecovered) {
        allRecovered.filter { it.mediaType == RecoveryMediaType.VOICE || it.mediaType == RecoveryMediaType.AUDIO }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Rounded.Mic, contentDescription = null, tint = RecoveryGreen, modifier = Modifier.size(20.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "Voice Messages & Audio (${voiceItems.size})",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = { syncNow() }, modifier = Modifier.testTag("wa_voice_sync_btn")) {
                if (isSyncing) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = RecoveryGreen)
                } else {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Sync voice notes", tint = MaterialTheme.colorScheme.primary)
                }
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (needsFolderPermission || connectedSources.isEmpty()) {
                item {
                    MediaFolderConnectCard(
                        title = "Save WhatsApp Voice Messages",
                        subtitle = "Connect your WhatsApp Media folder once to automatically back up incoming voice notes (.opus / .ogg / .m4a) so you can play & save them even if deleted.",
                        connectedSources = connectedSources,
                        onConnectWhatsApp = { requestMediaFolder(WhatsAppSource.WHATSAPP) },
                        onConnectBusiness = { requestMediaFolder(WhatsAppSource.BUSINESS) }
                    )
                }
            }

            if (voiceItems.isEmpty() && !needsFolderPermission && !isSyncing) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 28.dp, horizontal = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = null,
                            tint = RecoveryGreen.copy(alpha = 0.65f),
                            modifier = Modifier.size(44.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "No voice notes saved yet",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Play or receive voice notes in WhatsApp, then tap Refresh to save them here.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }

            items(voiceItems, key = { it.id }) { entry ->
                val isCurrent = playingId == entry.id
                val shareUri = remember(entry.id) {
                    runCatching { repository.getShareUri(entry) }.getOrElse { Uri.fromFile(repository.getBackupFile(entry)) }
                }
                val progress = if (isCurrent && durationMs > 0) {
                    (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                } else 0f

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(
                        1.dp,
                        when {
                            entry.wasDeletedFromSource -> DeletedRed.copy(alpha = 0.65f)
                            isCurrent -> RecoveryGreen.copy(alpha = 0.7f)
                            else -> MaterialTheme.colorScheme.outlineVariant
                        }
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("wa_voice_card_${entry.id}")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { togglePlay(entry) },
                                modifier = Modifier.testTag("wa_voice_play_${entry.id}")
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = RecoveryGreen,
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = if (isCurrent && isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                            contentDescription = if (isCurrent && isPlaying) "Pause voice note" else "Play voice note",
                                            tint = Color.Black,
                                            modifier = Modifier.size(22.dp)
                                        )
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = entry.originalName,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (entry.wasDeletedFromSource) DeletedBadge()
                                }
                                Text(
                                    text = buildString {
                                        append(entry.source.shortLabel)
                                        append(" · ")
                                        append(formatByteSize(entry.sizeBytes))
                                        append(" · ")
                                        append(formatRecoveryTimestamp(entry.sourceLastModifiedMs.takeIf { it > 0L } ?: entry.capturedAtMs))
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        if (isCurrent) {
                            LinearProgressIndicator(
                                progress = { progress },
                                color = RecoveryGreen,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(50))
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                onClick = { saveVoice(entry) },
                                enabled = entry.id !in savingIds
                            ) {
                                Icon(
                                    imageVector = if (entry.isSavedToGallery) Icons.Rounded.DownloadDone else Icons.Rounded.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                    tint = RecoveryGreen
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    if (entry.isSavedToGallery) "Saved" else "Save",
                                    color = RecoveryGreen
                                )
                            }
                            IconButton(onClick = { onShareMedia(shareUri, entry.mimeType, entry.originalName) }) {
                                Icon(
                                    Icons.Rounded.Share,
                                    contentDescription = "Share voice note",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            IconButton(onClick = {
                                if (playingId == entry.id) stopAudio()
                                repository.deleteRecoveredMedia(entry.id)
                                onShowMessage("Voice note removed.")
                            }) {
                                Icon(
                                    Icons.Rounded.DeleteOutline,
                                    contentDescription = "Delete voice note",
                                    tint = DeletedRed,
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
private fun MediaFolderConnectCard(
    title: String,
    subtitle: String,
    connectedSources: Set<WhatsAppSource>,
    onConnectWhatsApp: () -> Unit,
    onConnectBusiness: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, RecoveryGreen.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("wa_recovery_media_connect_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(RecoveryGreen.copy(alpha = 0.12f), Color.Transparent)))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(text = title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onConnectWhatsApp,
                    colors = ButtonDefaults.buttonColors(containerColor = RecoveryGreen, contentColor = Color.Black),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("wa_recovery_connect_wa_btn")
                ) {
                    Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        if (WhatsAppSource.WHATSAPP in connectedSources) "Change WA" else "WhatsApp",
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
                OutlinedButton(
                    onClick = onConnectBusiness,
                    border = BorderStroke(1.dp, RecoveryGreen.copy(alpha = 0.7f)),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("wa_recovery_connect_biz_btn")
                ) {
                    Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = RecoveryGreen, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        if (WhatsAppSource.BUSINESS in connectedSources) "Change Biz" else "WA Business",
                        color = RecoveryGreen,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun RecoveredMediaGridCard(
    entry: WhatsAppRecoveredMedia,
    previewModel: Any,
    isSaving: Boolean,
    onClick: () -> Unit,
    onSaveClick: () -> Unit,
    onShareClick: () -> Unit
) {
    val context = LocalContext.current
    val req = remember(previewModel) {
        ImageRequest.Builder(context).data(previewModel).crossfade(true).build()
    }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            1.dp,
            if (entry.wasDeletedFromSource) DeletedRed.copy(alpha = 0.75f) else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(0.84f)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            AsyncImage(
                model = req,
                contentDescription = entry.originalName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(74.dp)
                    .align(Alignment.BottomCenter)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f))))
            )
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Surface(shape = RoundedCornerShape(50), color = Color.Black.copy(alpha = 0.65f)) {
                    Row(
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            imageVector = if (entry.mediaType == RecoveryMediaType.VIDEO) Icons.Rounded.Movie else Icons.Rounded.Image,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = if (entry.mediaType == RecoveryMediaType.VIDEO) "VIDEO" else "PHOTO",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                if (entry.wasDeletedFromSource) DeletedBadge()
            }

            if (entry.mediaType == RecoveryMediaType.VIDEO) {
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.55f),
                    modifier = Modifier.size(44.dp).align(Alignment.Center)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = "Play video", tint = Color.White, modifier = Modifier.size(28.dp))
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .padding(start = 8.dp, end = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = formatByteSize(entry.sizeBytes),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onShareClick) {
                    Icon(Icons.Rounded.Share, contentDescription = "Share", tint = Color.White, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = onSaveClick, enabled = !isSaving) {
                    if (isSaving) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = RecoveryGreen)
                    } else {
                        Icon(
                            imageVector = if (entry.isSavedToGallery) Icons.Rounded.DownloadDone else Icons.Rounded.Download,
                            contentDescription = "Save to Gallery",
                            tint = RecoveryGreen,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RecoveredMediaPreviewDialog(
    entry: WhatsAppRecoveredMedia,
    previewModel: Any,
    isSaving: Boolean,
    onPlayVideo: () -> Unit,
    onSave: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
            AsyncImage(
                model = previewModel,
                contentDescription = entry.originalName,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .clickable { if (entry.mediaType == RecoveryMediaType.VIDEO) onPlayVideo() }
            )
            if (entry.mediaType == RecoveryMediaType.VIDEO) {
                Surface(
                    shape = CircleShape,
                    color = RecoveryGreen.copy(alpha = 0.92f),
                    modifier = Modifier
                        .size(70.dp)
                        .align(Alignment.Center)
                        .clip(CircleShape)
                        .clickable(onClick = onPlayVideo)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = "Play video", tint = Color.Black, modifier = Modifier.size(40.dp))
                    }
                }
            }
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
                        text = entry.originalName,
                        color = Color.White,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (entry.wasDeletedFromSource) "Deleted in WhatsApp · Saved safely here" else "${entry.source.shortLabel} · ${formatByteSize(entry.sizeBytes)}",
                        color = if (entry.wasDeletedFromSource) DeletedRed else RecoveryGreen,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete backup", tint = DeletedRed)
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.8f))
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .align(Alignment.BottomCenter),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onShare,
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.5f)),
                    modifier = Modifier.weight(1f).height(48.dp)
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Share", color = Color.White)
                }
                Button(
                    onClick = onSave,
                    enabled = !isSaving,
                    colors = ButtonDefaults.buttonColors(containerColor = RecoveryGreen, contentColor = Color.Black),
                    modifier = Modifier.weight(1.3f).height(48.dp)
                ) {
                    Icon(
                        if (entry.isSavedToGallery) Icons.Rounded.CheckCircle else Icons.Rounded.Download,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (entry.isSavedToGallery) "Saved" else "Save to Gallery", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun DeletedBadge() {
    Surface(
        shape = RoundedCornerShape(50),
        color = DeletedRed
    ) {
        Text(
            text = "DELETED",
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
        )
    }
}

private fun formatRecoveryTimestamp(ms: Long): String {
    if (ms <= 0L) return ""
    return runCatching {
        SimpleDateFormat("dd MMM · hh:mm a", Locale.US).format(Date(ms))
    }.getOrDefault("")
}
