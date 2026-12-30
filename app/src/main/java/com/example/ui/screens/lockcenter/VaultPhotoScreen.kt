package com.example.ui.screens.lockcenter

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.security.VaultEntry
import com.example.security.VaultMediaType
import com.example.security.VaultRepository
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ErrorRed
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.SlateContainer
import com.example.ui.theme.SlateOutline
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun VaultPhotoScreen(
    photos: List<VaultEntry>,
    vaultRepository: VaultRepository,
    onImportPhotos: (List<android.net.Uri>) -> Unit,
    onRestorePhoto: (VaultEntry) -> Unit,
    onExportPhotoCopy: (VaultEntry) -> Unit,
    onDeletePhoto: (VaultEntry) -> Unit,
    onBack: () -> Unit
) {
    var viewingIndex by remember { mutableStateOf<Int?>(null) }
    var deleteConfirmEntry by remember { mutableStateOf<VaultEntry?>(null) }
    var restoreConfirmEntry by remember { mutableStateOf<VaultEntry?>(null) }

    val multiPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 50)
    ) { uris ->
        if (uris.isNotEmpty()) onImportPhotos(uris)
    }

    if (viewingIndex != null && photos.isNotEmpty()) {
        val safeStart = viewingIndex!!.coerceIn(0, photos.lastIndex)
        val pagerState = rememberPagerState(initialPage = safeStart, pageCount = { photos.size })
        val currentEntry = photos[pagerState.currentPage.coerceIn(0, photos.lastIndex)]

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize()
            ) { page ->
                val item = photos[page]
                SecureDecryptedZoomablePhoto(
                    entry = item,
                    vaultRepository = vaultRepository
                )
            }
            // Top controls
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.65f))
                    .padding(horizontal = 8.dp, vertical = 10.dp)
                    .align(Alignment.TopCenter),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { viewingIndex = null }) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = Color.White)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = currentEntry.originalName,
                        color = Color.White,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1
                    )
                    Text(
                        text = "${pagerState.currentPage + 1} / ${photos.size} · AES-256 Encrypted",
                        color = ElectricCyan,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                IconButton(onClick = { restoreConfirmEntry = currentEntry }) {
                    Icon(Icons.Rounded.Restore, contentDescription = "Restore to gallery", tint = ElectricCyan)
                }
                IconButton(onClick = { deleteConfirmEntry = currentEntry }) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete permanently", tint = ErrorRed)
                }
            }
        }
    } else {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ObsidianCanvas)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("photo_vault_back")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Photo Vault",
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "${photos.size} encrypted photo${if (photos.size == 1) "" else "s"} · Keystore AES-256-GCM",
                            style = MaterialTheme.typography.labelSmall,
                            color = ElectricCyan
                        )
                    }
                }

                if (photos.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        PulsingShieldBadge(size = 84.dp)
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "No Locked Photos Yet",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Select one or multiple photos from your phone gallery to encrypt and hide them inside your private vault.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(18.dp))
                        Button(
                            onClick = {
                                multiPicker.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            modifier = Modifier.testTag("photo_vault_import_btn")
                        ) {
                            Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Lock Photos")
                        }
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 96.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        itemsIndexed(photos, key = { _, e -> e.id }) { idx, entry ->
                            VaultPhotoThumbnailTile(
                                entry = entry,
                                vaultRepository = vaultRepository,
                                onClick = { viewingIndex = idx }
                            )
                        }
                    }
                }
            }

            if (photos.isNotEmpty()) {
                FloatingActionButton(
                    onClick = {
                        multiPicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    containerColor = ElectricCyan,
                    contentColor = ObsidianCanvas,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 20.dp, bottom = 24.dp)
                        .testTag("photo_vault_fab")
                ) {
                    Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = "Add photos to vault")
                }
            }
        }
    }

    restoreConfirmEntry?.let { entry ->
        AlertDialog(
            onDismissRequest = { restoreConfirmEntry = null },
            containerColor = SlateContainer,
            title = { Text("Restore or Export Photo?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Choose how to save \"${entry.originalName}\" to Pictures/WAQAS RESTORED:",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedButton(
                        onClick = {
                            onExportPhotoCopy(entry)
                            restoreConfirmEntry = null
                        },
                        modifier = Modifier.fillMaxWidth().testTag("photo_vault_export_copy_btn")
                    ) {
                        Text("Export Copy (Keep Locked in Vault)")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { restoreConfirmEntry = null }) { Text("Cancel") }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onRestorePhoto(entry)
                        restoreConfirmEntry = null
                        viewingIndex = null
                    },
                    modifier = Modifier.testTag("photo_vault_restore_move_btn")
                ) {
                    Text("Restore & Unlock")
                }
            }
        )
    }

    deleteConfirmEntry?.let { entry ->
        AlertDialog(
            onDismissRequest = { deleteConfirmEntry = null },
            containerColor = SlateContainer,
            title = { Text("Delete Private Photo?") },
            text = {
                Text(
                    "\"${entry.originalName}\" will be permanently erased from the encrypted vault. This cannot be undone.",
                    style = MaterialTheme.typography.bodySmall
                )
            },
            dismissButton = {
                TextButton(onClick = { deleteConfirmEntry = null }) { Text("Cancel") }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeletePhoto(entry)
                        deleteConfirmEntry = null
                        viewingIndex = null
                    }
                ) {
                    Text("Delete", color = ErrorRed)
                }
            }
        )
    }
}

private sealed class VaultBitmapState {
    data object Loading : VaultBitmapState()
    data class Loaded(val bitmap: ImageBitmap) : VaultBitmapState()
    data class Error(val message: String) : VaultBitmapState()
}

private suspend fun loadSampledVaultBitmap(
    vaultRepository: VaultRepository,
    entry: VaultEntry,
    maxDimensionPx: Int
): VaultBitmapState = withContext(Dispatchers.IO) {
    val result = vaultRepository.decryptPhotoBytes(entry)
    val bytes = result.getOrElse {
        return@withContext VaultBitmapState.Error(it.message ?: "Unable to decrypt photo.")
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
        return@withContext VaultBitmapState.Error("Photo data could not be decoded.")
    }
    var sample = 1
    while (bounds.outWidth / sample > maxDimensionPx || bounds.outHeight / sample > maxDimensionPx) {
        sample *= 2
    }
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    val decoded = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) }.getOrNull()
    if (decoded != null) {
        VaultBitmapState.Loaded(decoded.asImageBitmap())
    } else {
        VaultBitmapState.Error("Not enough memory to render photo.")
    }
}

@Composable
private fun VaultPhotoThumbnailTile(
    entry: VaultEntry,
    vaultRepository: VaultRepository,
    onClick: () -> Unit
) {
    var retryKey by remember(entry.id) { mutableIntStateOf(0) }
    val state by produceState<VaultBitmapState>(initialValue = VaultBitmapState.Loading, entry.id, retryKey) {
        value = VaultBitmapState.Loading
        value = loadSampledVaultBitmap(vaultRepository, entry, maxDimensionPx = 480)
    }

    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(12.dp))
            .background(SlateContainer)
            .border(1.dp, SlateOutline.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
            .clickable {
                if (state is VaultBitmapState.Error) retryKey++ else onClick()
            }
    ) {
        when (val s = state) {
            is VaultBitmapState.Loaded -> {
                Image(
                    bitmap = s.bitmap,
                    contentDescription = entry.originalName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
            is VaultBitmapState.Error -> {
                Column(
                    modifier = Modifier.align(Alignment.Center).padding(6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        Icons.Rounded.BrokenImage,
                        contentDescription = "Tap to retry",
                        tint = ErrorRed,
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        text = "Retry",
                        style = MaterialTheme.typography.labelSmall,
                        color = ErrorRed
                    )
                }
            }
            VaultBitmapState.Loading -> {
                CircularProgressIndicator(
                    color = ElectricCyan,
                    strokeWidth = 2.dp,
                    modifier = Modifier
                        .size(22.dp)
                        .align(Alignment.Center)
                )
            }
        }
        Surface(
            color = Color.Black.copy(alpha = 0.6f),
            shape = RoundedCornerShape(6.dp),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(4.dp)
        ) {
            Icon(
                Icons.Rounded.Lock,
                contentDescription = null,
                tint = ElectricCyan,
                modifier = Modifier
                    .padding(3.dp)
                    .size(12.dp)
            )
        }
    }
}

@Composable
private fun SecureDecryptedZoomablePhoto(
    entry: VaultEntry,
    vaultRepository: VaultRepository
) {
    var retryKey by remember(entry.id) { mutableIntStateOf(0) }
    val state by produceState<VaultBitmapState>(initialValue = VaultBitmapState.Loading, entry.id, retryKey) {
        value = VaultBitmapState.Loading
        value = loadSampledVaultBitmap(vaultRepository, entry, maxDimensionPx = 2048)
    }
    var scale by remember(entry.id) { mutableFloatStateOf(1f) }
    var offset by remember(entry.id) { mutableStateOf(Offset.Zero) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(entry.id) {
                detectTapGestures(
                    onDoubleTap = {
                        if (scale > 1.2f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.5f
                        }
                    }
                )
            }
            .pointerInput(entry.id) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val nextScale = (scale * zoom).coerceIn(1f, 5f)
                    scale = nextScale
                    offset = if (nextScale > 1f) offset + pan else Offset.Zero
                }
            },
        contentAlignment = Alignment.Center
    ) {
        when (val s = state) {
            is VaultBitmapState.Loaded -> {
                Image(
                    bitmap = s.bitmap,
                    contentDescription = entry.originalName,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(
                            scaleX = scale,
                            scaleY = scale,
                            translationX = offset.x,
                            translationY = offset.y
                        )
                )
            }
            is VaultBitmapState.Error -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(24.dp)
                ) {
                    Icon(
                        Icons.Rounded.BrokenImage,
                        contentDescription = null,
                        tint = ErrorRed,
                        modifier = Modifier.size(44.dp)
                    )
                    Text(
                        text = s.message,
                        color = Color.White,
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center
                    )
                    OutlinedButton(onClick = { retryKey++ }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Retry")
                    }
                }
            }
            VaultBitmapState.Loading -> {
                CircularProgressIndicator(color = ElectricCyan)
            }
        }
    }
}
