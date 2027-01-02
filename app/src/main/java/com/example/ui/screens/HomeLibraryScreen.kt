package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.AppSettings
import com.example.data.MediaItemModel
import com.example.data.MediaTab
import com.example.data.PlaylistWithCount
import com.example.data.formatDuration
import com.example.ui.LibraryUiState
import com.example.ui.components.IllustratedEmptyState
import com.example.ui.components.VideoGridCard
import com.example.ui.components.VideoListRow
import com.example.ui.components.VideoThumbnail

@Composable
fun HomeLibraryScreen(
    uiState: LibraryUiState,
    settings: AppSettings,
    allVideos: List<MediaItemModel>,
    continueWatching: List<MediaItemModel>,
    recentVideos: List<MediaItemModel>,
    favoriteVideos: List<MediaItemModel>,
    playlists: List<PlaylistWithCount>,
    isScanning: Boolean,
    isExpandedScreen: Boolean,
    onSelectTab: (MediaTab) -> Unit,
    onSearchToggle: (Boolean) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onOpenSort: () -> Unit,
    onToggleLayout: () -> Unit,
    onRefresh: () -> Unit,
    onOpenFilePicker: () -> Unit,
    onOpenPhotoGallery: () -> Unit,
    onOpenCameraRecorder: () -> Unit = {},
    onOpenEditor: () -> Unit = {},
    onOpenWallpapers: () -> Unit = {},
    isCameraRecordingActive: Boolean = false,
    onOpenPrivateFolder: () -> Unit,
    onOpenSettings: () -> Unit = {},
    onOpenFolders: () -> Unit = {},
    onRequestPermission: () -> Unit,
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
    onCreatePlaylist: () -> Unit,
    onOpenPlaylist: (PlaylistWithCount?) -> Unit,
    onDeletePlaylist: (Long) -> Unit,
    onRemoveFromPlaylist: (Long, String) -> Unit,
    getScrollPosition: (String) -> Pair<Int, Int> = { 0 to 0 },
    onSaveScrollPosition: (String, Int, Int) -> Unit = { _, _, _ -> }
) {
    val activePlaylist = uiState.selectedPlaylist
    if (activePlaylist != null) {
        BackHandler { onOpenPlaylist(null) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // Brand Header
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.surfaceContainer,
                            MaterialTheme.colorScheme.background
                        )
                    )
                )
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (activePlaylist != null) {
                        IconButton(onClick = { onOpenPlaylist(null) }) {
                            Icon(
                                Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = stringResource(R.string.action_back)
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = activePlaylist?.name ?: stringResource(R.string.brand_full_name),
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (activePlaylist != null) {
                                "${activePlaylist.itemCount} items"
                            } else {
                                stringResource(R.string.brand_tagline)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(
                        onClick = { onSearchToggle(!uiState.isSearchActive) },
                        modifier = Modifier.testTag("search_toggle_btn")
                    ) {
                        Icon(
                            imageVector = if (uiState.isSearchActive) Icons.Rounded.Close else Icons.Rounded.Search,
                            contentDescription = stringResource(R.string.action_search)
                        )
                    }
                    IconButton(
                        onClick = onOpenFilePicker,
                        modifier = Modifier.testTag("open_external_file_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FolderOpen,
                            contentDescription = stringResource(R.string.action_open_file)
                        )
                    }
                    IconButton(onClick = onOpenPrivateFolder, modifier = Modifier.testTag("open_private_folder_btn")) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = stringResource(R.string.section_private_folder)
                        )
                    }
                    IconButton(onClick = onOpenSettings, modifier = Modifier.testTag("open_settings_btn")) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = stringResource(R.string.nav_settings)
                        )
                    }
                    IconButton(onClick = onRefresh, modifier = Modifier.testTag("refresh_btn")) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.action_refresh)
                        )
                    }
                }

                AnimatedVisibility(visible = uiState.isSearchActive) {
                    OutlinedTextField(
                        value = uiState.searchQuery,
                        onValueChange = onSearchQueryChange,
                        singleLine = true,
                        placeholder = { Text(stringResource(R.string.action_search)) },
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                        trailingIcon = {
                            if (uiState.searchQuery.isNotEmpty()) {
                                IconButton(onClick = { onSearchQueryChange("") }) {
                                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.action_clear_search))
                                }
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp)
                            .testTag("search_input")
                    )
                }

                if (activePlaylist == null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    // Separate Photos Gallery & Camera Recorder quick-launch cards
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            onClick = onOpenPhotoGallery,
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_open_photo_gallery_btn")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PhotoLibrary,
                                        contentDescription = stringResource(R.string.gallery_title),
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.gallery_button_short),
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = stringResource(R.string.gallery_only_photos_badge),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        Surface(
                            onClick = onOpenCameraRecorder,
                            shape = RoundedCornerShape(14.dp),
                            color = if (isCameraRecordingActive) {
                                MaterialTheme.colorScheme.errorContainer
                            } else {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_open_camera_recorder_btn")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            if (isCameraRecordingActive) {
                                                MaterialTheme.colorScheme.error.copy(alpha = 0.25f)
                                            } else {
                                                MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)
                                            }
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Videocam,
                                        contentDescription = stringResource(R.string.camera_title),
                                        tint = if (isCameraRecordingActive) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.primary
                                        },
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.nav_camera),
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                        color = if (isCameraRecordingActive) {
                                            MaterialTheme.colorScheme.onErrorContainer
                                        } else {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = if (isCameraRecordingActive) {
                                            "REC ACTIVE"
                                        } else {
                                            stringResource(R.string.camera_subtitle)
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isCameraRecordingActive) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.primary
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        onClick = onOpenEditor,
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.72f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("home_open_studio_editor_btn")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.AutoFixHigh,
                                    contentDescription = stringResource(R.string.editor_title),
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.editor_title),
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "Video · Photo · Audio · Trim · Filters · Music · Text",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        onClick = onOpenWallpapers,
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.78f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("home_open_wallpapers_btn")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Wallpaper,
                                    contentDescription = stringResource(R.string.wallpapers_title),
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.wallpapers_title),
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "Cars · Samsung · iPhone · Flowers · Home & Lock Screen",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val tabs = listOf(
                            MediaTab.ALL_VIDEOS to R.string.tab_all_videos,
                            MediaTab.CONTINUE_WATCHING to R.string.tab_continue,
                            MediaTab.RECENT to R.string.tab_recent,
                            MediaTab.FAVORITES to R.string.tab_favorites,
                            MediaTab.PLAYLISTS to R.string.tab_playlists
                        )
                        items(tabs) { (tab, labelRes) ->
                            FilterChip(
                                selected = uiState.selectedTab == tab,
                                onClick = { onSelectTab(tab) },
                                label = { Text(stringResource(labelRes)) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                                ),
                                modifier = Modifier.testTag("tab_${tab.name.lowercase()}")
                            )
                        }
                        item {
                            FilterChip(
                                selected = false,
                                onClick = onOpenFolders,
                                label = { Text(stringResource(R.string.nav_folders)) },
                                modifier = Modifier.testTag("home_open_folders_chip")
                            )
                        }
                    }
                }
            }
        }

        if (isScanning) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.primary
            )
        }

        // Permission prompt card if media permission not granted
        if (!uiState.hasMediaPermission && activePlaylist == null) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.VideoLibrary,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = stringResource(R.string.perm_title),
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.perm_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onRequestPermission,
                            modifier = Modifier.testTag("grant_permission_btn")
                        ) {
                            Text(stringResource(R.string.action_grant_permission))
                        }
                        OutlinedButton(onClick = onOpenFilePicker) {
                            Text(stringResource(R.string.action_open_file))
                        }
                    }
                }
            }
        }

        // Playlist drill-down
        if (activePlaylist != null) {
            val playlistVideos = allVideos.filter { it.uriString in activePlaylist.itemUris }
            if (playlistVideos.isEmpty()) {
                IllustratedEmptyState(
                    title = activePlaylist.name,
                    subtitle = stringResource(R.string.empty_playlists),
                    modifier = Modifier.weight(1f)
                )
            } else {
                val plKey = "playlist_${activePlaylist.id}"
                val plListState = remember(plKey) {
                    val saved = getScrollPosition(plKey)
                    LazyListState(saved.first, saved.second)
                }
                DisposableEffect(plListState, plKey) {
                    onDispose {
                        onSaveScrollPosition(
                            plKey,
                            plListState.firstVisibleItemIndex,
                            plListState.firstVisibleItemScrollOffset
                        )
                    }
                }
                LazyColumn(
                    state = plListState,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(playlistVideos, key = { it.id }) { item ->
                        VideoListRow(
                            item = item,
                            onClick = {
                                onSaveScrollPosition(
                                    plKey,
                                    plListState.firstVisibleItemIndex,
                                    plListState.firstVisibleItemScrollOffset
                                )
                                onPlayVideo(item, playlistVideos)
                            },
                            onFavoriteClick = { onToggleFavorite(item) },
                            onShareClick = { onShare(item) },
                            onRenameClick = { onRename(item) },
                            onDeleteClick = { onRemoveFromPlaylist(activePlaylist.id, item.uriString) },
                            onInfoClick = { onInfo(item) },
                            onAddPlaylistClick = { onAddPlaylist(item) },
                            onAddQueueClick = { onAddQueue(item) },
                            onPlayAudioClick = {
                                onSaveScrollPosition(
                                    plKey,
                                    plListState.firstVisibleItemIndex,
                                    plListState.firstVisibleItemScrollOffset
                                )
                                onPlayAudio(item, playlistVideos)
                            },
                            onTogglePrivateClick = { onMovePrivate(item) }
                        )
                    }
                }
            }
            return@Column
        }

        // Playlists tab
        if (uiState.selectedTab == MediaTab.PLAYLISTS) {
            Column(modifier = Modifier.weight(1f).padding(horizontal = 16.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        stringResource(R.string.section_playlists),
                        style = MaterialTheme.typography.titleMedium
                    )
                    Button(
                        onClick = onCreatePlaylist,
                        modifier = Modifier.testTag("create_playlist_btn")
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.action_create_playlist))
                    }
                }
                if (playlists.isEmpty()) {
                    IllustratedEmptyState(
                        title = stringResource(R.string.section_playlists),
                        subtitle = stringResource(R.string.empty_playlists),
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 100.dp)
                    ) {
                        items(playlists, key = { it.id }) { pl ->
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenPlaylist(pl) },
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
                                            .size(48.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(MaterialTheme.colorScheme.primaryContainer),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            Icons.AutoMirrored.Rounded.QueueMusic,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(14.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(pl.name, style = MaterialTheme.typography.titleMedium)
                                        Text(
                                            "${pl.itemCount} items",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(onClick = { onDeletePlaylist(pl.id) }) {
                                        Icon(
                                            Icons.Rounded.DeleteOutline,
                                            contentDescription = stringResource(R.string.action_delete),
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            return@Column
        }

        // Video list resolution based on tab
        val displayedVideos = when (uiState.selectedTab) {
            MediaTab.ALL_VIDEOS -> allVideos
            MediaTab.CONTINUE_WATCHING -> continueWatching
            MediaTab.RECENT -> recentVideos
            MediaTab.FAVORITES -> favoriteVideos
            MediaTab.PLAYLISTS -> emptyList()
        }

        // Toolbar row (count + sort + grid/list toggle)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${displayedVideos.size} videos",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onOpenSort, modifier = Modifier.testTag("sort_btn")) {
                Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = stringResource(R.string.action_sort))
            }
            IconButton(onClick = onToggleLayout, modifier = Modifier.testTag("layout_toggle_btn")) {
                Icon(
                    imageVector = if (settings.isGridLayout) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView,
                    contentDescription = "Toggle layout"
                )
            }
        }

        if (displayedVideos.isEmpty()) {
            val emptyTitle = when (uiState.selectedTab) {
                MediaTab.FAVORITES -> stringResource(R.string.section_favorites)
                MediaTab.RECENT -> stringResource(R.string.section_recent_videos)
                MediaTab.CONTINUE_WATCHING -> stringResource(R.string.section_continue_watching)
                else -> stringResource(R.string.empty_videos_title)
            }
            val emptyDesc = when {
                uiState.searchQuery.isNotBlank() -> stringResource(R.string.empty_search)
                uiState.selectedTab == MediaTab.FAVORITES -> stringResource(R.string.empty_favorites)
                uiState.selectedTab == MediaTab.RECENT -> stringResource(R.string.empty_recent)
                else -> stringResource(R.string.empty_videos_desc)
            }
            IllustratedEmptyState(
                title = emptyTitle,
                subtitle = emptyDesc,
                actionLabel = if (uiState.selectedTab == MediaTab.ALL_VIDEOS) stringResource(R.string.action_open_file) else null,
                onActionClick = if (uiState.selectedTab == MediaTab.ALL_VIDEOS) onOpenFilePicker else null,
                modifier = Modifier.weight(1f)
            )
        } else if (settings.isGridLayout || isExpandedScreen) {
            val columns = if (isExpandedScreen) 3 else 2
            val gridKey = "home_grid_${uiState.selectedTab.name}"
            val gridState = remember(gridKey) {
                val saved = getScrollPosition(gridKey)
                LazyGridState(saved.first, saved.second)
            }
            DisposableEffect(gridState, gridKey) {
                onDispose {
                    onSaveScrollPosition(
                        gridKey,
                        gridState.firstVisibleItemIndex,
                        gridState.firstVisibleItemScrollOffset
                    )
                }
            }
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(columns),
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 100.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(displayedVideos, key = { it.id }) { item ->
                    VideoGridCard(
                        item = item,
                        onClick = {
                            onSaveScrollPosition(
                                gridKey,
                                gridState.firstVisibleItemIndex,
                                gridState.firstVisibleItemScrollOffset
                            )
                            onPlayVideo(item, displayedVideos)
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
                                gridKey,
                                gridState.firstVisibleItemIndex,
                                gridState.firstVisibleItemScrollOffset
                            )
                            onPlayAudio(item, displayedVideos)
                        },
                        onTogglePrivateClick = { onMovePrivate(item) }
                    )
                }
            }
        } else {
            val listKey = "home_list_${uiState.selectedTab.name}"
            val listState = remember(listKey) {
                val saved = getScrollPosition(listKey)
                LazyListState(saved.first, saved.second)
            }
            DisposableEffect(listState, listKey) {
                onDispose {
                    onSaveScrollPosition(
                        listKey,
                        listState.firstVisibleItemIndex,
                        listState.firstVisibleItemScrollOffset
                    )
                }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 100.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Continue Watching horizontal carousel inside All Videos tab
                if (uiState.selectedTab == MediaTab.ALL_VIDEOS && continueWatching.isNotEmpty() && uiState.searchQuery.isBlank()) {
                    item(key = "continue_carousel") {
                        Column(modifier = Modifier.padding(bottom = 8.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(bottom = 8.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.History,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.section_continue_watching),
                                    style = MaterialTheme.typography.titleMedium
                                )
                            }
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(continueWatching.take(10), key = { "cw_${it.id}" }) { item ->
                                    Column(
                                        modifier = Modifier
                                            .width(176.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                            .clickable {
                                                val cwQueue = if (continueWatching.size > 1) {
                                                    continueWatching
                                                } else if (displayedVideos.any { it.uriString == item.uriString }) {
                                                    displayedVideos
                                                } else {
                                                    listOf(item) + displayedVideos
                                                }
                                                onPlayVideo(item, cwQueue)
                                            }
                                    ) {
                                        Box {
                                            VideoThumbnail(
                                                uriString = item.uriString,
                                                durationMs = item.durationMs,
                                                resolutionLabel = item.resolutionLabel,
                                                extension = item.extension,
                                                progressFraction = item.progressFraction,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .aspectRatio(16f / 9f)
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .size(34.dp)
                                                    .align(Alignment.Center)
                                                    .clip(RoundedCornerShape(50))
                                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    Icons.Rounded.PlayArrow,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.onPrimary,
                                                    modifier = Modifier.size(20.dp)
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Text(
                                            text = item.title,
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "Resume ${formatDuration(item.lastPositionMs)}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                items(displayedVideos, key = { it.id }) { item ->
                    VideoListRow(
                        item = item,
                        onClick = {
                            onSaveScrollPosition(
                                listKey,
                                listState.firstVisibleItemIndex,
                                listState.firstVisibleItemScrollOffset
                            )
                            onPlayVideo(item, displayedVideos)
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
                                listKey,
                                listState.firstVisibleItemIndex,
                                listState.firstVisibleItemScrollOffset
                            )
                            onPlayAudio(item, displayedVideos)
                        },
                        onTogglePrivateClick = { onMovePrivate(item) }
                    )
                }
            }
        }
    }
}
