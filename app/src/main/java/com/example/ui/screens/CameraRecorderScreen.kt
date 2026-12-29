package com.example.ui.screens

import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import com.example.R
import com.example.camera.CameraUiState
import com.example.camera.RecordedMediaItem
import com.example.camera.RecordingSaveLocation
import com.example.camera.RecordingState
import com.example.camera.VideoFpsOption
import com.example.camera.VideoQualityLevel
import com.example.camera.VideoResolutionOption
import com.example.data.formatBytes
import com.example.data.formatDuration
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraRecorderScreen(
    uiState: CameraUiState,
    recordings: List<RecordedMediaItem>,
    onClose: () -> Unit,
    onRequestPermissions: () -> Unit,
    onAttachPreview: (androidx.lifecycle.LifecycleOwner, PreviewView) -> Unit,
    onPreviewStopped: () -> Unit,
    onStartRecording: () -> Unit,
    onPauseOrResume: () -> Unit,
    onStopRecording: () -> Unit,
    onCapturePhoto: () -> Unit,
    onSwitchCamera: () -> Unit,
    onToggleTorch: () -> Unit,
    onToggleMic: () -> Unit,
    onSetZoom: (Float) -> Unit,
    onSetResolution: (VideoResolutionOption) -> Unit,
    onSetFps: (VideoFpsOption) -> Unit,
    onSetQualityLevel: (VideoQualityLevel) -> Unit,
    onSetSaveLocation: (RecordingSaveLocation) -> Unit,
    onShowRecordings: (Boolean) -> Unit,
    onRefreshRecordings: () -> Unit,
    onPlayRecording: (RecordedMediaItem) -> Unit,
    onShareRecording: (RecordedMediaItem) -> Unit,
    onToggleFavorite: (RecordedMediaItem) -> Unit,
    onRenameRecording: (RecordedMediaItem, String) -> Unit,
    onDeleteRecording: (RecordedMediaItem) -> Unit,
    onClearMessages: () -> Unit
) {
    if (uiState.isShowingRecordings) {
        CameraRecordingsView(
            recordings = recordings,
            onBack = { onShowRecordings(false) },
            onRefresh = onRefreshRecordings,
            onPlay = onPlayRecording,
            onShare = onShareRecording,
            onToggleFavorite = onToggleFavorite,
            onRename = onRenameRecording,
            onDelete = onDeleteRecording
        )
        return
    }

    BackHandler { onClose() }

    var showSettingsSheet by remember { mutableStateOf(false) }

    // Auto-dismiss transient notices after 4 seconds
    LaunchedEffect(uiState.noticeMessage, uiState.errorMessage) {
        if (uiState.noticeMessage != null || uiState.errorMessage != null) {
            delay(4000)
            onClearMessages()
        }
    }

    if (!uiState.hasCameraPermission) {
        CameraPermissionRationaleView(
            onBack = onClose,
            onGrantClick = onRequestPermissions
        )
        return
    }

    val lifecycleOwner = LocalLifecycleOwner.current

    // Properly create PreviewView inside AndroidView factory to stay safe with Compose LocalContext
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        CameraPreviewHost(
            lifecycleOwner = lifecycleOwner,
            onAttach = onAttachPreview,
            onStop = onPreviewStopped,
            modifier = Modifier.fillMaxSize()
        )

        // Subtle top/bottom gradient scrims for crisp readability
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(140.dp)
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent)
                    )
                )
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))
                    )
                )
        )

        // Top Bar
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 8.dp, vertical = 6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.testTag("camera_back_btn")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.action_back),
                        tint = Color.White
                    )
                }

                // Recording Timer / Mode Pill
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    if (uiState.recordingState != RecordingState.IDLE) {
                        val pulse = rememberInfiniteTransition(label = "rec_pulse")
                        val dotAlpha by pulse.animateFloat(
                            initialValue = 1f,
                            targetValue = 0.25f,
                            animationSpec = infiniteRepeatable(
                                animation = tween(650),
                                repeatMode = RepeatMode.Reverse
                            ),
                            label = "rec_alpha"
                        )
                        val isPaused = uiState.recordingState == RecordingState.PAUSED
                        Surface(
                            color = if (isPaused) Color(0xCC9A6700) else Color(0xCCE53935),
                            shape = RoundedCornerShape(24.dp),
                            modifier = Modifier.testTag("camera_recording_timer_pill")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .alpha(if (isPaused) 1f else dotAlpha)
                                        .clip(CircleShape)
                                        .background(Color.White)
                                )
                                Text(
                                    text = buildString {
                                        append(if (isPaused) "PAUSED " else "REC ")
                                        append(formatDuration(uiState.elapsedMs))
                                        if (uiState.recordedBytes > 0L) {
                                            append(" · ")
                                            append(formatBytes(uiState.recordedBytes))
                                        }
                                    },
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                    color = Color.White
                                )
                            }
                        }
                    } else {
                        Surface(
                            color = Color.Black.copy(alpha = 0.55f),
                            shape = RoundedCornerShape(20.dp),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f)),
                            modifier = Modifier
                                .clickable { showSettingsSheet = true }
                                .testTag("camera_resolution_pill")
                        ) {
                            Text(
                                text = "${uiState.selectedResolution.shortLabel} · ${uiState.selectedFps.fps}fps",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                            )
                        }
                    }
                }

                IconButton(
                    onClick = onToggleTorch,
                    enabled = uiState.hasFlashUnit,
                    modifier = Modifier.testTag("camera_torch_btn")
                ) {
                    Icon(
                        imageVector = if (uiState.torchEnabled) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff,
                        contentDescription = "Flashlight",
                        tint = when {
                            !uiState.hasFlashUnit -> Color.White.copy(alpha = 0.35f)
                            uiState.torchEnabled -> Color(0xFFFFD54F)
                            else -> Color.White
                        }
                    )
                }

                IconButton(
                    onClick = onToggleMic,
                    modifier = Modifier.testTag("camera_mic_btn")
                ) {
                    Icon(
                        imageVector = if (uiState.micEnabled && uiState.hasAudioPermission) Icons.Rounded.Mic else Icons.Rounded.MicOff,
                        contentDescription = "Microphone",
                        tint = if (uiState.micEnabled && uiState.hasAudioPermission) Color.White else Color(0xFFFF6E6E)
                    )
                }

                IconButton(
                    onClick = { showSettingsSheet = true },
                    modifier = Modifier.testTag("camera_settings_btn")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = "Camera settings",
                        tint = Color.White
                    )
                }
            }

            // Live Notice / Error Banner
            val bannerMsg = uiState.errorMessage ?: uiState.noticeMessage
            if (bannerMsg != null) {
                Surface(
                    color = if (uiState.errorMessage != null) Color(0xE6B71C1C) else Color(0xD91E293B),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .clickable { onClearMessages() }
                ) {
                    Text(
                        text = bannerMsg,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }
        }

        // Bottom Controls
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 16.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Zoom Control Slider + quick ratio chips
            if (uiState.maxZoomRatio > 1.05f) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = String.format("%.1fx", uiState.zoomRatio),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = Color.White,
                        modifier = Modifier.width(42.dp)
                    )
                    Slider(
                        value = uiState.zoomRatio,
                        onValueChange = onSetZoom,
                        valueRange = uiState.minZoomRatio..uiState.maxZoomRatio,
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = Color(0xFF00D4FF),
                            inactiveTrackColor = Color.White.copy(alpha = 0.3f)
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("camera_zoom_slider")
                    )
                    Surface(
                        onClick = {
                            val next = when {
                                uiState.zoomRatio < 1.8f && uiState.maxZoomRatio >= 2f -> 2f
                                uiState.zoomRatio < uiState.maxZoomRatio * 0.9f && uiState.maxZoomRatio >= 3f -> 3f
                                else -> 1f
                            }
                            onSetZoom(next)
                        },
                        shape = RoundedCornerShape(14.dp),
                        color = Color.Black.copy(alpha = 0.55f),
                        modifier = Modifier.testTag("camera_zoom_quick_btn")
                    ) {
                        Text(
                            text = if (uiState.zoomRatio >= 1.9f) "1x" else "2x",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
            }

            // Main Shutter Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Left: Recordings Gallery OR Pause/Resume while recording
                if (uiState.recordingState == RecordingState.RECORDING || uiState.recordingState == RecordingState.PAUSED) {
                    Surface(
                        onClick = onPauseOrResume,
                        shape = CircleShape,
                        color = Color.White.copy(alpha = 0.22f),
                        border = BorderStroke(1.5.dp, Color.White),
                        modifier = Modifier
                            .size(56.dp)
                            .testTag("camera_pause_resume_btn")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (uiState.recordingState == RecordingState.PAUSED) {
                                    Icons.Rounded.PlayArrow
                                } else {
                                    Icons.Rounded.Pause
                                },
                                contentDescription = if (uiState.recordingState == RecordingState.PAUSED) {
                                    "Resume Recording"
                                } else {
                                    "Pause Recording"
                                },
                                tint = Color.White,
                                modifier = Modifier.size(30.dp)
                            )
                        }
                    }
                } else {
                    Surface(
                        onClick = { onShowRecordings(true) },
                        shape = RoundedCornerShape(14.dp),
                        color = Color.White.copy(alpha = 0.16f),
                        border = BorderStroke(1.5.dp, Color.White.copy(alpha = 0.7f)),
                        modifier = Modifier
                            .size(56.dp)
                            .testTag("camera_recordings_btn")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            val latestThumb = recordings.firstOrNull()?.uri
                            if (latestThumb != null) {
                                AsyncImage(
                                    model = latestThumb,
                                    contentDescription = stringResource(R.string.camera_recordings_title),
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.VideoLibrary,
                                    contentDescription = stringResource(R.string.camera_recordings_title),
                                    tint = Color.White,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                        }
                    }
                }

                // Center: Main Record / Stop Shutter Button
                val isRecActive = uiState.recordingState != RecordingState.IDLE
                Surface(
                    onClick = {
                        if (isRecActive) onStopRecording() else onStartRecording()
                    },
                    shape = CircleShape,
                    color = Color.Transparent,
                    border = BorderStroke(4.dp, Color.White),
                    modifier = Modifier
                        .size(82.dp)
                        .testTag("camera_record_stop_btn")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Box(
                            modifier = Modifier
                                .size(if (isRecActive) 32.dp else 64.dp)
                                .clip(if (isRecActive) RoundedCornerShape(8.dp) else CircleShape)
                                .background(Color(0xFFE53935))
                        )
                    }
                }

                // Right: Photo Capture + Switch Camera
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (uiState.photoCaptureAvailable) {
                        Surface(
                            onClick = onCapturePhoto,
                            shape = CircleShape,
                            color = Color.White.copy(alpha = 0.2f),
                            border = BorderStroke(1.5.dp, Color.White.copy(alpha = 0.85f)),
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("camera_photo_capture_btn")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.CameraAlt,
                                    contentDescription = "Capture photo",
                                    tint = Color.White,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
                    Surface(
                        onClick = onSwitchCamera,
                        enabled = uiState.recordingState == RecordingState.IDLE,
                        shape = CircleShape,
                        color = Color.White.copy(alpha = if (uiState.recordingState == RecordingState.IDLE) 0.22f else 0.08f),
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("camera_switch_btn")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Cameraswitch,
                                contentDescription = "Switch camera",
                                tint = Color.White.copy(alpha = if (uiState.recordingState == RecordingState.IDLE) 1f else 0.35f),
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = uiState.saveLocation.label,
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.72f)
            )
        }
    }

    if (showSettingsSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showSettingsSheet = false },
            sheetState = sheetState
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "Video Recording Settings",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                )

                Text("Resolution (device-supported)", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    uiState.supportedResolutions.forEach { res ->
                        FilterChip(
                            selected = uiState.selectedResolution == res,
                            onClick = { onSetResolution(res) },
                            label = { Text(res.shortLabel) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer
                            )
                        )
                    }
                }

                Text("Frame Rate (hardware dependent)", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    VideoFpsOption.entries.forEach { fps ->
                        FilterChip(
                            selected = uiState.selectedFps == fps,
                            onClick = { onSetFps(fps) },
                            label = { Text(fps.label) }
                        )
                    }
                }

                Text("Video Quality", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    VideoQualityLevel.entries.forEach { q ->
                        FilterChip(
                            selected = uiState.selectedQualityLevel == q,
                            onClick = { onSetQualityLevel(q) },
                            label = { Text(q.label) }
                        )
                    }
                }

                Text("Storage Location", style = MaterialTheme.typography.labelLarge)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    RecordingSaveLocation.entries.forEach { loc ->
                        FilterChip(
                            selected = uiState.saveLocation == loc,
                            onClick = { onSetSaveLocation(loc) },
                            label = { Text(loc.label) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                HorizontalDivider()

                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = stringResource(R.string.camera_bg_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun CameraPreviewHost(
    lifecycleOwner: androidx.lifecycle.LifecycleOwner,
    onAttach: (androidx.lifecycle.LifecycleOwner, PreviewView) -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    var createdView by remember { mutableStateOf<PreviewView?>(null) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    createdView?.let { onAttach(lifecycleOwner, it) }
                }
                Lifecycle.Event.ON_STOP -> {
                    onStop()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            onStop()
        }
    }

    AndroidView(
        factory = { ctx ->
            PreviewView(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                scaleType = PreviewView.ScaleType.FILL_CENTER
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                createdView = this
                onAttach(lifecycleOwner, this)
            }
        },
        modifier = modifier
    )
}

@Composable
private fun CameraPermissionRationaleView(
    onBack: () -> Unit,
    onGrantClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0F1A))
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(24.dp)
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier
                .align(Alignment.TopStart)
                .testTag("camera_perm_back_btn")
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = stringResource(R.string.action_back),
                tint = Color.White
            )
        }

        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(88.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF00D4FF).copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Videocam,
                    contentDescription = null,
                    tint = Color(0xFF00D4FF),
                    modifier = Modifier.size(44.dp)
                )
            }
            Spacer(modifier = Modifier.height(22.dp))
            Text(
                text = stringResource(R.string.camera_perm_title),
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = Color.White,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.camera_perm_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.8f),
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(16.dp))
            Surface(
                color = Color.White.copy(alpha = 0.08f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.camera_bg_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.72f),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(14.dp)
                )
            }
            Spacer(modifier = Modifier.height(24.dp))
            Button(
                onClick = onGrantClick,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("camera_grant_perm_btn")
            ) {
                Text(stringResource(R.string.camera_grant_perm))
            }
        }
    }
}
