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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.R
import com.example.data.MediaItemModel
import com.example.data.MusicSortField
import com.example.data.MusicTab
import com.example.data.PlayerUiState
import com.example.data.PlaylistWithCount
import com.example.data.SortDirection
import com.example.data.formatBytes
import com.example.data.formatDuration

@Composable
fun AudioPlayerScreen(
    tracks: List<MediaItemModel>,
    playlists: List<PlaylistWithCount>,
    playerState: PlayerUiState,
    hasAudioPermission: Boolean,
    onRequestPermission: () -> Unit,
    onRefresh: () -> Unit,
    onPlayTrack: (MediaItemModel, List<MediaItemModel>) -> Unit,
    onPlayShuffled: (List<MediaItemModel>) -> Unit,
    onOpenFullPlayer: () -> Unit,
    onToggleFavorite: (MediaItemModel) -> Unit,
    onAddToQueue: (MediaItemModel) -> Unit,
    onAddToPlaylist: (MediaItemModel) -> Unit,
    onCreatePlaylist: () -> Unit,
    onDeletePlaylist: (Long) -> Unit,
    onRemoveFromPlaylist: (Long, String) -> Unit
) {
    var selectedTab by remember { mutableStateOf(MusicTab.ALL_SONGS) }
    var searchActive by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var sortField by remember { mutableStateOf(MusicSortField.TITLE) }
    var sortDir by remember { mutableStateOf(SortDirection.ASC) }
    var showSortDialog by remember { mutableStateOf(false) }

    var drillTitle by remember { mutableStateOf<String?>(null) }
    var drillType by remember { mutableStateOf<MusicTab?>(null) }
    var selectedPlaylist by remember { mutableStateOf<PlaylistWithCount?>(null) }

    if (drillTitle != null || selectedPlaylist != null) {
        BackHandler {
            drillTitle = null
            drillType = null
            selectedPlaylist = null
        }
    }

    val filteredAndSorted = remember(tracks, searchQuery, sortField, sortDir) {
        val q = searchQuery.trim()
        val filtered = if (q.isEmpty()) tracks else tracks.filter {
            it.title.contains(q, ignoreCase = true) ||
                it.artist.contains(q, ignoreCase = true) ||
                it.album.contains(q, ignoreCase = true) ||
                it.folderName.contains(q, ignoreCase = true)
        }
        val comparator = when (sortField) {
            MusicSortField.TITLE -> compareBy<MediaItemModel> { it.title.lowercase() }
            MusicSortField.ARTIST -> compareBy<MediaItemModel> { it.artist.lowercase() }
            MusicSortField.ALBUM -> compareBy<MediaItemModel> { it.album.lowercase() }
            MusicSortField.DURATION -> compareBy<MediaItemModel> { it.durationMs }
            MusicSortField.DATE -> compareBy<MediaItemModel> { it.dateModifiedSec }
            MusicSortField.SIZE -> compareBy<MediaItemModel> { it.sizeBytes }
        }
        if (sortDir == SortDirection.ASC) filtered.sortedWith(comparator)
        else filtered.sortedWith(comparator.reversed())
    }

    val recentSongs = remember(tracks) {
        tracks.filter { it.lastPlayedAt > 0L }.sortedByDescending { it.lastPlayedAt }
    }
    val favoriteSongs = remember(tracks) {
        tracks.filter { it.isFavorite }.sortedBy { it.title.lowercase() }
    }
    val artistGroups = remember(tracks) {
        tracks.groupBy { it.artist }.entries.sortedBy { it.key.lowercase() }
    }
    val albumGroups = remember(tracks) {
        tracks.groupBy { it.album }.entries.sortedBy { it.key.lowercase() }
    }
    val folderGroups = remember(tracks) {
        tracks.groupBy { it.folderName }.entries.sortedBy { it.key.lowercase() }
    }

    val activeTrack = playerState.currentItem
    val isDrillDown = drillTitle != null || selectedPlaylist != null

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // Header
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            MaterialTheme.colorScheme.surfaceContainer,
                            MaterialTheme.colorScheme.background
                        )
                    )
                )
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isDrillDown) {
                    IconButton(onClick = {
                        drillTitle = null
                        drillType = null
                        selectedPlaylist = null
                    }) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.action_back)
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = selectedPlaylist?.name ?: drillTitle ?: stringResource(R.string.music_title),
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${tracks.size} · ${stringResource(R.string.music_only_audio_badge)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                IconButton(onClick = { searchActive = !searchActive; if (!searchActive) searchQuery = "" }, modifier = Modifier.testTag("music_search_btn")) {
                    Icon(
                        if (searchActive) Icons.Rounded.Close else Icons.Rounded.Search,
                        contentDescription = stringResource(R.string.action_search)
                    )
                }
                IconButton(onClick = { showSortDialog = true }, modifier = Modifier.testTag("music_sort_btn")) {
                    Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = stringResource(R.string.action_sort))
                }
                IconButton(onClick = onRefresh, modifier = Modifier.testTag("music_refresh_btn")) {
                    Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.action_refresh))
                }
            }

            AnimatedVisibility(visible = searchActive) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.music_search_hint)) },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .testTag("music_search_input")
                )
            }

            if (!isDrillDown) {
                Spacer(modifier = Modifier.height(10.dp))
                val tabs = listOf(
                    MusicTab.ALL_SONGS to R.string.music_tab_all_songs,
                    MusicTab.ARTISTS to R.string.music_tab_artists,
                    MusicTab.ALBUMS to R.string.music_tab_albums,
                    MusicTab.FOLDERS to R.string.music_tab_folders,
                    MusicTab.PLAYLISTS to R.string.music_tab_playlists,
                    MusicTab.RECENT to R.string.music_tab_recent,
                    MusicTab.FAVORITES to R.string.music_tab_favorites
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(tabs) { (tab, labelRes) ->
                        FilterChip(
                            selected = selectedTab == tab,
                            onClick = { selectedTab = tab },
                            label = { Text(stringResource(labelRes)) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                            ),
                            modifier = Modifier.testTag("music_tab_${tab.name.lowercase()}")
                        )
                    }
                }
            }
        }

        // Now Playing Card shortcut (opens Full-Screen Music Player)
        if (activeTrack != null && !activeTrack.isVideo) {
            val dur = playerState.durationMs.coerceAtLeast(1L)
            Surface(
                onClick = onOpenFullPlayer,
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .testTag("music_now_playing_card")
            ) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TrackArtworkBox(albumArtUri = activeTrack.albumArtUri, isCurrentPlaying = playerState.isPlaying, sizeDp = 46)
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(activeTrack.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${activeTrack.artist} · ${formatDuration(playerState.positionMs)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1
                            )
                        }
                        Text(
                            stringResource(R.string.music_now_playing),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    LinearProgressIndicator(
                        progress = { (playerState.positionMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(2.5.dp),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        if (!hasAudioPermission) {
            MusicEmptyView(
                title = stringResource(R.string.music_perm_title),
                subtitle = stringResource(R.string.music_perm_desc),
                actionLabel = stringResource(R.string.music_grant_perm),
                onAction = onRequestPermission,
                modifier = Modifier.weight(1f)
            )
            return@Column
        }

        // Handle drill-downs (Artist / Album / Folder / Playlist)
        if (selectedPlaylist != null) {
            val plTracks = tracks.filter { it.uriString in selectedPlaylist!!.itemUris }
            SongListContent(
                songs = plTracks,
                activeUri = activeTrack?.uriString,
                isPlaying = playerState.isPlaying,
                onPlay = { t -> onPlayTrack(t, plTracks) },
                onShuffle = { onPlayShuffled(plTracks) },
                onFavorite = onToggleFavorite,
                onAddQueue = onAddToQueue,
                onAddPlaylist = onAddToPlaylist,
                onRemovePlaylistItem = { t -> onRemoveFromPlaylist(selectedPlaylist!!.id, t.uriString) },
                emptyTitle = selectedPlaylist!!.name,
                emptySubtitle = stringResource(R.string.music_empty_songs),
                modifier = Modifier.weight(1f)
            )
            return@Column
        }

        if (drillTitle != null && drillType != null) {
            val scoped = when (drillType) {
                MusicTab.ARTISTS -> tracks.filter { it.artist == drillTitle }
                MusicTab.ALBUMS -> tracks.filter { it.album == drillTitle }
                MusicTab.FOLDERS -> tracks.filter { it.folderName == drillTitle }
                else -> tracks
            }
            SongListContent(
                songs = scoped,
                activeUri = activeTrack?.uriString,
                isPlaying = playerState.isPlaying,
                onPlay = { t -> onPlayTrack(t, scoped) },
                onShuffle = { onPlayShuffled(scoped) },
                onFavorite = onToggleFavorite,
                onAddQueue = onAddToQueue,
                onAddPlaylist = onAddToPlaylist,
                emptyTitle = drillTitle!!,
                emptySubtitle = stringResource(R.string.music_empty_songs),
                modifier = Modifier.weight(1f)
            )
            return@Column
        }

        // Main tab views
        when (selectedTab) {
            MusicTab.ALL_SONGS -> {
                SongListContent(
                    songs = filteredAndSorted,
                    activeUri = activeTrack?.uriString,
                    isPlaying = playerState.isPlaying,
                    onPlay = { t -> onPlayTrack(t, filteredAndSorted) },
                    onShuffle = { onPlayShuffled(filteredAndSorted) },
                    onFavorite = onToggleFavorite,
                    onAddQueue = onAddToQueue,
                    onAddPlaylist = onAddToPlaylist,
                    emptyTitle = stringResource(R.string.music_title),
                    emptySubtitle = stringResource(R.string.music_empty_songs),
                    modifier = Modifier.weight(1f)
                )
            }
            MusicTab.RECENT -> {
                SongListContent(
                    songs = recentSongs,
                    activeUri = activeTrack?.uriString,
                    isPlaying = playerState.isPlaying,
                    onPlay = { t -> onPlayTrack(t, recentSongs) },
                    onShuffle = { onPlayShuffled(recentSongs) },
                    onFavorite = onToggleFavorite,
                    onAddQueue = onAddToQueue,
                    onAddPlaylist = onAddToPlaylist,
                    emptyTitle = stringResource(R.string.music_tab_recent),
                    emptySubtitle = stringResource(R.string.music_empty_recent),
                    modifier = Modifier.weight(1f)
                )
            }
            MusicTab.FAVORITES -> {
                SongListContent(
                    songs = favoriteSongs,
                    activeUri = activeTrack?.uriString,
                    isPlaying = playerState.isPlaying,
                    onPlay = { t -> onPlayTrack(t, favoriteSongs) },
                    onShuffle = { onPlayShuffled(favoriteSongs) },
                    onFavorite = onToggleFavorite,
                    onAddQueue = onAddToQueue,
                    onAddPlaylist = onAddToPlaylist,
                    emptyTitle = stringResource(R.string.music_tab_favorites),
                    emptySubtitle = stringResource(R.string.music_empty_favs),
                    modifier = Modifier.weight(1f)
                )
            }
            MusicTab.ARTISTS -> {
                GroupListContent(
                    entries = artistGroups.map { (name, items) -> Triple(name, "${items.size} songs", items.firstOrNull()?.albumArtUri) },
                    icon = Icons.Rounded.Person,
                    emptyTitle = stringResource(R.string.music_tab_artists),
                    onSelect = { name -> drillType = MusicTab.ARTISTS; drillTitle = name },
                    modifier = Modifier.weight(1f)
                )
            }
            MusicTab.ALBUMS -> {
                GroupListContent(
                    entries = albumGroups.map { (name, items) -> Triple(name, "${items.firstOrNull()?.artist ?: ""} · ${items.size} songs", items.firstOrNull()?.albumArtUri) },
                    icon = Icons.Rounded.Album,
                    emptyTitle = stringResource(R.string.music_tab_albums),
                    onSelect = { name -> drillType = MusicTab.ALBUMS; drillTitle = name },
                    modifier = Modifier.weight(1f)
                )
            }
            MusicTab.FOLDERS -> {
                GroupListContent(
                    entries = folderGroups.map { (name, items) -> Triple(name, "${items.size} audio · ${formatBytes(items.sumOf { it.sizeBytes })}", null) },
                    icon = Icons.Rounded.Folder,
                    emptyTitle = stringResource(R.string.music_tab_folders),
                    onSelect = { name -> drillType = MusicTab.FOLDERS; drillTitle = name },
                    modifier = Modifier.weight(1f)
                )
            }
            MusicTab.PLAYLISTS -> {
                Column(modifier = Modifier.weight(1f).padding(horizontal = 16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(stringResource(R.string.music_tab_playlists), style = MaterialTheme.typography.titleMedium)
                        Button(onClick = onCreatePlaylist) {
                            Icon(Icons.Rounded.Add, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.action_create_playlist))
                        }
                    }
                    if (playlists.isEmpty()) {
                        MusicEmptyView(
                            title = stringResource(R.string.music_tab_playlists),
                            subtitle = stringResource(R.string.empty_playlists),
                            actionLabel = null,
                            onAction = null,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(bottom = 100.dp)
                        ) {
                            items(playlists, key = { it.id }) { pl ->
                                Card(
                                    modifier = Modifier.fillMaxWidth().clickable { selectedPlaylist = pl },
                                    shape = RoundedCornerShape(14.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(46.dp)
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(MaterialTheme.colorScheme.primaryContainer),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(Icons.Rounded.QueueMusic, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                        }
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(pl.name, style = MaterialTheme.typography.titleSmall)
                                            Text("${pl.itemCount} items", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        IconButton(onClick = { onDeletePlaylist(pl.id) }) {
                                            Icon(Icons.Rounded.DeleteOutline, contentDescription = stringResource(R.string.action_delete), tint = MaterialTheme.colorScheme.error)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSortDialog) {
        AlertDialog(
            onDismissRequest = { showSortDialog = false },
            title = { Text(stringResource(R.string.action_sort)) },
            text = {
                Column {
                    MusicSortField.entries.forEach { option ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { sortField = option }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = sortField == option, onClick = { sortField = option })
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                when (option) {
                                    MusicSortField.TITLE -> stringResource(R.string.music_sort_title)
                                    MusicSortField.ARTIST -> stringResource(R.string.music_sort_artist)
                                    MusicSortField.ALBUM -> stringResource(R.string.music_sort_album)
                                    MusicSortField.DURATION -> stringResource(R.string.sort_duration)
                                    MusicSortField.DATE -> stringResource(R.string.sort_date)
                                    MusicSortField.SIZE -> stringResource(R.string.sort_size)
                                }
                            )
                        }
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { sortDir = SortDirection.ASC },
                            modifier = Modifier.weight(1f),
                            colors = if (sortDir == SortDirection.ASC) {
                                ButtonDefaults.outlinedButtonColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                            } else ButtonDefaults.outlinedButtonColors()
                        ) { Text(stringResource(R.string.sort_asc)) }
                        OutlinedButton(
                            onClick = { sortDir = SortDirection.DESC },
                            modifier = Modifier.weight(1f),
                            colors = if (sortDir == SortDirection.DESC) {
                                ButtonDefaults.outlinedButtonColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                            } else ButtonDefaults.outlinedButtonColors()
                        ) { Text(stringResource(R.string.sort_desc)) }
                    }
                }
            },
            confirmButton = {
                Button(onClick = { showSortDialog = false }) { Text(stringResource(R.string.action_confirm)) }
            }
        )
    }
}

@Composable
private fun SongListContent(
    songs: List<MediaItemModel>,
    activeUri: String?,
    isPlaying: Boolean,
    onPlay: (MediaItemModel) -> Unit,
    onShuffle: () -> Unit,
    onFavorite: (MediaItemModel) -> Unit,
    onAddQueue: (MediaItemModel) -> Unit,
    onAddPlaylist: (MediaItemModel) -> Unit,
    onRemovePlaylistItem: ((MediaItemModel) -> Unit)? = null,
    emptyTitle: String,
    emptySubtitle: String,
    modifier: Modifier = Modifier
) {
    if (songs.isEmpty()) {
        MusicEmptyView(title = emptyTitle, subtitle = emptySubtitle, actionLabel = null, onAction = null, modifier = modifier)
        return
    }
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 100.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item(key = "play_all_row") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(onClick = { onPlay(songs.first()) }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.music_play_all))
                }
                OutlinedButton(onClick = onShuffle, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.Shuffle, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.music_shuffle))
                }
            }
        }
        items(songs, key = { it.id }) { song ->
            val isCurrent = activeUri == song.uriString
            var menuOpen by remember { mutableStateOf(false) }

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { onPlay(song) }
                    .testTag("song_row_${song.id}"),
                color = if (isCurrent) {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
                } else {
                    MaterialTheme.colorScheme.surfaceContainerLow
                },
                shape = RoundedCornerShape(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TrackArtworkBox(
                        albumArtUri = song.albumArtUri,
                        isCurrentPlaying = isCurrent && isPlaying,
                        sizeDp = 50
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = song.title,
                            style = MaterialTheme.typography.titleSmall,
                            color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${song.artist} · ${song.album}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${song.extension} · ${formatDuration(song.durationMs)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
                        )
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Rounded.MoreVert, contentDescription = "Options")
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_favorite)) },
                                leadingIcon = {
                                    Icon(
                                        if (song.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                        contentDescription = null,
                                        tint = if (song.isFavorite) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurface
                                    )
                                },
                                onClick = { menuOpen = false; onFavorite(song) }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_add_queue)) },
                                leadingIcon = { Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = null) },
                                onClick = { menuOpen = false; onAddQueue(song) }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_add_playlist)) },
                                leadingIcon = { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = null) },
                                onClick = { menuOpen = false; onAddPlaylist(song) }
                            )
                            if (onRemovePlaylistItem != null) {
                                DropdownMenuItem(
                                    text = { Text("Remove from playlist", color = MaterialTheme.colorScheme.error) },
                                    leadingIcon = { Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                                    onClick = { menuOpen = false; onRemovePlaylistItem(song) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupListContent(
    entries: List<Triple<String, String, String?>>,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    emptyTitle: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (entries.isEmpty()) {
        MusicEmptyView(
            title = emptyTitle,
            subtitle = stringResource(R.string.music_empty_songs),
            actionLabel = null,
            onAction = null,
            modifier = modifier
        )
        return
    }
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 100.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(entries, key = { it.first }) { (title, subtitle, artUri) ->
            Card(
                modifier = Modifier.fillMaxWidth().clickable { onSelect(title) },
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val context = LocalContext.current
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        if (!artUri.isNullOrBlank()) {
                            AsyncImage(
                                model = ImageRequest.Builder(context).data(artUri).crossfade(true).build(),
                                contentDescription = title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackArtworkBox(albumArtUri: String?, isCurrentPlaying: Boolean, sizeDp: Int) {
    val context = LocalContext.current
    Box(
        modifier = Modifier
            .size(sizeDp.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center
    ) {
        if (!albumArtUri.isNullOrBlank()) {
            AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(albumArtUri)
                    .crossfade(true)
                    .build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = if (isCurrentPlaying) Icons.Rounded.GraphicEq else Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun MusicEmptyView(
    title: String,
    subtitle: String,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Surface(
            modifier = Modifier.size(80.dp),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Audiotrack, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp))
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(modifier = Modifier.height(6.dp))
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (actionLabel != null && onAction != null) {
            Spacer(modifier = Modifier.height(16.dp))
            Button(onClick = onAction) { Text(actionLabel) }
        }
    }
}
