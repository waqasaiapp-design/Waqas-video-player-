package com.example.ui.screens.editor

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ColorLens
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.editor.EditorExportEngine
import com.example.editor.EditorExportResult
import com.example.editor.EditorExportStatus
import com.example.editor.EditorMode
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.SlateContainer
import com.example.ui.theme.SlateOutline
import kotlinx.coroutines.launch

internal val EditorAccentRose = Color(0xFFFF4D6D)
internal val EditorAccentAmber = Color(0xFFFFB703)
internal val EditorAccentViolet = Color(0xFF9B5DE5)
internal val EditorAccentMint = Color(0xFF06D6A0)

@Composable
fun StudioEditorRootScreen(
    onPlayExportedVideo: (Uri, String) -> Unit,
    onOpenPhotosGallery: () -> Unit,
    onShareMedia: (Uri, String, String) -> Unit,
    onMediaExported: (EditorMode) -> Unit,
    onShowMessage: (String) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val exportEngine = remember(context) { EditorExportEngine(context.applicationContext) }

    var mode by remember { mutableStateOf(EditorMode.HUB) }
    var selectedVideoUri by remember { mutableStateOf<Uri?>(null) }
    var selectedVideoName by remember { mutableStateOf("") }
    var selectedPhotoUri by remember { mutableStateOf<Uri?>(null) }
    var selectedPhotoName by remember { mutableStateOf("") }
    var selectedAudioUri by remember { mutableStateOf<Uri?>(null) }
    var selectedAudioName by remember { mutableStateOf("") }
    var audioIsFromVideo by remember { mutableStateOf(false) }

    var exportStatus by remember { mutableStateOf<EditorExportStatus>(EditorExportStatus.Idle) }
    var lastExport by remember { mutableStateOf<EditorExportResult?>(null) }

    fun resolveDisplayName(uri: Uri, fallback: String): String {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { fallback } ?: fallback
    }

    val pickVideoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            selectedVideoUri = uri
            selectedVideoName = resolveDisplayName(uri, "Video")
            mode = EditorMode.VIDEO
        }
    }

    val pickPhotoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            selectedPhotoUri = uri
            selectedPhotoName = resolveDisplayName(uri, "Photo")
            mode = EditorMode.PHOTO
        }
    }

    val pickAudioLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            selectedAudioUri = uri
            selectedAudioName = resolveDisplayName(uri, "Audio")
            audioIsFromVideo = false
            mode = EditorMode.AUDIO
        }
    }

    val extractFromVideoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            selectedAudioUri = uri
            selectedAudioName = resolveDisplayName(uri, "Video Audio")
            audioIsFromVideo = true
            mode = EditorMode.AUDIO
        }
    }

    BackHandler(enabled = mode != EditorMode.HUB) {
        mode = EditorMode.HUB
    }

    when (mode) {
        EditorMode.HUB -> {
            EditorHubContent(
                lastExport = lastExport,
                onPickVideo = {
                    pickVideoLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                },
                onPickPhoto = {
                    pickPhotoLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
                onPickAudio = {
                    runCatching { pickAudioLauncher.launch("audio/*") }
                        .onFailure { onShowMessage("Unable to open audio picker.") }
                },
                onExtractAudioFromVideo = {
                    extractFromVideoLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                },
                onOpenLastExport = { res ->
                    when (res.mode) {
                        EditorMode.VIDEO, EditorMode.AUDIO -> onPlayExportedVideo(res.uri, res.mimeType)
                        EditorMode.PHOTO -> onOpenPhotosGallery()
                        EditorMode.HUB -> Unit
                    }
                },
                onShareLastExport = { res ->
                    onShareMedia(res.uri, res.mimeType, res.displayPath.substringAfterLast('/'))
                },
                onBack = onBack
            )
        }

        EditorMode.VIDEO -> {
            val uri = selectedVideoUri
            if (uri == null) {
                mode = EditorMode.HUB
            } else {
                VideoEditorScreen(
                    videoUri = uri,
                    videoName = selectedVideoName,
                    exportEngine = exportEngine,
                    onExport = { editState ->
                        exportStatus = EditorExportStatus.Exporting(0, "Exporting Video (H.264 / AAC)…")
                        scope.launch {
                            exportEngine.exportVideo(editState) { pct ->
                                exportStatus = EditorExportStatus.Exporting(pct, "Exporting Video… $pct%")
                            }.onSuccess { result ->
                                lastExport = result
                                exportStatus = EditorExportStatus.Success(result)
                                onMediaExported(EditorMode.VIDEO)
                            }.onFailure { err ->
                                exportStatus = EditorExportStatus.Error(err.message ?: "Video export failed.")
                            }
                        }
                    },
                    onShowMessage = onShowMessage,
                    onBack = { mode = EditorMode.HUB }
                )
            }
        }

        EditorMode.PHOTO -> {
            val uri = selectedPhotoUri
            if (uri == null) {
                mode = EditorMode.HUB
            } else {
                PhotoEditorScreen(
                    photoUri = uri,
                    photoName = selectedPhotoName,
                    exportEngine = exportEngine,
                    onExport = { bitmap, editState ->
                        exportStatus = EditorExportStatus.Exporting(40, "Saving High-Quality Photo…")
                        scope.launch {
                            exportEngine.exportPhoto(bitmap, editState)
                                .onSuccess { result ->
                                    lastExport = result
                                    exportStatus = EditorExportStatus.Success(result)
                                    onMediaExported(EditorMode.PHOTO)
                                }
                                .onFailure { err ->
                                    exportStatus = EditorExportStatus.Error(err.message ?: "Photo export failed.")
                                }
                        }
                    },
                    onShowMessage = onShowMessage,
                    onBack = { mode = EditorMode.HUB }
                )
            }
        }

        EditorMode.AUDIO -> {
            val uri = selectedAudioUri
            if (uri == null) {
                mode = EditorMode.HUB
            } else {
                AudioEditorScreen(
                    audioUri = uri,
                    audioName = selectedAudioName,
                    isFromVideo = audioIsFromVideo,
                    exportEngine = exportEngine,
                    onExport = { editState ->
                        exportStatus = EditorExportStatus.Exporting(0, if (audioIsFromVideo) "Extracting & Saving Audio…" else "Exporting Audio (AAC)…")
                        scope.launch {
                            exportEngine.exportAudio(editState) { pct ->
                                exportStatus = EditorExportStatus.Exporting(pct, "Processing Audio… $pct%")
                            }.onSuccess { result ->
                                lastExport = result
                                exportStatus = EditorExportStatus.Success(result)
                                onMediaExported(EditorMode.AUDIO)
                            }.onFailure { err ->
                                exportStatus = EditorExportStatus.Error(err.message ?: "Audio export failed.")
                            }
                        }
                    },
                    onShowMessage = onShowMessage,
                    onBack = { mode = EditorMode.HUB }
                )
            }
        }
    }

    // Export status dialog shared across Video, Photo, and Audio Studios
    when (val status = exportStatus) {
        EditorExportStatus.Idle -> Unit
        is EditorExportStatus.Exporting -> {
            AlertDialog(
                onDismissRequest = {},
                containerColor = SlateContainer,
                title = { Text("Saving Creation", fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(status.label, style = MaterialTheme.typography.bodyMedium)
                        LinearProgressIndicator(
                            progress = { (status.progressPercent / 100f).coerceIn(0f, 1f) },
                            color = ElectricCyan,
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50))
                        )
                        Text(
                            text = "${status.progressPercent}% · Keep app open until finished.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            exportEngine.cancelActiveExport()
                            exportStatus = EditorExportStatus.Idle
                            onShowMessage("Export canceled.")
                        }
                    ) { Text("Cancel", color = EditorAccentRose) }
                }
            )
        }
        is EditorExportStatus.Success -> {
            val res = status.result
            AlertDialog(
                onDismissRequest = { exportStatus = EditorExportStatus.Idle },
                containerColor = SlateContainer,
                icon = { Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = EditorAccentMint, modifier = Modifier.size(36.dp)) },
                title = { Text("Saved Successfully!", fontWeight = FontWeight.Bold) },
                text = {
                    Text(
                        text = "Exported to:\n${res.displayPath}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                },
                dismissButton = {
                    OutlinedButton(onClick = {
                        onShareMedia(res.uri, res.mimeType, res.displayPath.substringAfterLast('/'))
                    }) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Share")
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            exportStatus = EditorExportStatus.Idle
                            when (res.mode) {
                                EditorMode.VIDEO, EditorMode.AUDIO -> onPlayExportedVideo(res.uri, res.mimeType)
                                EditorMode.PHOTO -> onOpenPhotosGallery()
                                EditorMode.HUB -> Unit
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = EditorAccentMint, contentColor = Color.Black)
                    ) {
                        Text(if (res.mode == EditorMode.PHOTO) "View Photo" else "Play Now", fontWeight = FontWeight.Bold)
                    }
                }
            )
        }
        is EditorExportStatus.Error -> {
            AlertDialog(
                onDismissRequest = { exportStatus = EditorExportStatus.Idle },
                containerColor = SlateContainer,
                icon = { Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = EditorAccentRose, modifier = Modifier.size(34.dp)) },
                title = { Text("Export Failed", fontWeight = FontWeight.Bold) },
                text = { Text(status.message, style = MaterialTheme.typography.bodySmall) },
                confirmButton = {
                    Button(onClick = { exportStatus = EditorExportStatus.Idle }) { Text("Close") }
                }
            )
        }
    }
}

@Composable
private fun EditorHubContent(
    lastExport: EditorExportResult?,
    onPickVideo: () -> Unit,
    onPickPhoto: () -> Unit,
    onPickAudio: () -> Unit,
    onExtractAudioFromVideo: () -> Unit,
    onOpenLastExport: (EditorExportResult) -> Unit,
    onShareLastExport: (EditorExportResult) -> Unit,
    onBack: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianCanvas)
    ) {
        // Top Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("editor_hub_back")) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Studio Editor",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                )
                Text(
                    text = "Video · Photo · Audio · Offline Export",
                    style = MaterialTheme.typography.labelSmall,
                    color = ElectricCyan
                )
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // InShot-style "CREATE NEW" 3-card hero row
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "CREATE NEW",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.Bold
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        HubActionCard(
                            title = "Video",
                            subtitle = "Trim · Mix",
                            icon = Icons.Rounded.VideoLibrary,
                            gradient = listOf(Color(0xFFFF4D6D), Color(0xFFFF85A1)),
                            modifier = Modifier.weight(1f).testTag("editor_new_video_btn"),
                            onClick = onPickVideo
                        )
                        HubActionCard(
                            title = "Photo",
                            subtitle = "Filter · Text",
                            icon = Icons.Rounded.PhotoLibrary,
                            gradient = listOf(Color(0xFF00B4D8), Color(0xFF00E5FF)),
                            modifier = Modifier.weight(1f).testTag("editor_new_photo_btn"),
                            onClick = onPickPhoto
                        )
                        HubActionCard(
                            title = "Audio",
                            subtitle = "Cut · Speed",
                            icon = Icons.Rounded.Audiotrack,
                            gradient = listOf(Color(0xFF7B2CBF), Color(0xFF9B5DE5)),
                            modifier = Modifier.weight(1f).testTag("editor_new_audio_btn"),
                            onClick = onPickAudio
                        )
                    }
                }
            }

            // Extract Audio from Video quick card
            item {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = SlateContainer,
                    border = BorderStroke(1.dp, EditorAccentMint.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .clickable(onClick = onExtractAudioFromVideo)
                        .testTag("editor_extract_audio_btn")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = EditorAccentMint.copy(alpha = 0.2f),
                            modifier = Modifier.size(46.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.GraphicEq, contentDescription = null, tint = EditorAccentMint, modifier = Modifier.size(24.dp))
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Extract Audio from Video", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Text(
                                "Convert any video to MP4/M4A audio, trim, and adjust speed or volume.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // Feature summary grid
            item {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = SlateContainer,
                    border = BorderStroke(1.dp, SlateOutline.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text("Included Pro Tools", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            MiniFeatureBadge(Icons.Rounded.ContentCut, "Trim", EditorAccentRose)
                            MiniFeatureBadge(Icons.Rounded.MusicNote, "Music Mix", EditorAccentViolet)
                            MiniFeatureBadge(Icons.Rounded.ColorLens, "Filters", ElectricCyan)
                            MiniFeatureBadge(Icons.Rounded.Speed, "Speed", EditorAccentAmber)
                            MiniFeatureBadge(Icons.Rounded.TextFields, "Text", EditorAccentMint)
                        }
                    }
                }
            }

            // Last Export card
            if (lastExport != null) {
                item {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = SlateContainer,
                        border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.55f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = ElectricCyan.copy(alpha = 0.2f),
                                modifier = Modifier.size(44.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = ElectricCyan, modifier = Modifier.size(26.dp))
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Latest Export", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                Text(
                                    text = lastExport.displayPath,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(onClick = { onShareLastExport(lastExport) }) {
                                Icon(Icons.Rounded.Share, contentDescription = "Share export", tint = ElectricCyan)
                            }
                            Button(
                                onClick = { onOpenLastExport(lastExport) },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                modifier = Modifier.height(48.dp)
                            ) {
                                Text(if (lastExport.mode == EditorMode.PHOTO) "View" else "Play")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HubActionCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    gradient: List<Color>,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        modifier = modifier
            .aspectRatio(0.86f)
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(gradient))
                .padding(12.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color.White.copy(alpha = 0.25f),
                    modifier = Modifier.size(48.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(icon, contentDescription = title, tint = Color.White, modifier = Modifier.size(26.dp))
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color.White,
                        maxLines = 1
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.9f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun MiniFeatureBadge(icon: ImageVector, label: String, color: Color) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Surface(
            shape = CircleShape,
            color = color.copy(alpha = 0.16f),
            modifier = Modifier.size(40.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(20.dp))
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}
