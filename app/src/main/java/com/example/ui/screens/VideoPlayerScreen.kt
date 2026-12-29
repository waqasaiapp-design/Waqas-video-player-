package com.example.ui.screens

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.BrightnessHigh
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.VideoSettings
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.example.R
import com.example.data.AppSettings
import com.example.data.AspectRatioMode
import com.example.data.PlaybackEngine
import com.example.data.PlayerUiState
import com.example.data.SubtitleStyleConfig
import com.example.data.formatDuration
import com.example.player.PlaybackController
import com.example.player.VolumeBoostEngine
import kotlinx.coroutines.delay
import org.videolan.libvlc.util.VLCVideoLayout
import kotlin.math.abs

private enum class GestureHudType {
    BRIGHTNESS,
    VOLUME,
    SEEK,
    REWIND,
    FORWARD
}

@OptIn(UnstableApi::class)
@Composable
fun VideoPlayerScreen(
    activity: Activity?,
    controller: PlaybackController,
    playerState: PlayerUiState,
    settings: AppSettings,
    isInPipMode: Boolean,
    onClose: () -> Unit,
    onEnterPip: () -> Unit,
    onMinimizeFloating: () -> Unit,
    onBackgroundAudio: () -> Unit,
    onPickSubtitleFile: () -> Unit,
    onUpdateSubtitleStyle: (SubtitleStyleConfig) -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val maxVolume = remember { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }

    var controlsVisible by remember { mutableStateOf(true) }
    var isLocked by remember { mutableStateOf(false) }
    var isLandscape by remember { mutableStateOf(false) }

    // Gestures HUD state
    var hudType by remember { mutableStateOf<GestureHudType?>(null) }
    var hudFraction by remember { mutableFloatStateOf(0.5f) }
    var hudText by remember { mutableStateOf("") }
    var gestureBrightness by remember {
        val current = activity?.window?.attributes?.screenBrightness ?: -1f
        mutableFloatStateOf(if (current in 0f..1f) current else 0.5f)
    }
    var seekPreviewPos by remember { mutableLongStateOf(0L) }
    var isSeekingByGesture by remember { mutableStateOf(false) }
    var seekAccumulatedPx by remember { mutableFloatStateOf(0f) }

    // Dialog states
    var showSpeedDialog by remember { mutableStateOf(false) }
    var showAspectDialog by remember { mutableStateOf(false) }
    var showAudioDialog by remember { mutableStateOf(false) }
    var showVideoTrackDialog by remember { mutableStateOf(false) }
    var showSubtitleDialog by remember { mutableStateOf(false) }
    var showQueueDialog by remember { mutableStateOf(false) }
    var showSleepDialog by remember { mutableStateOf(false) }
    var showDiagnosticsDialog by remember { mutableStateOf(false) }
    var showVolumeBoostDialog by remember { mutableStateOf(false) }
    @Suppress("DEPRECATION")
    val clipboardManager = LocalClipboardManager.current

    BackHandler {
        if (isLocked) {
            controlsVisible = true
        } else {
            onClose()
        }
    }

    // Immersive full screen
    DisposableEffect(Unit) {
        val window = activity?.window
        val insetsController = window?.let { WindowCompat.getInsetsController(it, view) }
        insetsController?.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insetsController?.hide(WindowInsetsCompat.Type.systemBars())
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = false
            insetsController?.show(WindowInsetsCompat.Type.systemBars())
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            controller.attachVlcLayout(null)
            controller.attachExoPlayerView(null)
        }
    }

    // Auto-hide controls after 3.5 seconds while playing
    LaunchedEffect(
        controlsVisible,
        playerState.isPlaying,
        isLocked,
        hudType,
        showSpeedDialog,
        showAspectDialog,
        showAudioDialog,
        showVideoTrackDialog,
        showSubtitleDialog,
        showQueueDialog,
        showSleepDialog,
        showDiagnosticsDialog,
        showVolumeBoostDialog
    ) {
        if (controlsVisible && playerState.isPlaying && hudType == null &&
            !showSpeedDialog && !showAspectDialog && !showAudioDialog &&
            !showVideoTrackDialog && !showSubtitleDialog && !showQueueDialog &&
            !showSleepDialog && !showDiagnosticsDialog && !showVolumeBoostDialog
        ) {
            delay(3500L)
            controlsVisible = false
        }
    }

    // Auto-clear transient HUD badges
    LaunchedEffect(hudType) {
        if (hudType == GestureHudType.REWIND || hudType == GestureHudType.FORWARD) {
            delay(750L)
            hudType = null
        }
    }

    // Auto-clear notice toast
    LaunchedEffect(playerState.statusNotice) {
        if (playerState.statusNotice != null) {
            delay(3000L)
            controller.clearNotice()
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val heightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)

        // Video Render Surface (Media3 PlayerView or LibVLC VLCVideoLayout)
        if (playerState.activeEngine == PlaybackEngine.MEDIA3) {
            val exoPlayer = remember(playerState.activeEngine) { controller.getActiveExoPlayer() }
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        player = exoPlayer
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        controller.attachExoPlayerView(this)
                    }
                },
                update = { pv ->
                    pv.player = exoPlayer
                    controller.attachExoPlayerView(pv)
                    pv.resizeMode = when (playerState.aspectRatio) {
                        AspectRatioMode.FIT, AspectRatioMode.ORIGINAL -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                        AspectRatioMode.FILL, AspectRatioMode.RATIO_16_9, AspectRatioMode.RATIO_4_3 ->
                            AspectRatioFrameLayout.RESIZE_MODE_FILL
                        AspectRatioMode.ZOOM_CROP -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    }
                },
                onRelease = {
                    controller.attachExoPlayerView(null)
                },
                modifier = Modifier.fillMaxSize()
            )
        } else {
            AndroidView(
                factory = { ctx ->
                    VLCVideoLayout(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        controller.attachVlcLayout(this)
                    }
                },
                update = { layout ->
                    controller.attachVlcLayout(layout)
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        // Subtitle Overlay (for parsed SRT / ASS / SSA / VTT external subtitles with live styling)
        val activeSub = playerState.activeSubtitleText
        if (playerState.subtitlesEnabled && !activeSub.isNullOrBlank() && !isInPipMode) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .padding(
                        start = 24.dp,
                        end = 24.dp,
                        bottom = settings.subtitleStyle.bottomPaddingDp.dp
                    ),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    color = Color.Black.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = activeSub,
                        color = Color(settings.subtitleStyle.colorHex),
                        fontSize = settings.subtitleStyle.sizeSp.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodyLarge.copy(
                            shadow = Shadow(color = Color.Black, blurRadius = 6f)
                        ),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
            }
        }

        // Gesture Interceptor Layer (disabled when in PiP mode)
        if (!isInPipMode) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(isLocked, settings.gesturesEnabled, playerState.durationMs) {
                        detectTapGestures(
                            onTap = { controlsVisible = !controlsVisible },
                            onDoubleTap = { offset ->
                                if (isLocked || !settings.gesturesEnabled) return@detectTapGestures
                                when {
                                    offset.x < widthPx * 0.33f -> {
                                        controller.seekBy(-10_000L)
                                        hudType = GestureHudType.REWIND
                                        hudText = "-10s"
                                    }
                                    offset.x > widthPx * 0.67f -> {
                                        controller.seekBy(10_000L)
                                        hudType = GestureHudType.FORWARD
                                        hudText = "+10s"
                                    }
                                    else -> {
                                        controller.togglePlayPause()
                                        controlsVisible = true
                                    }
                                }
                            }
                        )
                    }
                    .pointerInput(isLocked, settings.gesturesEnabled, playerState.positionMs, playerState.durationMs) {
                        if (isLocked || !settings.gesturesEnabled) return@pointerInput
                        detectDragGestures(
                            onDragStart = {
                                seekAccumulatedPx = 0f
                                seekPreviewPos = playerState.positionMs
                                isSeekingByGesture = false
                            },
                            onDragEnd = {
                                if (isSeekingByGesture) {
                                    controller.seekTo(seekPreviewPos)
                                }
                                isSeekingByGesture = false
                                hudType = null
                            },
                            onDragCancel = {
                                isSeekingByGesture = false
                                hudType = null
                            },
                            onDrag = { change, dragAmount ->
                                val dx = dragAmount.x
                                val dy = dragAmount.y
                                val startX = change.position.x
                                change.consume()

                                if (!isSeekingByGesture && abs(dx) > abs(dy) * 1.4f && abs(dx) > 6f) {
                                    isSeekingByGesture = true
                                }

                                if (isSeekingByGesture) {
                                    seekAccumulatedPx += dx
                                    val deltaMs = ((seekAccumulatedPx / widthPx) * 120_000f).toLong()
                                    val dur = playerState.durationMs.coerceAtLeast(1L)
                                    seekPreviewPos = (playerState.positionMs + deltaMs).coerceIn(0L, dur)
                                    hudType = GestureHudType.SEEK
                                    hudFraction = seekPreviewPos.toFloat() / dur.toFloat()
                                    val sign = if (deltaMs >= 0) "+" else ""
                                    hudText = "${formatDuration(seekPreviewPos)} (${sign}${deltaMs / 1000}s)"
                                } else if (abs(dy) > abs(dx)) {
                                    val step = -dy / (heightPx * 0.7f)
                                    if (startX < widthPx * 0.5f) {
                                        // Brightness (left vertical swipe)
                                        val next = (gestureBrightness + step).coerceIn(0.02f, 1.0f)
                                        gestureBrightness = next
                                        activity?.window?.let { win ->
                                            val attrs = win.attributes
                                            attrs.screenBrightness = next
                                            win.attributes = attrs
                                        }
                                        hudType = GestureHudType.BRIGHTNESS
                                        hudFraction = next
                                        hudText = "${(next * 100).toInt()}%"
                                    } else {
                                        // Volume & optional MX-style Volume Boost (right vertical swipe)
                                        val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                                        val curBoost = playerState.volumeBoostPercent
                                        val boostGestureOn = settings.volumeBoostGestureEnabled
                                        if (boostGestureOn && ((step > 0f && curVol >= maxVolume) || (step < 0f && curBoost > 100))) {
                                            val boostStep = (step * 140f).toInt()
                                            if (boostStep != 0) {
                                                val nextBoost = (curBoost + boostStep).coerceIn(100, 200)
                                                controller.setVolumeBoostPercent(nextBoost, persist = false)
                                                hudType = GestureHudType.VOLUME
                                                hudFraction = (nextBoost / 200f).coerceIn(0f, 1f)
                                                hudText = if (nextBoost > 100) "Boost $nextBoost%" else "100%"
                                            }
                                        } else {
                                            val deltaVol = (step * maxVolume * 1.6f)
                                            val newVol = (curVol + if (deltaVol > 0.25f) 1 else if (deltaVol < -0.25f) -1 else 0)
                                                .coerceIn(0, maxVolume)
                                            if (newVol != curVol) {
                                                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, newVol, 0)
                                            }
                                            hudType = GestureHudType.VOLUME
                                            hudFraction = newVol.toFloat() / maxVolume.toFloat()
                                            hudText = "${(hudFraction * 100).toInt()}%"
                                        }
                                    }
                                }
                            }
                        )
                    }
            )
        }

        // Buffering indicator
        if (playerState.isBuffering && playerState.errorMessage == null && !isInPipMode) {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        // Gesture HUD overlay
        if (hudType != null && !isInPipMode) {
            Surface(
                color = Color.Black.copy(alpha = 0.78f),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.align(Alignment.Center)
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = when (hudType) {
                            GestureHudType.BRIGHTNESS -> Icons.Rounded.BrightnessHigh
                            GestureHudType.VOLUME -> Icons.AutoMirrored.Rounded.VolumeUp
                            GestureHudType.REWIND -> Icons.Rounded.FastRewind
                            GestureHudType.FORWARD -> Icons.Rounded.FastForward
                            else -> Icons.Rounded.SwapHoriz
                        },
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(34.dp)
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = hudText,
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White
                    )
                    if (hudType == GestureHudType.BRIGHTNESS || hudType == GestureHudType.VOLUME || hudType == GestureHudType.SEEK) {
                        Spacer(modifier = Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = { hudFraction.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .width(120.dp)
                                .height(4.dp)
                                .clip(RoundedCornerShape(4.dp)),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = Color.White.copy(alpha = 0.25f)
                        )
                    }
                }
            }
        }

        // Status notice banner (e.g. engine switch fallback)
        if (playerState.statusNotice != null && !isInPipMode) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.92f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(top = 64.dp, start = 16.dp, end = 16.dp)
            ) {
                Text(
                    text = playerState.statusNotice,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                )
            }
        }

        // Safe Playback Error Overlay with real diagnostic info & engine/SW fallback controls
        if (playerState.errorMessage != null && !isInPipMode) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.88f)),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.padding(20.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(42.dp)
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = stringResource(R.string.player_error_title),
                            style = MaterialTheme.typography.titleLarge,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 200.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                                .verticalScroll(rememberScrollState())
                                .padding(10.dp)
                        ) {
                            Text(
                                text = playerState.errorMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Start
                            )
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Button(
                                onClick = { controller.switchEngine(PlaybackEngine.LIBVLC, forceSoftware = true) },
                                modifier = Modifier.testTag("player_error_vlc_sw_btn")
                            ) {
                                Text("LibVLC (SW)", maxLines = 1, softWrap = false)
                            }
                            if (playerState.activeEngine == PlaybackEngine.LIBVLC) {
                                OutlinedButton(onClick = { controller.switchEngine(PlaybackEngine.MEDIA3) }) {
                                    Text("Use Media3", maxLines = 1, softWrap = false)
                                }
                            } else {
                                OutlinedButton(onClick = { controller.switchEngine(PlaybackEngine.LIBVLC, forceSoftware = false) }) {
                                    Text("LibVLC (HW)", maxLines = 1, softWrap = false)
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedButton(onClick = { controller.retryCurrent() }) {
                                Text(stringResource(R.string.action_retry), maxLines = 1, softWrap = false)
                            }
                            OutlinedButton(
                                onClick = { showDiagnosticsDialog = true },
                                modifier = Modifier.testTag("player_error_logs_btn")
                            ) {
                                Icon(Icons.Rounded.BugReport, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Logs", maxLines = 1, softWrap = false)
                            }
                            TextButton(onClick = onClose) {
                                Text(stringResource(R.string.action_back), maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }
        }

        // Full Player Overlay Controls (hidden in PiP)
        AnimatedVisibility(
            visible = controlsVisible && playerState.errorMessage == null && !isInPipMode,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (isLocked) {
                    // Only show unlock button when locked
                    IconButton(
                        onClick = { isLocked = false },
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .windowInsetsPadding(WindowInsets.safeDrawing)
                            .padding(start = 16.dp)
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.68f))
                            .testTag("player_unlock_btn")
                    ) {
                        Icon(
                            Icons.Rounded.Lock,
                            contentDescription = stringResource(R.string.player_unlock),
                            tint = MaterialTheme.colorScheme.tertiary
                        )
                    }
                } else {
                    // Top Bar Gradient
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Black.copy(alpha = 0.85f), Color.Transparent)
                                )
                            )
                            .windowInsetsPadding(WindowInsets.safeDrawing)
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                            .align(Alignment.TopCenter),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onClose, modifier = Modifier.testTag("player_back_btn")) {
                            Icon(
                                Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = stringResource(R.string.action_back),
                                tint = Color.White
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = playerState.currentItem?.title ?: "",
                                style = MaterialTheme.typography.titleMedium,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = buildString {
                                    append(if (playerState.activeEngine == PlaybackEngine.LIBVLC) "LibVLC" else "Media3")
                                    if (playerState.activeDecoderLabel.isNotBlank()) {
                                        append(" (${playerState.activeDecoderLabel})")
                                    }
                                    if (!playerState.detectedContainerInfo.isNullOrBlank()) {
                                        append(" · ${playerState.detectedContainerInfo}")
                                    }
                                    if (playerState.videoWidth > 0 && playerState.videoHeight > 0) {
                                        append(" · ${playerState.videoWidth}×${playerState.videoHeight}")
                                    }
                                    if (playerState.playbackSpeed != 1.0f) {
                                        append(" · ${playerState.playbackSpeed}x")
                                    }
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        // Video Track switcher (only visible when container holds multiple video tracks)
                        if (playerState.videoTracks.size > 1) {
                            IconButton(
                                onClick = { showVideoTrackDialog = true },
                                modifier = Modifier.testTag("player_video_tracks_btn")
                            ) {
                                Icon(
                                    Icons.Rounded.Layers,
                                    contentDescription = "Switch video track",
                                    tint = MaterialTheme.colorScheme.tertiary
                                )
                            }
                        }
                        // Quick engine toggle chip
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color.White.copy(alpha = 0.16f),
                            modifier = Modifier
                                .clickable {
                                    val next = if (playerState.activeEngine == PlaybackEngine.MEDIA3) {
                                        PlaybackEngine.LIBVLC
                                    } else PlaybackEngine.MEDIA3
                                    controller.switchEngine(next)
                                }
                                .padding(2.dp)
                                .testTag("player_engine_switch")
                        ) {
                            Text(
                                text = if (playerState.activeEngine == PlaybackEngine.LIBVLC) "VLC" else "M3",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                        IconButton(onClick = { showSubtitleDialog = true }, modifier = Modifier.testTag("player_subtitles_btn")) {
                            Icon(
                                Icons.Rounded.Subtitles,
                                contentDescription = stringResource(R.string.player_subtitles),
                                tint = if (playerState.subtitlesEnabled) MaterialTheme.colorScheme.primary else Color.White
                            )
                        }
                        IconButton(onClick = { showAudioDialog = true }, modifier = Modifier.testTag("player_audio_btn")) {
                            Icon(
                                Icons.Rounded.Audiotrack,
                                contentDescription = stringResource(R.string.player_audio_tracks),
                                tint = Color.White
                            )
                        }
                    }

                    // Honest dismissible banner for PLAYit-wrapped / multi-video-track containers
                    if (playerState.isProprietaryWrapperWarning) {
                        Surface(
                            color = Color(0xFF2B200B).copy(alpha = 0.94f),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .windowInsetsPadding(WindowInsets.safeDrawing)
                                .padding(top = 68.dp, start = 12.dp, end = 12.dp)
                                .fillMaxWidth()
                                .border(1.dp, Color(0xFFFFB74D).copy(alpha = 0.65f), RoundedCornerShape(12.dp))
                                .testTag("player_wrapper_warning_banner")
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.WarningAmber,
                                        contentDescription = null,
                                        tint = Color(0xFFFFB74D),
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = "This file may contain a PLAYit promo slide or secondary video track. If a promo image plays, try switching track or LibVLC.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(
                                        onClick = { controller.dismissWrapperWarning() },
                                        modifier = Modifier.testTag("player_wrapper_warning_dismiss")
                                    ) {
                                        Icon(
                                            Icons.Rounded.Close,
                                            contentDescription = "Dismiss warning",
                                            tint = Color.White.copy(alpha = 0.8f),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (playerState.videoTracks.size > 1) {
                                        OutlinedButton(
                                            onClick = { showVideoTrackDialog = true },
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                            modifier = Modifier.testTag("player_warning_switch_track_btn")
                                        ) {
                                            Text(
                                                "Switch Track (${playerState.videoTracks.size})",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = Color(0xFFFFB74D),
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }
                                    if (playerState.activeEngine == PlaybackEngine.MEDIA3) {
                                        OutlinedButton(
                                            onClick = { controller.switchEngine(PlaybackEngine.LIBVLC) },
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                            modifier = Modifier.testTag("player_warning_try_vlc_btn")
                                        ) {
                                            Text(
                                                "Try LibVLC",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Center Transport Controls
                    Row(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = { controller.seekBy(-10_000L) },
                            modifier = Modifier
                                .size(54.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.45f))
                        ) {
                            Icon(Icons.Rounded.Replay10, contentDescription = stringResource(R.string.action_rewind_10), tint = Color.White, modifier = Modifier.size(30.dp))
                        }
                        FilledIconButton(
                            onClick = { controller.togglePlayPause() },
                            modifier = Modifier
                                .size(70.dp)
                                .testTag("player_play_pause_btn"),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            )
                        ) {
                            Icon(
                                imageVector = if (playerState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = stringResource(if (playerState.isPlaying) R.string.action_pause else R.string.action_play),
                                modifier = Modifier.size(40.dp)
                            )
                        }
                        IconButton(
                            onClick = { controller.seekBy(10_000L) },
                            modifier = Modifier
                                .size(54.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.45f))
                        ) {
                            Icon(Icons.Rounded.Forward10, contentDescription = stringResource(R.string.action_forward_10), tint = Color.White, modifier = Modifier.size(30.dp))
                        }
                    }

                    // Bottom Control Bar
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.9f))
                                )
                            )
                            .windowInsetsPadding(WindowInsets.safeDrawing)
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                            .align(Alignment.BottomCenter)
                    ) {
                        val duration = playerState.durationMs.coerceAtLeast(1L)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = formatDuration(playerState.positionMs),
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White
                            )
                            Slider(
                                value = (playerState.positionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f),
                                onValueChange = { frac -> controller.seekTo((frac * duration).toLong()) },
                                colors = SliderDefaults.colors(
                                    thumbColor = MaterialTheme.colorScheme.primary,
                                    activeTrackColor = MaterialTheme.colorScheme.primary,
                                    inactiveTrackColor = Color.White.copy(alpha = 0.3f)
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 8.dp)
                                    .testTag("player_seekbar")
                            )
                            Text(
                                text = formatDuration(playerState.durationMs),
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = { isLocked = true }, modifier = Modifier.testTag("player_lock_btn")) {
                                Icon(Icons.Rounded.LockOpen, contentDescription = stringResource(R.string.player_lock), tint = Color.White)
                            }
                            IconButton(onClick = { controller.playPrevious() }) {
                                Icon(Icons.Rounded.SkipPrevious, contentDescription = stringResource(R.string.action_previous), tint = Color.White)
                            }
                            IconButton(onClick = { controller.playNext() }) {
                                Icon(Icons.Rounded.SkipNext, contentDescription = stringResource(R.string.action_next), tint = Color.White)
                            }
                            IconButton(onClick = { showSpeedDialog = true }, modifier = Modifier.testTag("player_speed_btn")) {
                                Icon(Icons.Rounded.Speed, contentDescription = stringResource(R.string.player_speed), tint = Color.White)
                            }
                            IconButton(onClick = { showAspectDialog = true }, modifier = Modifier.testTag("player_aspect_btn")) {
                                Icon(Icons.Rounded.AspectRatio, contentDescription = stringResource(R.string.player_aspect), tint = Color.White)
                            }
                            IconButton(onClick = {
                                isLandscape = !isLandscape
                                activity?.requestedOrientation = if (isLandscape) {
                                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                                } else {
                                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                                }
                            }) {
                                Icon(Icons.Rounded.ScreenRotation, contentDescription = stringResource(R.string.player_rotate), tint = Color.White)
                            }
                            IconButton(
                                onClick = { controller.captureScreenshot() },
                                enabled = !playerState.isCapturingScreenshot,
                                modifier = Modifier.testTag("player_screenshot_btn")
                            ) {
                                if (playerState.isCapturingScreenshot) {
                                    CircularProgressIndicator(
                                        color = MaterialTheme.colorScheme.primary,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(20.dp)
                                    )
                                } else {
                                    Icon(
                                        Icons.Rounded.PhotoCamera,
                                        contentDescription = "Take screenshot",
                                        tint = Color.White
                                    )
                                }
                            }
                            IconButton(onClick = onEnterPip, modifier = Modifier.testTag("player_pip_btn")) {
                                Icon(Icons.Rounded.PictureInPictureAlt, contentDescription = stringResource(R.string.player_pip), tint = Color.White)
                            }
                        }

                        // Secondary tools row (horizontally scrollable so Sleep never wraps vertically)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                onClick = { showVolumeBoostDialog = true },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.testTag("player_volume_boost_btn")
                            ) {
                                val boostActive = playerState.volumeBoostPercent > 100
                                val boostTint = when {
                                    playerState.isMuted -> Color(0xFFFF7043)
                                    playerState.volumeBoostPercent > 150 -> Color(0xFFFF5252)
                                    boostActive -> Color(0xFFFFB74D)
                                    else -> Color.White
                                }
                                Icon(
                                    imageVector = if (playerState.isMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                                    contentDescription = "Volume Booster",
                                    tint = boostTint,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = when {
                                        playerState.isMuted -> "Muted"
                                        boostActive -> "Boost ${playerState.volumeBoostPercent}%"
                                        else -> "Boost"
                                    },
                                    color = boostTint,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                            TextButton(
                                onClick = { controller.captureScreenshot() },
                                enabled = !playerState.isCapturingScreenshot,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.Rounded.PhotoCamera, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    "Shot",
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                            TextButton(
                                onClick = onMinimizeFloating,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.Rounded.VideoSettings, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    "Float",
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                            TextButton(
                                onClick = onBackgroundAudio,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.Rounded.Headphones, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    "BG Audio",
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                            TextButton(
                                onClick = { showQueueDialog = true },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    "Queue (${playerState.queue.size})",
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                            TextButton(
                                onClick = { showSleepDialog = true },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.Bedtime,
                                    contentDescription = null,
                                    tint = if (playerState.sleepTimerRemainingSec > 0) MaterialTheme.colorScheme.tertiary else Color.White,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    if (playerState.sleepTimerRemainingSec > 0) {
                                        "${playerState.sleepTimerRemainingSec / 60}m"
                                    } else "Sleep",
                                    color = if (playerState.sleepTimerRemainingSec > 0) MaterialTheme.colorScheme.tertiary else Color.White,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                            TextButton(
                                onClick = { showDiagnosticsDialog = true },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.testTag("player_logs_btn")
                            ) {
                                Icon(Icons.Rounded.BugReport, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    "Logs",
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Speed Dialog (0.25x to 4x)
    if (showSpeedDialog) {
        val speeds = listOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f, 4.0f)
        AlertDialog(
            onDismissRequest = { showSpeedDialog = false },
            title = { Text(stringResource(R.string.player_speed)) },
            text = {
                LazyColumn(modifier = Modifier.height(260.dp)) {
                    itemsIndexed(speeds) { _, spd ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    controller.setPlaybackSpeed(spd)
                                    showSpeedDialog = false
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = abs(playerState.playbackSpeed - spd) < 0.01f,
                                onClick = {
                                    controller.setPlaybackSpeed(spd)
                                    showSpeedDialog = false
                                }
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("${spd}x")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSpeedDialog = false }) { Text(stringResource(R.string.action_close)) }
            }
        )
    }

    // Aspect Ratio Dialog
    if (showAspectDialog) {
        AlertDialog(
            onDismissRequest = { showAspectDialog = false },
            title = { Text(stringResource(R.string.player_aspect)) },
            text = {
                Column {
                    AspectRatioMode.entries.forEach { mode ->
                        val label = when (mode) {
                            AspectRatioMode.FIT -> "Fit to Screen"
                            AspectRatioMode.FILL -> "Stretch / Fullscreen"
                            AspectRatioMode.ZOOM_CROP -> "Zoom & Crop"
                            AspectRatioMode.RATIO_16_9 -> "16:9"
                            AspectRatioMode.RATIO_4_3 -> "4:3"
                            AspectRatioMode.ORIGINAL -> "Original"
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    controller.setAspectRatio(mode)
                                    showAspectDialog = false
                                }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = playerState.aspectRatio == mode,
                                onClick = {
                                    controller.setAspectRatio(mode)
                                    showAspectDialog = false
                                }
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(label)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAspectDialog = false }) { Text(stringResource(R.string.action_close)) }
            }
        )
    }

    // Audio Tracks & Delay Sync Dialog
    if (showAudioDialog) {
        AlertDialog(
            onDismissRequest = { showAudioDialog = false },
            title = { Text(stringResource(R.string.player_audio_tracks)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (playerState.audioTracks.isEmpty()) {
                        Text(
                            "Default audio track active.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        playerState.audioTracks.forEach { track ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        controller.selectAudioTrack(track)
                                        showAudioDialog = false
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(selected = track.isSelected, onClick = {
                                    controller.selectAudioTrack(track)
                                    showAudioDialog = false
                                })
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(track.label, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                    HorizontalDivider()
                    Text(
                        "${stringResource(R.string.audio_delay)}: ${playerState.audioDelayMs} ms",
                        style = MaterialTheme.typography.labelLarge
                    )
                    if (playerState.activeEngine == PlaybackEngine.MEDIA3) {
                        Text(
                            stringResource(R.string.audio_delay_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(onClick = {
                            controller.switchEngine(PlaybackEngine.LIBVLC)
                            showAudioDialog = false
                        }) {
                            Text("Switch to LibVLC")
                        }
                    } else {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedButton(onClick = { controller.setAudioDelayMs(playerState.audioDelayMs - 250L) }) {
                                Text("-250ms")
                            }
                            OutlinedButton(onClick = { controller.setAudioDelayMs(0L) }) {
                                Text("Reset")
                            }
                            OutlinedButton(onClick = { controller.setAudioDelayMs(playerState.audioDelayMs + 250L) }) {
                                Text("+250ms")
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAudioDialog = false }) { Text(stringResource(R.string.action_close)) }
            }
        )
    }

    // Subtitles Dialog (embedded, external SRT/ASS/SSA, size, color, position, sync delay)
    if (showSubtitleDialog) {
        val style = settings.subtitleStyle
        AlertDialog(
            onDismissRequest = { showSubtitleDialog = false },
            title = { Text(stringResource(R.string.player_subtitles)) },
            text = {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.height(340.dp)) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Enable Subtitles", style = MaterialTheme.typography.titleSmall)
                            Switch(
                                checked = playerState.subtitlesEnabled,
                                onCheckedChange = { controller.toggleSubtitlesEnabled(it) }
                            )
                        }
                    }
                    item {
                        Button(
                            onClick = {
                                showSubtitleDialog = false
                                onPickSubtitleFile()
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.ClosedCaption, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.action_load_subtitle))
                        }
                        if (!playerState.externalSubtitleName.isNullOrBlank()) {
                            Text(
                                "Active: ${playerState.externalSubtitleName}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                        }
                    }
                    if (playerState.subtitleTracks.isNotEmpty()) {
                        item { HorizontalDivider() }
                        itemsIndexed(playerState.subtitleTracks) { _, track ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { controller.selectSubtitleTrack(track) }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(selected = track.isSelected, onClick = { controller.selectSubtitleTrack(track) })
                                Text(track.label, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                    item {
                        HorizontalDivider()
                        Text("${stringResource(R.string.sub_size)}: ${style.sizeSp.toInt()}sp", style = MaterialTheme.typography.labelLarge)
                        Slider(
                            value = style.sizeSp,
                            onValueChange = { onUpdateSubtitleStyle(style.copy(sizeSp = it)) },
                            valueRange = 12f..32f
                        )
                    }
                    item {
                        Text("${stringResource(R.string.sub_position)}: ${style.bottomPaddingDp.toInt()}dp", style = MaterialTheme.typography.labelLarge)
                        Slider(
                            value = style.bottomPaddingDp,
                            onValueChange = { onUpdateSubtitleStyle(style.copy(bottomPaddingDp = it)) },
                            valueRange = 20f..180f
                        )
                    }
                    item {
                        Text("${stringResource(R.string.sub_delay)}: ${style.delayMs} ms", style = MaterialTheme.typography.labelLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { onUpdateSubtitleStyle(style.copy(delayMs = style.delayMs - 500L)) }) {
                                Text("-0.5s")
                            }
                            OutlinedButton(onClick = { onUpdateSubtitleStyle(style.copy(delayMs = 0L)) }) {
                                Text("0s")
                            }
                            OutlinedButton(onClick = { onUpdateSubtitleStyle(style.copy(delayMs = style.delayMs + 500L)) }) {
                                Text("+0.5s")
                            }
                        }
                    }
                    item {
                        Text(stringResource(R.string.sub_color), style = MaterialTheme.typography.labelLarge)
                        Spacer(modifier = Modifier.height(6.dp))
                        val colors = listOf(0xFFFFFFFFL, 0xFFFFEB3BL, 0xFF00E5FFL, 0xFF80FF80L, 0xFFFF9E80L)
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            colors.forEach { hex ->
                                val selected = style.colorHex == hex
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(Color(hex))
                                        .border(
                                            width = if (selected) 3.dp else 1.dp,
                                            color = if (selected) MaterialTheme.colorScheme.primary else Color.Gray,
                                            shape = CircleShape
                                        )
                                        .clickable { onUpdateSubtitleStyle(style.copy(colorHex = hex)) }
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSubtitleDialog = false }) { Text(stringResource(R.string.action_close)) }
            }
        )
    }

    // Queue Dialog
    if (showQueueDialog) {
        AlertDialog(
            onDismissRequest = { showQueueDialog = false },
            title = { Text(stringResource(R.string.player_queue)) },
            text = {
                LazyColumn(modifier = Modifier.height(260.dp)) {
                    itemsIndexed(playerState.queue) { idx, qItem ->
                        val isCurrent = idx == playerState.currentIndex
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    controller.playQueueIndex(idx)
                                    showQueueDialog = false
                                }
                                .padding(horizontal = 6.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${idx + 1}.",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.width(24.dp)
                            )
                            Text(
                                text = qItem.title,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = { controller.removeFromQueue(idx) }) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove", modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showQueueDialog = false }) { Text(stringResource(R.string.action_close)) }
            }
        )
    }

    // Video Tracks Selection Dialog (multi-video-track containers / promo-slide bypass)
    if (showVideoTrackDialog) {
        AlertDialog(
            onDismissRequest = { showVideoTrackDialog = false },
            title = { Text("Video Tracks") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (playerState.videoTracks.isEmpty()) {
                        Text(
                            "Single default video track detected.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            "If this file starts with a promo slide, select the other video stream below.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        playerState.videoTracks.forEach { track ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        controller.selectVideoTrack(track)
                                        showVideoTrackDialog = false
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = track.isSelected,
                                    onClick = {
                                        controller.selectVideoTrack(track)
                                        showVideoTrackDialog = false
                                    }
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(track.label, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showVideoTrackDialog = false }) { Text(stringResource(R.string.action_close)) }
            }
        )
    }

    // Sleep Timer Dialog
    if (showSleepDialog) {
        AlertDialog(
            onDismissRequest = { showSleepDialog = false },
            title = { Text(stringResource(R.string.player_sleep_timer)) },
            text = {
                Column {
                    listOf(0, 15, 30, 45, 60).forEach { min ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    controller.setSleepTimerMinutes(min)
                                    showSleepDialog = false
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(if (min == 0) stringResource(R.string.sleep_off) else "$min min")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSleepDialog = false }) { Text(stringResource(R.string.action_close)) }
            }
        )
    }

    // Playback Diagnostics Dialog (codec, container, profile, URI, fallback & error logs)
    if (showDiagnosticsDialog) {
        val logText = playerState.diagnosticLog.ifBlank { "No diagnostic entries recorded yet for this item." }
        AlertDialog(
            onDismissRequest = { showDiagnosticsDialog = false },
            title = { Text("Playback Diagnostics") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = buildString {
                            append("Engine: ${if (playerState.activeEngine == PlaybackEngine.LIBVLC) "LibVLC" else "Media3"}")
                            if (playerState.activeDecoderLabel.isNotBlank()) {
                                append(" (${playerState.activeDecoderLabel})")
                            }
                            if (!playerState.detectedContainerInfo.isNullOrBlank()) {
                                append(" | ${playerState.detectedContainerInfo}")
                            }
                            if (playerState.videoWidth > 0 && playerState.videoHeight > 0) {
                                append(" | ${playerState.videoWidth}×${playerState.videoHeight}")
                            }
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp, max = 300.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                            .verticalScroll(rememberScrollState())
                            .padding(10.dp)
                    ) {
                        Text(
                            text = logText,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        clipboardManager.setText(AnnotatedString(logText))
                    }
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Copy Logs")
                }
            },
            confirmButton = {
                TextButton(onClick = { showDiagnosticsDialog = false }) { Text(stringResource(R.string.action_close)) }
            }
        )
    }

    // MX Player-Style Volume Booster Dialog (100% - 200% real amplification + anti-clipping limiter)
    if (showVolumeBoostDialog) {
        val boost = playerState.volumeBoostPercent
        val muted = playerState.isMuted
        val dbLabel = VolumeBoostEngine.computeGainDbLabel(boost, playerState.audioLimiterActive)
        val engineLabel = if (playerState.activeEngine == PlaybackEngine.LIBVLC) {
            "LibVLC Native Pre-Amp"
        } else {
            if (playerState.audioLimiterActive) "Media3 LoudnessEnhancer + Limiter" else "Media3 LoudnessEnhancer (Soft-Cap)"
        }
        val levelColor = when {
            muted -> Color(0xFFFF7043)
            boost > 150 -> Color(0xFFFF5252)
            boost > 100 -> Color(0xFFFFB74D)
            else -> MaterialTheme.colorScheme.primary
        }

        AlertDialog(
            onDismissRequest = { showVolumeBoostDialog = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        imageVector = if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                        contentDescription = null,
                        tint = levelColor
                    )
                    Text("Volume Booster")
                }
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = if (muted) "MUTED" else "$boost%",
                        style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Bold),
                        color = levelColor,
                        modifier = Modifier.testTag("volume_boost_percent_text")
                    )
                    Text(
                        text = "$engineLabel · $dbLabel",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )

                    // Smooth slider with +/- buttons
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = { controller.adjustVolumeBoostBy(-VolumeBoostEngine.STEP_PERCENT) },
                            enabled = boost > VolumeBoostEngine.MIN_BOOST_PERCENT,
                            modifier = Modifier.testTag("volume_boost_minus_btn")
                        ) {
                            Icon(Icons.Rounded.Remove, contentDescription = "Decrease volume boost")
                        }
                        Slider(
                            value = boost.toFloat(),
                            onValueChange = { controller.setVolumeBoostPercent(it.toInt(), persist = false) },
                            onValueChangeFinished = { controller.setVolumeBoostPercent(playerState.volumeBoostPercent, persist = true) },
                            valueRange = 100f..200f,
                            colors = SliderDefaults.colors(
                                thumbColor = levelColor,
                                activeTrackColor = levelColor
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("volume_boost_slider")
                        )
                        IconButton(
                            onClick = { controller.adjustVolumeBoostBy(VolumeBoostEngine.STEP_PERCENT) },
                            enabled = boost < VolumeBoostEngine.MAX_BOOST_PERCENT,
                            modifier = Modifier.testTag("volume_boost_plus_btn")
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = "Increase volume boost")
                        }
                    }

                    // Quick levels: 100%, 125%, 150%, 175%, 200%
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        VolumeBoostEngine.QUICK_LEVELS.forEach { level ->
                            FilterChip(
                                selected = !muted && boost == level,
                                onClick = { controller.setVolumeBoostPercent(level) },
                                label = { Text("$level%", maxLines = 1, softWrap = false) },
                                modifier = Modifier.testTag("volume_boost_chip_$level")
                            )
                        }
                    }

                    // Mute & Reset buttons
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { controller.toggleMute() },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("volume_boost_mute_btn")
                        ) {
                            Icon(
                                imageVector = if (muted) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(if (muted) "Unmute" else "Mute", maxLines = 1, softWrap = false)
                        }
                        OutlinedButton(
                            onClick = { controller.resetVolumeBoost() },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("volume_boost_reset_btn")
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Reset 100%", maxLines = 1, softWrap = false)
                        }
                    }

                    // Optional volume boost gesture toggle
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Swipe Boost Gesture", style = MaterialTheme.typography.labelLarge)
                            Text(
                                "Swipe up on right side above 100% volume to boost",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.volumeBoostGestureEnabled,
                            onCheckedChange = { controller.setVolumeBoostGestureEnabled(it) }
                        )
                    }

                    // Safety Warning Banner
                    if (boost > 100 && !muted) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = levelColor.copy(alpha = 0.14f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, levelColor.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.WarningAmber,
                                    contentDescription = null,
                                    tint = levelColor,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "High volume may damage your hearing or speakers. Audio limiting is active to minimize distortion and clipping.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showVolumeBoostDialog = false }) { Text(stringResource(R.string.action_close)) }
            }
        )
    }
}
