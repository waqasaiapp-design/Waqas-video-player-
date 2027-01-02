package com.example.ui.screens.editor

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.EmojiEmotions
import androidx.compose.material.icons.rounded.Flip
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.example.editor.EditorAspectRatio
import com.example.editor.EditorExportEngine
import com.example.editor.EditorExportQuality
import com.example.editor.EditorFilterPreset
import com.example.editor.EditorMath
import com.example.editor.EditorPalette
import com.example.editor.EditorSticker
import com.example.editor.EditorTool
import com.example.editor.OverlayVerticalPos
import com.example.editor.VideoEditState
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.SlateContainer
import com.example.ui.theme.SlateOutline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.math.roundToInt

@Composable
fun VideoEditorScreen(
    videoUri: Uri,
    videoName: String,
    exportEngine: EditorExportEngine,
    onExport: (VideoEditState) -> Unit,
    onShowMessage: (String) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    var state by remember(videoUri) {
        mutableStateOf(VideoEditState(sourceUri = videoUri, sourceName = videoName))
    }
    var activeTool by remember { mutableStateOf(EditorTool.TRIM) }
    var isPlaying by remember { mutableStateOf(false) }
    var currentPosMs by remember { mutableLongStateOf(0L) }
    var previewSize by remember { mutableStateOf(IntSize(1, 1)) }

    // Main video player
    val videoPlayer = remember(videoUri) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(videoUri))
            repeatMode = Player.REPEAT_MODE_ONE
            prepare()
        }
    }

    // Optional synced background music preview player
    val musicPlayer = remember {
        ExoPlayer.Builder(context).build().apply {
            repeatMode = Player.REPEAT_MODE_ONE
        }
    }

    val pickMusicLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            val name = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Music Track"
            state = state.copy(musicUri = uri, musicName = name)
            musicPlayer.setMediaItem(MediaItem.fromUri(uri))
            musicPlayer.prepare()
            if (isPlaying) musicPlayer.play()
        }
    }

    LaunchedEffect(videoUri) {
        val dur = withContext(Dispatchers.IO) { exportEngine.readMediaDurationMs(videoUri) }
        if (dur > 0L) {
            state = state.copy(durationMs = dur, trimStartMs = 0L, trimEndMs = dur)
        }
    }

    DisposableEffect(videoPlayer, musicPlayer) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                if (state.musicUri != null) {
                    if (playing) musicPlayer.play() else musicPlayer.pause()
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY && state.durationMs <= 0L && videoPlayer.duration > 0L) {
                    val d = videoPlayer.duration
                    state = state.copy(durationMs = d, trimStartMs = 0L, trimEndMs = d)
                }
            }
        }
        videoPlayer.addListener(listener)
        onDispose {
            videoPlayer.removeListener(listener)
            videoPlayer.release()
            musicPlayer.release()
        }
    }

    LaunchedEffect(state.speed, state.originalVolume, state.isOriginalMuted, state.musicVolume) {
        videoPlayer.setPlaybackSpeed(state.speed)
        videoPlayer.volume = if (state.isOriginalMuted) 0f else state.originalVolume.coerceIn(0f, 1f)
        musicPlayer.volume = state.musicVolume.coerceIn(0f, 1f)
    }

    LaunchedEffect(isPlaying, state.trimStartMs, state.trimEndMs) {
        while (isPlaying) {
            val pos = videoPlayer.currentPosition
            currentPosMs = pos
            if (state.trimEndMs > state.trimStartMs && pos >= state.trimEndMs) {
                videoPlayer.seekTo(state.trimStartMs)
                if (state.musicUri != null) musicPlayer.seekTo(0L)
            }
            delay(100L)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianCanvas)
    ) {
        // Zone 0: Top bar with Quality badge + Export button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("video_editor_back")) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
            }
            Column(modifier = Modifier.weight(1f)) {
                Text("Video Studio", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    text = videoName,
                    style = MaterialTheme.typography.labelSmall,
                    color = ElectricCyan,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Surface(
                shape = RoundedCornerShape(50),
                color = SlateContainer,
                border = BorderStroke(1.dp, SlateOutline),
                modifier = Modifier
                    .height(40.dp)
                    .clip(RoundedCornerShape(50))
                    .clickable {
                        val all = EditorExportQuality.entries
                        val next = all[(all.indexOf(state.quality) + 1) % all.size]
                        state = state.copy(quality = next)
                    }
                    .padding(horizontal = 10.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(state.quality.label, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                }
            }
            Spacer(modifier = Modifier.width(6.dp))
            Button(
                onClick = {
                    videoPlayer.pause()
                    musicPlayer.pause()
                    onExport(state)
                },
                colors = ButtonDefaults.buttonColors(containerColor = EditorAccentRose, contentColor = Color.White),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                modifier = Modifier.height(48.dp).testTag("video_editor_export_btn")
            ) {
                Text("Export", fontWeight = FontWeight.Bold)
            }
        }

        // Zone 1: Live Video Preview Canvas (respects Ratio, Canvas Color, Rotate/Flip, Filter tint, Text & Stickers)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color(0xFF0A0A0D))
                .padding(10.dp),
            contentAlignment = Alignment.Center
        ) {
            val canvasModifier = if (state.aspectRatio.ratio != null) {
                Modifier
                    .aspectRatio(state.aspectRatio.ratio!!)
                    .background(Color(state.canvasColorArgb))
                    .clip(RoundedCornerShape(8.dp))
            } else {
                Modifier
                    .fillMaxSize()
                    .background(Color(state.canvasColorArgb))
                    .clip(RoundedCornerShape(8.dp))
            }

            Box(
                modifier = canvasModifier.onSizeChanged { previewSize = it },
                contentAlignment = Alignment.Center
            ) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            player = videoPlayer
                            useController = false
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            rotationZ = state.rotationDegrees.toFloat()
                            scaleX = if (state.flipHorizontal) -1f else 1f
                        }
                )

                // Subtle live preview tint reflecting selected filter/brightness
                val filterTint = remember(state.filter, state.brightness) {
                    previewTintColor(state.filter, state.brightness)
                }
                if (filterTint != Color.Transparent) {
                    Box(modifier = Modifier.fillMaxSize().background(filterTint))
                }

                // Live draggable Stickers
                state.stickers.forEach { sticker ->
                    val offsetX = ((sticker.xFraction - 0.5f) * previewSize.width).roundToInt()
                    val offsetY = ((sticker.yFraction - 0.5f) * previewSize.height).roundToInt()
                    Text(
                        text = sticker.emoji,
                        fontSize = (36 * sticker.sizeScale).sp,
                        modifier = Modifier
                            .offset { IntOffset(offsetX, offsetY) }
                            .pointerInput(sticker.id, previewSize) {
                                detectDragGestures { change, dragAmount ->
                                    change.consume()
                                    val w = previewSize.width.coerceAtLeast(1)
                                    val h = previewSize.height.coerceAtLeast(1)
                                    state = state.copy(
                                        stickers = state.stickers.map { s ->
                                            if (s.id == sticker.id) {
                                                s.copy(
                                                    xFraction = (s.xFraction + dragAmount.x / w).coerceIn(0.08f, 0.92f),
                                                    yFraction = (s.yFraction + dragAmount.y / h).coerceIn(0.08f, 0.92f)
                                                )
                                            } else s
                                        }
                                    )
                                }
                            }
                    )
                }

                // Live draggable Text Overlay
                if (state.textOverlay.text.isNotBlank()) {
                    val txt = state.textOverlay
                    val tx = ((txt.xFraction - 0.5f) * previewSize.width).roundToInt()
                    val ty = ((txt.yFraction - 0.5f) * previewSize.height).roundToInt()
                    Box(
                        modifier = Modifier
                            .offset { IntOffset(tx, ty) }
                            .pointerInput(previewSize) {
                                detectDragGestures { change, dragAmount ->
                                    change.consume()
                                    val w = previewSize.width.coerceAtLeast(1)
                                    val h = previewSize.height.coerceAtLeast(1)
                                    val cur = state.textOverlay
                                    state = state.copy(
                                        textOverlay = cur.copy(
                                            xFraction = (cur.xFraction + dragAmount.x / w).coerceIn(0.1f, 0.9f),
                                            yFraction = (cur.yFraction + dragAmount.y / h).coerceIn(0.1f, 0.9f)
                                        )
                                    )
                                }
                            }
                            .then(
                                if (txt.showPillBackground) {
                                    Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color.Black.copy(alpha = 0.65f))
                                        .padding(horizontal = 12.dp, vertical = 6.dp)
                                } else {
                                    Modifier.padding(4.dp)
                                }
                            )
                    ) {
                        Text(
                            text = txt.text,
                            color = Color(txt.colorArgb),
                            fontSize = (txt.fontSizeSp * 0.68f).sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        // Zone 2: Playback bar + Compact Timeline indicator strip
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(SlateContainer)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                IconButton(
                    onClick = {
                        if (isPlaying) {
                            videoPlayer.pause()
                        } else {
                            if (videoPlayer.currentPosition < state.trimStartMs || videoPlayer.currentPosition >= state.trimEndMs) {
                                videoPlayer.seekTo(state.trimStartMs)
                                if (state.musicUri != null) musicPlayer.seekTo(0L)
                            }
                            videoPlayer.play()
                        }
                    },
                    modifier = Modifier.testTag("video_editor_play_btn")
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (isPlaying) "Pause" else "Play",
                        tint = ElectricCyan
                    )
                }
                Text(
                    text = "${EditorMath.formatTimestamp(currentPosMs)} / ${EditorMath.formatTimestamp(state.trimmedDurationMs)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.weight(1f))
                if (state.musicName.isNotBlank()) {
                    Surface(shape = RoundedCornerShape(50), color = EditorAccentViolet.copy(alpha = 0.25f)) {
                        Text(
                            text = "♫ ${state.musicName}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            // Active Tool Controls Drawer
            when (activeTool) {
                EditorTool.CANVAS -> {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        EditorAspectRatio.entries.forEach { r ->
                            FilterChip(
                                selected = state.aspectRatio == r,
                                onClick = { state = state.copy(aspectRatio = r) },
                                label = { Text(r.label) }
                            )
                        }
                    }
                    ColorSwatchRow(
                        label = "BG",
                        colors = EditorPalette.CANVAS_COLORS,
                        selectedArgb = state.canvasColorArgb,
                        onSelect = { state = state.copy(canvasColorArgb = it) }
                    )
                }

                EditorTool.TRIM -> {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Start: ${EditorMath.formatTimestamp(state.trimStartMs)}", style = MaterialTheme.typography.labelSmall, color = ElectricCyan)
                        Text("End: ${EditorMath.formatTimestamp(state.trimEndMs)}", style = MaterialTheme.typography.labelSmall, color = ElectricCyan)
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
                                videoPlayer.seekTo(s)
                                currentPosMs = s
                            },
                            valueRange = 0f..state.durationMs.toFloat(),
                            colors = SliderDefaults.colors(
                                thumbColor = EditorAccentRose,
                                activeTrackColor = EditorAccentRose
                            )
                        )
                    }
                }

                EditorTool.MUSIC -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = {
                                runCatching { pickMusicLauncher.launch("audio/*") }
                                    .onFailure { onShowMessage("Unable to open music picker.") }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = EditorAccentViolet, contentColor = Color.White),
                            modifier = Modifier.height(48.dp).testTag("video_editor_add_music_btn")
                        ) {
                            Icon(Icons.Rounded.MusicNote, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (state.musicUri == null) "Add Music" else "Change")
                        }
                        if (state.musicUri != null) {
                            OutlinedButton(
                                onClick = {
                                    musicPlayer.stop()
                                    musicPlayer.clearMediaItems()
                                    state = state.copy(musicUri = null, musicName = "")
                                },
                                modifier = Modifier.height(48.dp)
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Remove")
                            }
                        }
                        Spacer(modifier = Modifier.weight(1f))
                        IconButton(onClick = { state = state.copy(isOriginalMuted = !state.isOriginalMuted) }) {
                            Icon(
                                imageVector = if (state.isOriginalMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                                contentDescription = "Toggle original audio",
                                tint = if (state.isOriginalMuted) EditorAccentRose else ElectricCyan
                            )
                        }
                    }
                    CompactSliderRow("Video Vol", state.originalVolume, 0f..1f) { state = state.copy(originalVolume = it, isOriginalMuted = it <= 0.01f) }
                    if (state.musicUri != null) {
                        CompactSliderRow("Music Vol", state.musicVolume, 0f..1f) { state = state.copy(musicVolume = it) }
                    }
                }

                EditorTool.FILTER -> {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        EditorFilterPreset.entries.forEach { preset ->
                            FilterChip(
                                selected = state.filter == preset,
                                onClick = { state = state.copy(filter = preset) },
                                label = { Text(preset.label) }
                            )
                        }
                    }
                }

                EditorTool.ADJUST -> {
                    CompactSliderRow("Bright", state.brightness, -0.4f..0.4f) { state = state.copy(brightness = it) }
                    CompactSliderRow("Contrast", state.contrast, 0.6f..1.6f) { state = state.copy(contrast = it) }
                    CompactSliderRow("Color", state.saturation, 0f..2f) { state = state.copy(saturation = it) }
                }

                EditorTool.SPEED -> {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        EditorPalette.SPEED_PRESETS.forEach { preset ->
                            FilterChip(
                                selected = state.speed == preset,
                                onClick = { state = state.copy(speed = preset) },
                                label = { Text("${preset}x") }
                            )
                        }
                    }
                }

                EditorTool.TEXT -> {
                    val txt = state.textOverlay
                    OutlinedTextField(
                        value = txt.text,
                        onValueChange = { state = state.copy(textOverlay = txt.copy(text = it)) },
                        placeholder = { Text("Add title / caption (drag on video)…") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().testTag("video_editor_text_input")
                    )
                    ColorSwatchRow(
                        label = "Color",
                        colors = EditorPalette.TEXT_COLORS,
                        selectedArgb = txt.colorArgb,
                        onSelect = { state = state.copy(textOverlay = txt.copy(colorArgb = it)) }
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OverlayVerticalPos.entries.forEach { pos ->
                            FilterChip(
                                selected = kotlin.math.abs(txt.yFraction - pos.yFraction) < 0.08f,
                                onClick = { state = state.copy(textOverlay = txt.copy(yFraction = pos.yFraction)) },
                                label = { Text(pos.label, maxLines = 1) }
                            )
                        }
                        Spacer(modifier = Modifier.weight(1f))
                        Text("BG", style = MaterialTheme.typography.labelSmall)
                        Switch(
                            checked = txt.showPillBackground,
                            onCheckedChange = { state = state.copy(textOverlay = txt.copy(showPillBackground = it)) }
                        )
                    }
                }

                EditorTool.STICKER -> {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        EditorPalette.STICKER_EMOJIS.forEach { emoji ->
                            Surface(
                                shape = CircleShape,
                                color = ObsidianCanvas,
                                border = BorderStroke(1.dp, SlateOutline.copy(alpha = 0.5f)),
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .clickable {
                                        val idx = state.stickers.size
                                        state = state.copy(
                                            stickers = state.stickers + EditorSticker(
                                                id = UUID.randomUUID().toString(),
                                                emoji = emoji,
                                                xFraction = 0.30f + (idx % 3) * 0.20f,
                                                yFraction = 0.30f + ((idx / 3) % 3) * 0.16f
                                            )
                                        )
                                    }
                            ) {
                                Box(contentAlignment = Alignment.Center) { Text(emoji, fontSize = 22.sp) }
                            }
                        }
                    }
                    if (state.stickers.isNotEmpty()) {
                        OutlinedButton(
                            onClick = { state = state.copy(stickers = state.stickers.dropLast(1)) },
                            modifier = Modifier.height(48.dp)
                        ) { Text("Remove Last Sticker (${state.stickers.size})") }
                    }
                }

                EditorTool.ROTATE -> {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = { state = state.copy(rotationDegrees = (state.rotationDegrees + 90) % 360) },
                            modifier = Modifier.weight(1f).height(48.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.RotateRight, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Rotate 90° (${state.rotationDegrees}°)")
                        }
                        OutlinedButton(
                            onClick = { state = state.copy(flipHorizontal = !state.flipHorizontal) },
                            modifier = Modifier.weight(1f).height(48.dp)
                        ) {
                            Icon(Icons.Rounded.Flip, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (state.flipHorizontal) "Flipped" else "Flip H")
                        }
                    }
                }
            }
        }

        // Zone 3: Scrollable Bottom InShot Tool Ribbon
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(ObsidianCanvas)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            EditorTool.entries.forEach { tool ->
                val icon = when (tool) {
                    EditorTool.CANVAS -> Icons.Rounded.AspectRatio
                    EditorTool.TRIM -> Icons.Rounded.ContentCut
                    EditorTool.MUSIC -> Icons.Rounded.MusicNote
                    EditorTool.FILTER -> Icons.Rounded.AutoAwesome
                    EditorTool.ADJUST -> Icons.Rounded.Tune
                    EditorTool.SPEED -> Icons.Rounded.Speed
                    EditorTool.TEXT -> Icons.Rounded.TextFields
                    EditorTool.STICKER -> Icons.Rounded.EmojiEmotions
                    EditorTool.ROTATE -> Icons.AutoMirrored.Rounded.RotateRight
                }
                EditorRibbonButton(
                    icon = icon,
                    label = tool.label,
                    selected = activeTool == tool,
                    onClick = { activeTool = tool }
                )
            }
        }
    }
}

private fun previewTintColor(filter: EditorFilterPreset, brightness: Float): Color {
    val base = when (filter) {
        EditorFilterPreset.ORIGINAL -> Color.Transparent
        EditorFilterPreset.VIVID -> Color(0x1400E5FF)
        EditorFilterPreset.WARM -> Color(0x28FF9F1C)
        EditorFilterPreset.COOL -> Color(0x2800B4D8)
        EditorFilterPreset.BW -> Color(0x55808080)
        EditorFilterPreset.CINEMA -> Color(0x260F172A)
        EditorFilterPreset.VINTAGE -> Color(0x33704214)
        EditorFilterPreset.FADE -> Color(0x26FFFFFF)
    }
    return when {
        brightness > 0.05f -> Color.White.copy(alpha = (brightness * 0.45f).coerceAtMost(0.25f))
        brightness < -0.05f -> Color.Black.copy(alpha = (-brightness * 0.6f).coerceAtMost(0.35f))
        else -> base
    }
}
