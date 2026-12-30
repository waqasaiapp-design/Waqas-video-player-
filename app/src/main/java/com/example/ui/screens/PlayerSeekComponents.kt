package com.example.ui.screens

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrightnessHigh
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.AppSettings
import com.example.data.formatDuration
import com.example.player.SeekGestureMath

/**
 * Floating MX Player-style seek preview card showing optional video frame thumbnail,
 * exact target timestamp, total duration, relative delta (+12s / -8s), and timeline bar.
 */
@Composable
fun FloatingSeekPreviewCard(
    visible: Boolean,
    targetMs: Long,
    durationMs: Long,
    deltaMs: Long,
    isSeekable: Boolean,
    thumbnail: Bitmap?,
    showThumbnail: Boolean,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(120)) + scaleIn(tween(120), initialScale = 0.94f),
        exit = fadeOut(tween(180)) + scaleOut(tween(180), targetScale = 0.94f),
        modifier = modifier
    ) {
        Surface(
            color = Color(0xE60B1220),
            shape = RoundedCornerShape(18.dp),
            shadowElevation = 10.dp,
            modifier = Modifier
                .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f), RoundedCornerShape(18.dp))
                .testTag("seek_preview_card")
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (showThumbnail && thumbnail != null && !thumbnail.isRecycled) {
                    Box(
                        modifier = Modifier
                            .width(176.dp)
                            .height(99.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.Black)
                            .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(12.dp))
                    ) {
                        Image(
                            bitmap = thumbnail.asImageBitmap(),
                            contentDescription = "Seek frame preview",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.matchParentSize()
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }

                if (!isSeekable) {
                    Text(
                        text = "Not seekable",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = Color(0xFFFFB74D)
                    )
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (deltaMs >= 0L) Icons.Rounded.FastForward else Icons.Rounded.FastRewind,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = formatDuration(targetMs),
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            color = Color.White,
                            modifier = Modifier.testTag("seek_preview_time")
                        )
                        Text(
                            text = " / ${formatDuration(durationMs)}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.72f)
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = SeekGestureMath.formatSeekDelta(deltaMs),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

/**
 * MX Player-style left / right double-tap feedback ripple pill (+10s / -10s / +20s stacked).
 */
@Composable
fun DoubleTapSeekFeedback(
    visible: Boolean,
    isForward: Boolean,
    accumulatedSeconds: Int,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(110)) + scaleIn(tween(110), initialScale = 0.85f),
        exit = fadeOut(tween(260)) + scaleOut(tween(260), targetScale = 1.05f),
        modifier = modifier
    ) {
        Surface(
            color = Color.Black.copy(alpha = 0.62f),
            shape = CircleShape,
            modifier = Modifier
                .size(116.dp)
                .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f), CircleShape)
                .testTag(if (isForward) "double_tap_forward_badge" else "double_tap_rewind_badge")
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = if (isForward) Icons.Rounded.FastForward else Icons.Rounded.FastRewind,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(34.dp)
                )
                Spacer(modifier = Modifier.height(2.dp))
                val label = if (accumulatedSeconds >= 0) "+${accumulatedSeconds}s" else "${accumulatedSeconds}s"
                Text(
                    text = label,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = Color.White
                )
            }
        }
    }
}

@Composable
fun CenterPlayPauseFeedback(
    visible: Boolean,
    isPlaying: Boolean,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(100)) + scaleIn(tween(100), initialScale = 0.82f),
        exit = fadeOut(tween(240)),
        modifier = modifier
    ) {
        Surface(
            color = Color.Black.copy(alpha = 0.64f),
            shape = CircleShape,
            modifier = Modifier
                .size(84.dp)
                .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f), CircleShape)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(44.dp)
                )
            }
        }
    }
}

/**
 * MX Player-style dual-layer bottom timeline seek bar:
 * - Shows elapsed position, separate buffered progress track, and total duration.
 * - Supports accurate tap-to-seek and smooth drag scrubbing without premature engine flushes.
 */
@Composable
fun MxTimelineSeekBar(
    positionMs: Long,
    bufferedPositionMs: Long,
    durationMs: Long,
    isSeekable: Boolean,
    onScrubStart: () -> Unit,
    onScrubChange: (targetMs: Long) -> Unit,
    onScrubEnd: (targetMs: Long) -> Unit,
    onScrubCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val safeDuration = durationMs.coerceAtLeast(1L)
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var barWidthPx by remember { mutableFloatStateOf(1f) }

    val latestDuration by rememberUpdatedState(durationMs)
    val latestSeekable by rememberUpdatedState(isSeekable)

    val displayedPositionMs = if (isDragging) {
        (dragFraction * safeDuration).toLong().coerceIn(0L, safeDuration)
    } else {
        positionMs.coerceIn(0L, safeDuration)
    }
    val activeFraction = (displayedPositionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
    val bufferedFraction = (bufferedPositionMs.coerceAtLeast(0L).toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)

    val primaryColor = MaterialTheme.colorScheme.primary
    val bufferedColor = Color.White.copy(alpha = 0.45f)
    val trackBgColor = Color.White.copy(alpha = 0.22f)

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = formatDuration(displayedPositionMs),
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = if (isDragging) primaryColor else Color.White,
            modifier = Modifier.testTag("player_elapsed_time")
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(48.dp)
                .padding(horizontal = 10.dp)
                .onSizeChanged { barWidthPx = it.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        if (!latestSeekable) return@detectTapGestures
                        val frac = (offset.x / barWidthPx).coerceIn(0f, 1f)
                        val dur = latestDuration.coerceAtLeast(1L)
                        val target = (frac * dur).toLong()
                        onScrubEnd(target)
                    }
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            if (!latestSeekable) return@detectHorizontalDragGestures
                            isDragging = true
                            val frac = (offset.x / barWidthPx).coerceIn(0f, 1f)
                            dragFraction = frac
                            val dur = latestDuration.coerceAtLeast(1L)
                            onScrubStart()
                            onScrubChange((frac * dur).toLong())
                        },
                        onHorizontalDrag = { change, _ ->
                            if (!isDragging || !latestSeekable) return@detectHorizontalDragGestures
                            change.consume()
                            val frac = (change.position.x / barWidthPx).coerceIn(0f, 1f)
                            dragFraction = frac
                            val dur = latestDuration.coerceAtLeast(1L)
                            onScrubChange((frac * dur).toLong())
                        },
                        onDragEnd = {
                            if (!isDragging) return@detectHorizontalDragGestures
                            val dur = latestDuration.coerceAtLeast(1L)
                            val target = (dragFraction * dur).toLong()
                            isDragging = false
                            onScrubEnd(target)
                        },
                        onDragCancel = {
                            isDragging = false
                            onScrubCancel()
                        }
                    )
                }
                .testTag("player_seekbar"),
            contentAlignment = Alignment.Center
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(22.dp)
            ) {
                val trackHeight = if (isDragging) 6.dp.toPx() else 4.dp.toPx()
                val centerY = size.height / 2f
                val top = centerY - trackHeight / 2f
                val radius = CornerRadius(trackHeight / 2f, trackHeight / 2f)

                // Base track
                drawRoundRect(
                    color = trackBgColor,
                    topLeft = Offset(0f, top),
                    size = Size(size.width, trackHeight),
                    cornerRadius = radius
                )

                // Buffered progress layer
                if (bufferedFraction > 0f) {
                    drawRoundRect(
                        color = bufferedColor,
                        topLeft = Offset(0f, top),
                        size = Size(size.width * bufferedFraction, trackHeight),
                        cornerRadius = radius
                    )
                }

                // Active playback / scrub progress layer
                if (activeFraction > 0f) {
                    drawRoundRect(
                        color = primaryColor,
                        topLeft = Offset(0f, top),
                        size = Size(size.width * activeFraction, trackHeight),
                        cornerRadius = radius
                    )
                }

                // Thumb
                val thumbX = (size.width * activeFraction).coerceIn(0f, size.width)
                val thumbRadius = if (isDragging) 9.dp.toPx() else 7.dp.toPx()
                if (isDragging) {
                    drawCircle(
                        color = primaryColor.copy(alpha = 0.28f),
                        radius = thumbRadius + 5.dp.toPx(),
                        center = Offset(thumbX, centerY)
                    )
                }
                drawCircle(
                    color = if (isSeekable) primaryColor else Color.Gray,
                    radius = thumbRadius,
                    center = Offset(thumbX, centerY)
                )
            }
        }
        Text(
            text = formatDuration(durationMs),
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
            modifier = Modifier.testTag("player_total_duration")
        )
    }
}

/**
 * Independent Gesture Settings Dialog allowing users to configure every MX Player gesture
 * and double-tap skip interval (5s, 10s, 15s, 30s).
 */
@Composable
fun GestureSettingsDialog(
    settings: AppSettings,
    onDismiss: () -> Unit,
    onUpdateMaster: (Boolean) -> Unit,
    onUpdateHorizontalSeek: (Boolean) -> Unit,
    onUpdateBrightness: (Boolean) -> Unit,
    onUpdateVolume: (Boolean) -> Unit,
    onUpdateDoubleTapSeek: (Boolean) -> Unit,
    onUpdateDoubleTapPlayPause: (Boolean) -> Unit,
    onUpdatePinchZoom: (Boolean) -> Unit,
    onUpdateTwoFingerSpeed: (Boolean) -> Unit,
    onUpdateThumbnailPreview: (Boolean) -> Unit,
    onUpdateSkipSeconds: (Int) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.TouchApp, contentDescription = null) },
        title = { Text("Gesture & Seek Controls") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GestureToggleRow(
                    title = "Enable Player Gestures",
                    subtitle = "Master switch for all touch gestures",
                    checked = settings.gesturesEnabled,
                    onCheckedChange = onUpdateMaster
                )
                HorizontalDivider()
                GestureToggleRow(
                    title = "Horizontal Swipe Seek",
                    subtitle = "Swipe right forward, left backward",
                    checked = settings.horizontalSeekGestureEnabled,
                    enabled = settings.gesturesEnabled,
                    onCheckedChange = onUpdateHorizontalSeek
                )
                GestureToggleRow(
                    title = "Seek Frame Thumbnails",
                    subtitle = "Show video preview thumbnail while seeking",
                    checked = settings.seekPreviewThumbnailEnabled,
                    enabled = settings.gesturesEnabled,
                    onCheckedChange = onUpdateThumbnailPreview
                )
                GestureToggleRow(
                    title = "Left Swipe Brightness",
                    subtitle = "Vertical drag on left side of screen",
                    checked = settings.brightnessGestureEnabled,
                    enabled = settings.gesturesEnabled,
                    onCheckedChange = onUpdateBrightness
                )
                GestureToggleRow(
                    title = "Right Swipe Volume",
                    subtitle = "Vertical drag on right side of screen",
                    checked = settings.volumeGestureEnabled,
                    enabled = settings.gesturesEnabled,
                    onCheckedChange = onUpdateVolume
                )
                GestureToggleRow(
                    title = "Double-Tap Forward / Backward",
                    subtitle = "Left/right edge double-tap seeking",
                    checked = settings.doubleTapSeekGestureEnabled,
                    enabled = settings.gesturesEnabled,
                    onCheckedChange = onUpdateDoubleTapSeek
                )
                GestureToggleRow(
                    title = "Center Double-Tap Play / Pause",
                    subtitle = "Double-tap center area to toggle playback",
                    checked = settings.doubleTapCenterPlayPauseEnabled,
                    enabled = settings.gesturesEnabled,
                    onCheckedChange = onUpdateDoubleTapPlayPause
                )
                GestureToggleRow(
                    title = "Pinch to Zoom",
                    subtitle = "Zoom video smoothly from 1× to 3×",
                    checked = settings.pinchZoomGestureEnabled,
                    enabled = settings.gesturesEnabled,
                    onCheckedChange = onUpdatePinchZoom
                )
                GestureToggleRow(
                    title = "Two-Finger Speed Swipe",
                    subtitle = "Optional vertical 2-finger drag (0.25× – 4×)",
                    checked = settings.twoFingerSpeedGestureEnabled,
                    enabled = settings.gesturesEnabled,
                    onCheckedChange = onUpdateTwoFingerSpeed
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Double-Tap Skip Duration",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SeekGestureMath.SkipDurationOption.entries.forEach { option ->
                        FilterChip(
                            selected = settings.doubleTapSkipSeconds == option.seconds,
                            onClick = { onUpdateSkipSeconds(option.seconds) },
                            label = { Text(option.label) },
                            modifier = Modifier.testTag("skip_option_${option.seconds}")
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done")
            }
        }
    )
}

@Composable
private fun GestureToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled
        )
    }
}
