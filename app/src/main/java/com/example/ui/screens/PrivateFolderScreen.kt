package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.MediaItemModel
import com.example.ui.components.IllustratedEmptyState
import com.example.ui.components.VideoListRow
import kotlinx.coroutines.launch

@Composable
fun PrivateFolderScreen(
    hasPin: Boolean,
    isUnlocked: Boolean,
    privateVideos: List<MediaItemModel>,
    onSavePin: (String) -> Unit,
    onVerifyPin: suspend (String) -> Boolean,
    onLockFolder: () -> Unit,
    onPlayVideo: (MediaItemModel, List<MediaItemModel>) -> Unit,
    onToggleFavorite: (MediaItemModel) -> Unit,
    onShare: (MediaItemModel) -> Unit,
    onRename: (MediaItemModel) -> Unit,
    onDelete: (MediaItemModel) -> Unit,
    onInfo: (MediaItemModel) -> Unit,
    onAddPlaylist: (MediaItemModel) -> Unit,
    onAddQueue: (MediaItemModel) -> Unit,
    onPlayAudio: (MediaItemModel, List<MediaItemModel>) -> Unit,
    onRestore: (MediaItemModel) -> Unit,
    onBack: () -> Unit = {}
) {
    BackHandler(onBack = onBack)
    var changingPin by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("private_back_btn")) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.action_back)
                )
            }
            Icon(
                imageVector = if (isUnlocked) Icons.Rounded.LockOpen else Icons.Rounded.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.section_private_folder),
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                modifier = Modifier.weight(1f)
            )
            if (isUnlocked && !changingPin) {
                OutlinedButton(
                    onClick = { changingPin = true },
                    modifier = Modifier.padding(end = 4.dp)
                ) {
                    Text(stringResource(R.string.private_change_pin), style = MaterialTheme.typography.labelSmall)
                }
                IconButton(onClick = onLockFolder, modifier = Modifier.testTag("lock_private_btn")) {
                    Icon(Icons.Rounded.Lock, contentDescription = "Lock")
                }
            }
        }

        // Honest privacy disclaimer (no false encryption claims!)
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.35f)
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.Top
            ) {
                Icon(
                    Icons.Rounded.Shield,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = stringResource(R.string.private_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        if (!isUnlocked || changingPin) {
            PinKeypadView(
                isSetupMode = !hasPin || changingPin,
                onSetupComplete = { newPin ->
                    onSavePin(newPin)
                    changingPin = false
                },
                onVerify = onVerifyPin,
                modifier = Modifier.weight(1f)
            )
        } else if (privateVideos.isEmpty()) {
            IllustratedEmptyState(
                title = stringResource(R.string.section_private_folder),
                subtitle = stringResource(R.string.empty_private),
                modifier = Modifier.weight(1f)
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 100.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(privateVideos, key = { it.id }) { item ->
                    VideoListRow(
                        item = item,
                        onClick = { onPlayVideo(item, privateVideos) },
                        onFavoriteClick = { onToggleFavorite(item) },
                        onShareClick = { onShare(item) },
                        onRenameClick = { onRename(item) },
                        onDeleteClick = { onDelete(item) },
                        onInfoClick = { onInfo(item) },
                        onAddPlaylistClick = { onAddPlaylist(item) },
                        onAddQueueClick = { onAddQueue(item) },
                        onPlayAudioClick = { onPlayAudio(item, privateVideos) },
                        onTogglePrivateClick = { onRestore(item) }
                    )
                }
            }
        }
    }
}

@Composable
private fun PinKeypadView(
    isSetupMode: Boolean,
    onSetupComplete: (String) -> Unit,
    onVerify: suspend (String) -> Boolean,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    var entered by remember { mutableStateOf("") }
    var firstPin by remember { mutableStateOf<String?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }

    val wrongPinMsg = stringResource(R.string.private_wrong_pin)
    val mismatchMsg = stringResource(R.string.private_mismatch_pin)

    val title = if (isSetupMode) {
        stringResource(R.string.private_setup_title)
    } else {
        stringResource(R.string.private_enter_title)
    }
    val subtitle = when {
        isSetupMode && firstPin == null -> stringResource(R.string.private_setup_subtitle)
        isSetupMode && firstPin != null -> stringResource(R.string.private_confirm_subtitle)
        else -> ""
    }

    fun handleDigit(digit: String) {
        if (entered.length >= 4) return
        errorText = null
        val updated = entered + digit
        entered = updated
        if (updated.length == 4) {
            if (isSetupMode) {
                val first = firstPin
                if (first == null) {
                    firstPin = updated
                    entered = ""
                } else if (first == updated) {
                    onSetupComplete(updated)
                } else {
                    errorText = mismatchMsg
                    firstPin = null
                    entered = ""
                }
            } else {
                scope.launch {
                    val ok = onVerify(updated)
                    if (!ok) {
                        errorText = wrongPinMsg
                        entered = ""
                    }
                }
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center
        )
        if (subtitle.isNotBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
        Spacer(modifier = Modifier.height(22.dp))

        // 4 PIN dots
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            repeat(4) { idx ->
                val filled = idx < entered.length
                Box(
                    modifier = Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(
                            if (filled) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceContainerHigh
                        )
                        .border(
                            1.5.dp,
                            if (filled) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.outline,
                            CircleShape
                        )
                )
            }
        }

        if (errorText != null) {
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = errorText!!,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }

        Spacer(modifier = Modifier.height(28.dp))

        val rows = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf("", "0", "DEL")
        )
        rows.forEach { row ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                modifier = Modifier.padding(vertical = 8.dp)
            ) {
                row.forEach { key ->
                    when (key) {
                        "" -> Spacer(modifier = Modifier.size(68.dp))
                        "DEL" -> {
                            Box(
                                modifier = Modifier
                                    .size(68.dp)
                                    .clip(CircleShape)
                                    .clickable { if (entered.isNotEmpty()) entered = entered.dropLast(1) }
                                    .testTag("pin_backspace"),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Rounded.Backspace,
                                    contentDescription = "Backspace",
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                        else -> {
                            Surface(
                                modifier = Modifier
                                    .size(68.dp)
                                    .clip(CircleShape)
                                    .clickable { handleDigit(key) }
                                    .testTag("pin_key_$key"),
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = key,
                                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
