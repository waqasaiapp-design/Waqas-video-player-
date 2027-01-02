package com.example.ui.screens.editor

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.example.editor.AudioEditState
import com.example.editor.EditorExportEngine
import com.example.editor.EditorMath
import com.example.editor.EditorPalette
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.SlateContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.sin

@Composable
fun AudioEditorScreen(
    audioUri: Uri,
    audioName: String,
    isFromVideo: Boolean,
    exportEngine: EditorExportEngine,
    onExport: (AudioEditState) -> Unit,
    onShowMessage: (String) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    var state by remember(audioUri) {
        mutableStateOf(
            AudioEditState(
                sourceUri = audioUri,
                sourceName = audioName,
                isExtractedFromVideo = isFromVideo
            )
        )
    }
    var isPlaying by remember { mutableStateOf(false) }
    var currentPosMs by remember { mutableLongStateOf(0L) }

    val player = remember(audioUri) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(audioUri))
            repeatMode = Player.REPEAT_MODE_ONE
            prepare()
        }
    }

    LaunchedEffect(audioUri) {
        val dur = withContext(Dispatchers.IO) { exportEngine.readMediaDurationMs(audioUri) }
        if (dur > 0L) {
            state = state.copy(durationMs = dur, trimStartMs = 0L, trimEndMs = dur)
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY && state.durationMs <= 0L && player.duration > 0L) {
                    val d = player.duration
                    state = state.copy(durationMs = d, trimStartMs = 0L, trimEndMs = d)
                }
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    LaunchedEffect(state.speed, state.volume) {
        player.setPlaybackSpeed(state.speed)
        player.volume = state.volume.coerceIn(0f, 1f)
    }

    // Keep preview looping smoothly inside the selected trim range
    LaunchedEffect(isPlaying, state.trimStartMs, state.trimEndMs) {
        while (isPlaying) {
            val pos = player.currentPosition
            currentPosMs = pos
            if (state.trimEndMs > state.trimStartMs && pos >= state.trimEndMs) {
                player.seekTo(state.trimStartMs)
            }
            delay(100L)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianCanvas)
    ) {
        // Top Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("audio_editor_back")) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (isFromVideo) "Extract & Edit Audio" else "Audio Studio",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = audioName,
                    style = MaterialTheme.typography.labelSmall,
                    color = EditorAccentViolet,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Button(
                onClick = {
                    player.pause()
                    onExport(state)
                },
                colors = ButtonDefaults.buttonColors(containerColor = EditorAccentViolet, contentColor = Color.White),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                modifier = Modifier.height(48.dp).testTag("audio_editor_export_btn")
            ) {
                Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Save", fontWeight = FontWeight.Bold)
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            // Audio badge + Play/Pause center card
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = SlateContainer,
                border = BorderStroke(1.dp, EditorAccentViolet.copy(alpha = 0.55f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.Rounded.Audiotrack, contentDescription = null, tint = EditorAccentViolet, modifier = Modifier.size(26.dp))
                        Text(
                            text = "Output: ${EditorMath.formatTimestamp(EditorMath.effectiveSpeedAdjustedDurationMs(state.trimmedDurationMs, state.speed))}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    // Stylized decorative bar strip reflecting trim window & live playhead
                    val bars = remember(audioUri) {
                        List(48) { idx ->
                            (0.28f + 0.68f * abs(sin(idx * 0.55f + audioUri.hashCode().toFloat() * 0.01f)))
                        }
                    }
                    val total = state.durationMs.coerceAtLeast(1L).toFloat()
                    val startFrac = (state.trimStartMs / total).coerceIn(0f, 1f)
                    val endFrac = (state.trimEndMs / total).coerceIn(startFrac, 1f)
                    val headFrac = (currentPosMs / total).coerceIn(0f, 1f)

                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(74.dp)
                    ) {
                        val gap = 4f
                        val barW = ((size.width - gap * (bars.size - 1)) / bars.size).coerceAtLeast(2f)
                        bars.forEachIndexed { i, amp ->
                            val frac = i.toFloat() / bars.size.toFloat()
                            val barH = size.height * amp
                            val x = i * (barW + gap)
                            val y = (size.height - barH) / 2f
                            val inRange = frac in startFrac..endFrac
                            val barColor = when {
                                abs(frac - headFrac) < 0.025f && isPlaying -> ElectricCyan
                                inRange -> EditorAccentViolet
                                else -> Color.White.copy(alpha = 0.2f)
                            }
                            drawRoundRect(
                                color = barColor,
                                topLeft = Offset(x, y),
                                size = Size(barW, barH),
                                cornerRadius = CornerRadius(barW / 2f, barW / 2f)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(EditorMath.formatTimestamp(currentPosMs), style = MaterialTheme.typography.labelSmall, color = ElectricCyan)
                        IconButton(
                            onClick = {
                                if (isPlaying) {
                                    player.pause()
                                } else {
                                    if (player.currentPosition < state.trimStartMs || player.currentPosition >= state.trimEndMs) {
                                        player.seekTo(state.trimStartMs)
                                    }
                                    player.play()
                                }
                            },
                            modifier = Modifier.size(56.dp).testTag("audio_editor_play_btn")
                        ) {
                            Surface(shape = CircleShape, color = EditorAccentViolet, modifier = Modifier.size(52.dp)) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                        contentDescription = if (isPlaying) "Pause" else "Play",
                                        tint = Color.White,
                                        modifier = Modifier.size(30.dp)
                                    )
                                }
                            }
                        }
                        Text(EditorMath.formatTimestamp(state.durationMs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            // Trim Control Card
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = SlateContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Trim Audio", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text(
                            "${EditorMath.formatTimestamp(state.trimStartMs)} – ${EditorMath.formatTimestamp(state.trimEndMs)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = ElectricCyan
                        )
                    }
                    if (state.durationMs > 500L) {
                        RangeSlider(
                            value = state.trimStartMs.toFloat()..state.trimEndMs.toFloat(),
                            onValueChange = { range ->
                                val (s, e) = EditorMath.clampTrimRange(
                                    range.start.toLong(),
                                    range.endInclusive.toLong(),
                                    state.durationMs
                                )
                                state = state.copy(trimStartMs = s, trimEndMs = e)
                                currentPosMs = s
                                player.seekTo(s)
                            },
                            valueRange = 0f..state.durationMs.toFloat(),
                            colors = SliderDefaults.colors(
                                thumbColor = EditorAccentViolet,
                                activeTrackColor = EditorAccentViolet
                            )
                        )
                    } else {
                        Text(
                            "Loading audio duration…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Speed & Volume Control Card
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = SlateContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.Speed, contentDescription = null, tint = ElectricCyan, modifier = Modifier.size(18.dp))
                        Text("Speed (${state.speed}x)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        EditorPalette.SPEED_PRESETS.forEach { preset ->
                            FilterChip(
                                selected = state.speed == preset,
                                onClick = { state = state.copy(speed = preset) },
                                label = { Text("${preset}x", maxLines = 1) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.VolumeUp, contentDescription = null, tint = ElectricCyan, modifier = Modifier.size(18.dp))
                        Text("Volume (${(state.volume * 100).toInt()}%)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    }
                    Slider(
                        value = state.volume,
                        onValueChange = { state = state.copy(volume = it) },
                        valueRange = 0f..1.5f
                    )
                }
            }
        }
    }
}
