package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.FolderGroup
import com.example.data.MediaItemModel
import com.example.data.formatBytes
import com.example.ui.components.IllustratedEmptyState
import com.example.ui.components.VideoListRow

@Composable
fun FoldersScreen(
    folders: List<FolderGroup>,
    allVideos: List<MediaItemModel>,
    selectedFolder: FolderGroup?,
    onSelectFolder: (FolderGroup?) -> Unit,
    onOpenFilePicker: () -> Unit,
    onPlayVideo: (MediaItemModel, List<MediaItemModel>) -> Unit,
    onToggleFavorite: (MediaItemModel) -> Unit,
    onShare: (MediaItemModel) -> Unit,
    onRename: (MediaItemModel) -> Unit,
    onDelete: (MediaItemModel) -> Unit,
    onInfo: (MediaItemModel) -> Unit,
    onAddPlaylist: (MediaItemModel) -> Unit,
    onAddQueue: (MediaItemModel) -> Unit,
    onPlayAudio: (MediaItemModel, List<MediaItemModel>) -> Unit,
    onMovePrivate: (MediaItemModel) -> Unit,
    getScrollPosition: (String) -> Pair<Int, Int> = { 0 to 0 },
    onSaveScrollPosition: (String, Int, Int) -> Unit = { _, _, _ -> },
    onBack: () -> Unit = {}
) {
    if (selectedFolder != null) {
        BackHandler { onSelectFolder(null) }
    } else {
        BackHandler { onBack() }
    }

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
            IconButton(
                onClick = { if (selectedFolder != null) onSelectFolder(null) else onBack() },
                modifier = Modifier.testTag("folders_back_btn")
            ) {
                Icon(
                    Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.action_back)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = selectedFolder?.name ?: stringResource(R.string.section_folders),
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = selectedFolder?.path ?: "${folders.size} folders",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onOpenFilePicker, modifier = Modifier.testTag("folder_open_saf_btn")) {
                Icon(Icons.Rounded.FolderOpen, contentDescription = stringResource(R.string.action_open_file))
            }
        }

        if (selectedFolder != null) {
            val folderVideos = allVideos.filter { it.folderName == selectedFolder.name }
            if (folderVideos.isEmpty()) {
                IllustratedEmptyState(
                    title = stringResource(R.string.empty_videos_title),
                    subtitle = stringResource(R.string.empty_videos_desc),
                    modifier = Modifier.weight(1f)
                )
            } else {
                val folderKey = "folder_${selectedFolder.path}_${selectedFolder.name}"
                val folderListState = remember(folderKey) {
                    val saved = getScrollPosition(folderKey)
                    LazyListState(saved.first, saved.second)
                }
                DisposableEffect(folderListState, folderKey) {
                    onDispose {
                        onSaveScrollPosition(
                            folderKey,
                            folderListState.firstVisibleItemIndex,
                            folderListState.firstVisibleItemScrollOffset
                        )
                    }
                }
                LazyColumn(
                    state = folderListState,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 100.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(folderVideos, key = { it.id }) { item ->
                        VideoListRow(
                            item = item,
                            onClick = {
                                onSaveScrollPosition(
                                    folderKey,
                                    folderListState.firstVisibleItemIndex,
                                    folderListState.firstVisibleItemScrollOffset
                                )
                                onPlayVideo(item, folderVideos)
                            },
                            onFavoriteClick = { onToggleFavorite(item) },
                            onShareClick = { onShare(item) },
                            onRenameClick = { onRename(item) },
                            onDeleteClick = { onDelete(item) },
                            onInfoClick = { onInfo(item) },
                            onAddPlaylistClick = { onAddPlaylist(item) },
                            onAddQueueClick = { onAddQueue(item) },
                            onPlayAudioClick = {
                                onSaveScrollPosition(
                                    folderKey,
                                    folderListState.firstVisibleItemIndex,
                                    folderListState.firstVisibleItemScrollOffset
                                )
                                onPlayAudio(item, folderVideos)
                            },
                            onTogglePrivateClick = { onMovePrivate(item) }
                        )
                    }
                }
            }
        } else if (folders.isEmpty()) {
            IllustratedEmptyState(
                title = stringResource(R.string.section_folders),
                subtitle = stringResource(R.string.empty_videos_desc),
                actionLabel = stringResource(R.string.action_open_file),
                onActionClick = onOpenFilePicker,
                modifier = Modifier.weight(1f)
            )
        } else {
            val rootKey = "folders_root"
            val rootListState = remember(rootKey) {
                val saved = getScrollPosition(rootKey)
                LazyListState(saved.first, saved.second)
            }
            DisposableEffect(rootListState, rootKey) {
                onDispose {
                    onSaveScrollPosition(
                        rootKey,
                        rootListState.firstVisibleItemIndex,
                        rootListState.firstVisibleItemScrollOffset
                    )
                }
            }
            LazyColumn(
                state = rootListState,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 100.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(folders, key = { "${it.name}_${it.path}" }) { folder ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable {
                                onSaveScrollPosition(
                                    rootKey,
                                    rootListState.firstVisibleItemIndex,
                                    rootListState.firstVisibleItemScrollOffset
                                )
                                onSelectFolder(folder)
                            }
                            .testTag("folder_card_${folder.name}"),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(54.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Folder,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(30.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = folder.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "${folder.itemCount} videos · ${formatBytes(folder.totalSizeBytes)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}
