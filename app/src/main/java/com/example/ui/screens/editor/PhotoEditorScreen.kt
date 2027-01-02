package com.example.ui.screens.editor

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.EmojiEmotions
import androidx.compose.material.icons.rounded.Flip
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.editor.EditorAspectRatio
import com.example.editor.EditorExportEngine
import com.example.editor.EditorFilterPreset
import com.example.editor.EditorPalette
import com.example.editor.EditorSticker
import com.example.editor.OverlayVerticalPos
import com.example.editor.PhotoEditState
import com.example.editor.PhotoTool
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.SlateContainer
import com.example.ui.theme.SlateOutline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

@Composable
fun PhotoEditorScreen(
    photoUri: Uri,
    photoName: String,
    exportEngine: EditorExportEngine,
    onExport: (Bitmap, PhotoEditState) -> Unit,
    onShowMessage: (String) -> Unit,
    onBack: () -> Unit
) {
    var state by remember(photoUri) { mutableStateOf(PhotoEditState(sourceUri = photoUri, sourceName = photoName)) }
    var activeTool by remember { mutableStateOf(PhotoTool.FILTER) }
    var baseBitmap by remember(photoUri) { mutableStateOf<Bitmap?>(null) }
    var previewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(photoUri) {
        loadError = null
        exportEngine.decodePhotoBitmap(photoUri, maxDimension = 1600)
            .onSuccess { baseBitmap = it }
            .onFailure { loadError = it.message ?: "Unable to load photo." }
    }

    LaunchedEffect(baseBitmap, state) {
        val src = baseBitmap ?: return@LaunchedEffect
        val rendered = withContext(Dispatchers.Default) {
            exportEngine.renderEditedPhotoBitmap(src, state, maxOutputSize = 1080)
        }
        val old = previewBitmap
        previewBitmap = rendered
        if (old != null && old !== rendered && !old.isRecycled) {
            old.recycle()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { previewBitmap?.recycle() }
            runCatching { baseBitmap?.recycle() }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianCanvas)
    ) {
        // Top Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("photo_editor_back")) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
            }
            Column(modifier = Modifier.weight(1f)) {
                Text("Photo Studio", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    text = photoName,
                    style = MaterialTheme.typography.labelSmall,
                    color = ElectricCyan,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Button(
                enabled = baseBitmap != null,
                onClick = {
                    val src = baseBitmap
                    if (src == null) {
                        onShowMessage("Photo is still loading.")
                    } else {
                        onExport(src, state)
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = ElectricCyan, contentColor = Color.Black),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                modifier = Modifier.height(48.dp).testTag("photo_editor_save_btn")
            ) {
                Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Save", fontWeight = FontWeight.Bold)
            }
        }

        // Live WYSIWYG Preview Canvas
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color.Black)
                .padding(12.dp),
            contentAlignment = Alignment.Center
        ) {
            when {
                loadError != null -> Text(loadError!!, color = EditorAccentRose, style = MaterialTheme.typography.bodyMedium)
                previewBitmap != null -> {
                    Image(
                        bitmap = previewBitmap!!.asImageBitmap(),
                        contentDescription = "Edited photo preview",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(8.dp))
                    )
                }
                else -> CircularProgressIndicator(color = ElectricCyan)
            }
        }

        // Active Tool Controls Panel
        Surface(
            color = SlateContainer,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                when (activeTool) {
                    PhotoTool.RATIO -> {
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
                            label = "Canvas",
                            colors = EditorPalette.CANVAS_COLORS,
                            selectedArgb = state.canvasColorArgb,
                            onSelect = { state = state.copy(canvasColorArgb = it) }
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Frame", style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(56.dp))
                            Slider(
                                value = state.framePaddingFraction,
                                onValueChange = { state = state.copy(framePaddingFraction = it) },
                                valueRange = 0f..0.14f,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    PhotoTool.FILTER -> {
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

                    PhotoTool.ADJUST -> {
                        CompactSliderRow("Bright", state.brightness, -0.4f..0.4f) { state = state.copy(brightness = it) }
                        CompactSliderRow("Contrast", state.contrast, 0.6f..1.6f) { state = state.copy(contrast = it) }
                        CompactSliderRow("Color", state.saturation, 0f..2f) { state = state.copy(saturation = it) }
                    }

                    PhotoTool.TEXT -> {
                        val txt = state.textOverlay
                        OutlinedTextField(
                            value = txt.text,
                            onValueChange = { state = state.copy(textOverlay = txt.copy(text = it)) },
                            placeholder = { Text("Enter text on photo…") },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().testTag("photo_editor_text_input")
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
                            Text("Pill", style = MaterialTheme.typography.labelSmall)
                            Switch(
                                checked = txt.showPillBackground,
                                onCheckedChange = { state = state.copy(textOverlay = txt.copy(showPillBackground = it)) }
                            )
                        }
                    }

                    PhotoTool.STICKER -> {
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
                                            val count = state.stickers.size
                                            val offsetX = (0.30f + (count % 3) * 0.20f)
                                            val offsetY = (0.28f + ((count / 3) % 3) * 0.18f)
                                            state = state.copy(
                                                stickers = state.stickers + EditorSticker(
                                                    id = UUID.randomUUID().toString(),
                                                    emoji = emoji,
                                                    xFraction = offsetX,
                                                    yFraction = offsetY
                                                )
                                            )
                                        }
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(emoji, fontSize = 22.sp)
                                    }
                                }
                            }
                        }
                        if (state.stickers.isNotEmpty()) {
                            OutlinedButton(
                                onClick = { state = state.copy(stickers = state.stickers.dropLast(1)) },
                                modifier = Modifier.height(48.dp)
                            ) {
                                Text("Undo Last Sticker (${state.stickers.size})")
                            }
                        }
                    }

                    PhotoTool.ROTATE -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { state = state.copy(rotationDegrees = (state.rotationDegrees + 90) % 360) },
                                modifier = Modifier.weight(1f).height(48.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.RotateRight, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("90°")
                            }
                            OutlinedButton(
                                onClick = { state = state.copy(flipHorizontal = !state.flipHorizontal) },
                                modifier = Modifier.weight(1f).height(48.dp)
                            ) {
                                Icon(Icons.Rounded.Flip, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Flip H")
                            }
                            OutlinedButton(
                                onClick = { state = state.copy(flipVertical = !state.flipVertical) },
                                modifier = Modifier.weight(1f).height(48.dp)
                            ) {
                                Text("Flip V")
                            }
                        }
                    }
                }
            }
        }

        // Scrollable Bottom Tool Ribbon
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(ObsidianCanvas)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            PhotoTool.entries.forEach { tool ->
                val icon = when (tool) {
                    PhotoTool.RATIO -> Icons.Rounded.AspectRatio
                    PhotoTool.FILTER -> Icons.Rounded.AutoAwesome
                    PhotoTool.ADJUST -> Icons.Rounded.Tune
                    PhotoTool.TEXT -> Icons.Rounded.TextFields
                    PhotoTool.STICKER -> Icons.Rounded.EmojiEmotions
                    PhotoTool.ROTATE -> Icons.AutoMirrored.Rounded.RotateRight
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

@Composable
internal fun EditorRibbonButton(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (selected) ElectricCyan.copy(alpha = 0.2f) else Color.Transparent,
        border = if (selected) BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.65f)) else null,
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.width(58.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (selected) ElectricCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) ElectricCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

@Composable
internal fun ColorSwatchRow(
    label: String,
    colors: List<Long>,
    selectedArgb: Long,
    onSelect: (Long) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(52.dp))
        colors.forEach { argb ->
            val selected = argb == selectedArgb
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable { onSelect(argb) },
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(Color(argb))
                        .border(
                            width = if (selected) 2.5.dp else 1.dp,
                            color = if (selected) ElectricCyan else Color.White.copy(alpha = 0.4f),
                            shape = CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (selected) {
                        Icon(
                            Icons.Rounded.Check,
                            contentDescription = "Selected color",
                            tint = if (argb == 0xFFFFFFFFL) Color.Black else Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun CompactSliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(66.dp))
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = range,
            modifier = Modifier.weight(1f)
        )
    }
}
