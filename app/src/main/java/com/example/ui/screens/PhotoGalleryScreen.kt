package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
import com.example.data.GalleryTab
import com.example.data.PhotoAlbum
import com.example.data.PhotoItem
import com.example.ui.PhotoGalleryUiState
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PhotoGalleryScreen(
    uiState: PhotoGalleryUiState,
    allPhotos: List<PhotoItem>,
    favoritePhotos: List<PhotoItem>,
    albums: List<PhotoAlbum>,
    isScanning: Boolean,
    onCloseGallery: () -> Unit,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit = {},
    onRefresh: () -> Unit,
    onSelectTab: (GalleryTab) -> Unit,
    onOpenAlbum: (PhotoAlbum?) -> Unit,
    onPhotoClick: (List<PhotoItem>, Int) -> Unit,
    onPhotoLongClick: (PhotoItem) -> Unit,
    onSelectAll: (List<PhotoItem>) -> Unit,
    onClearSelection: () -> Unit,
    onSharePhotos: (List<PhotoItem>) -> Unit,
    onFavoriteSelected: (List<PhotoItem>) -> Unit,
    onRequestDelete: (List<PhotoItem>) -> Unit,
    onConfirmDelete: () -> Unit,
    onDismissDelete: () -> Unit,
    onClearToast: () -> Unit
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val todayLabel = stringResource(R.string.gallery_today)
    val yesterdayLabel = stringResource(R.string.gallery_yesterday)

    val activeAlbum = uiState.selectedAlbum
    val visiblePhotos = remember(uiState.selectedTab, activeAlbum, allPhotos, favoritePhotos) {
        when {
            activeAlbum != null -> allPhotos.filter { it.albumName == activeAlbum.name }
            uiState.selectedTab == GalleryTab.FAVORITES -> favoritePhotos
            else -> allPhotos
        }
    }

    val selectedPhotos = remember(uiState.selectedUris, visiblePhotos) {
        visiblePhotos.filter { it.uriString in uiState.selectedUris }
    }

    val groupedByDate = remember(visiblePhotos, todayLabel, yesterdayLabel) {
        groupPhotosByDate(visiblePhotos, todayLabel, yesterdayLabel)
    }

    BackHandler {
        when {
            uiState.isMultiSelectActive -> onClearSelection()
            activeAlbum != null -> onOpenAlbum(null)
            else -> onCloseGallery()
        }
    }

    LaunchedEffect(uiState.toastMessage) {
        val msg = uiState.toastMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            onClearToast()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets.safeDrawing,
        containerColor = MaterialTheme.colorScheme.background
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Top bar (switches cleanly to contextual multi-select bar)
            if (uiState.isMultiSelectActive) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onClearSelection, modifier = Modifier.testTag("gallery_clear_select")) {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.action_close),
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        Text(
                            text = stringResource(R.string.gallery_selected_count, selectedPhotos.size),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { onSelectAll(visiblePhotos) }, modifier = Modifier.testTag("gallery_select_all")) {
                            Icon(
                                Icons.Rounded.SelectAll,
                                contentDescription = stringResource(R.string.gallery_select_all),
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        IconButton(onClick = { onFavoriteSelected(selectedPhotos) }) {
                            Icon(
                                Icons.Rounded.FavoriteBorder,
                                contentDescription = stringResource(R.string.action_favorite),
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        IconButton(onClick = { onSharePhotos(selectedPhotos) }) {
                            Icon(
                                Icons.Rounded.Share,
                                contentDescription = stringResource(R.string.action_share),
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        IconButton(onClick = { onRequestDelete(selectedPhotos) }) {
                            Icon(
                                Icons.Rounded.DeleteOutline,
                                contentDescription = stringResource(R.string.action_delete),
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            } else {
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
                        .padding(horizontal = 8.dp, vertical = 8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = {
                                if (activeAlbum != null) onOpenAlbum(null) else onCloseGallery()
                            },
                            modifier = Modifier.testTag("gallery_back_btn")
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = stringResource(R.string.action_back)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = activeAlbum?.name ?: stringResource(R.string.gallery_title),
                                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (activeAlbum != null) {
                                    "${activeAlbum.photoCount} photos"
                                } else {
                                    "${allPhotos.size} · ${stringResource(R.string.gallery_only_photos_badge)}"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        IconButton(onClick = onRefresh, modifier = Modifier.testTag("gallery_refresh_btn")) {
                            Icon(
                                Icons.Rounded.Refresh,
                                contentDescription = stringResource(R.string.action_refresh)
                            )
                        }
                    }

                    if (activeAlbum == null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val tabs = listOf(
                                GalleryTab.PHOTOS to R.string.gallery_tab_photos,
                                GalleryTab.ALBUMS to R.string.gallery_tab_albums,
                                GalleryTab.FAVORITES to R.string.gallery_tab_favorites
                            )
                            tabs.forEach { (tab, labelRes) ->
                                FilterChip(
                                    selected = uiState.selectedTab == tab,
                                    onClick = { onSelectTab(tab) },
                                    label = { Text(stringResource(labelRes)) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                                    ),
                                    modifier = Modifier.testTag("gallery_tab_${tab.name.lowercase()}")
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

            // Permission prompt card when neither full nor partial photo access is granted
            if (!uiState.hasPhotoPermission) {
                GalleryEmptyOrPermissionView(
                    title = stringResource(R.string.gallery_perm_title),
                    subtitle = stringResource(R.string.gallery_perm_desc),
                    actionLabel = stringResource(R.string.gallery_grant_permission),
                    onAction = onRequestPermission,
                    secondaryLabel = stringResource(R.string.gallery_open_settings),
                    onSecondaryAction = onOpenSettings,
                    modifier = Modifier.weight(1f)
                )
                return@Column
            }

            // Android 14–16 Limited Access banner (so users immediately know why all mobile photos aren't visible)
            if (uiState.isPartialAccess && visiblePhotos.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("gallery_partial_access_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.gallery_partial_banner),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onOpenSettings,
                            modifier = Modifier.testTag("gallery_partial_allow_all_btn")
                        ) {
                            Text(
                                text = stringResource(R.string.gallery_allow_all),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold)
                            )
                        }
                    }
                }
            }

            // ALBUMS TAB (separate Albums section highlighting Camera, Screenshots, Downloads, WhatsApp Images)
            if (activeAlbum == null && uiState.selectedTab == GalleryTab.ALBUMS) {
                if (albums.isEmpty()) {
                    if (uiState.isPartialAccess) {
                        GalleryEmptyOrPermissionView(
                            title = stringResource(R.string.gallery_partial_title),
                            subtitle = stringResource(R.string.gallery_partial_desc),
                            actionLabel = stringResource(R.string.gallery_allow_all),
                            onAction = onRequestPermission,
                            secondaryLabel = stringResource(R.string.gallery_open_settings),
                            onSecondaryAction = onOpenSettings,
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        GalleryEmptyOrPermissionView(
                            title = stringResource(R.string.gallery_tab_albums),
                            subtitle = stringResource(R.string.gallery_empty_albums),
                            actionLabel = stringResource(R.string.action_refresh),
                            onAction = onRefresh,
                            modifier = Modifier.weight(1f)
                        )
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(albums, key = { "${it.name}_${it.path}" }) { album ->
                            AlbumGridCard(
                                album = album,
                                onClick = { onOpenAlbum(album) }
                            )
                        }
                    }
                }
                return@Column
            }

            // PHOTOS / FAVORITES / ALBUM DRILL-DOWN (3-column grid grouped by date)
            if (visiblePhotos.isEmpty()) {
                when {
                    uiState.isPartialAccess && uiState.selectedTab != GalleryTab.FAVORITES -> {
                        GalleryEmptyOrPermissionView(
                            title = stringResource(R.string.gallery_partial_title),
                            subtitle = stringResource(R.string.gallery_partial_desc),
                            actionLabel = stringResource(R.string.gallery_allow_all),
                            onAction = onRequestPermission,
                            secondaryLabel = stringResource(R.string.gallery_open_settings),
                            onSecondaryAction = onOpenSettings,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    uiState.selectedTab == GalleryTab.FAVORITES -> {
                        GalleryEmptyOrPermissionView(
                            title = stringResource(R.string.gallery_tab_favorites),
                            subtitle = stringResource(R.string.gallery_empty_favorites),
                            actionLabel = null,
                            onAction = null,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    else -> {
                        GalleryEmptyOrPermissionView(
                            title = stringResource(R.string.gallery_empty_title),
                            subtitle = stringResource(R.string.gallery_empty_desc),
                            actionLabel = stringResource(R.string.action_refresh),
                            onAction = onRefresh,
                            secondaryLabel = stringResource(R.string.gallery_open_settings),
                            onSecondaryAction = onOpenSettings,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("photo_gallery_grid"),
                    contentPadding = PaddingValues(horizontal = 3.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    groupedByDate.forEach { (dateLabel, datePhotos) ->
                        item(
                            key = "hdr_$dateLabel",
                            span = { GridItemSpan(3) }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = dateLabel,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onBackground
                                )
                                Text(
                                    text = "${datePhotos.size}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        items(datePhotos, key = { it.id }) { photo ->
                            val isSelected = photo.uriString in uiState.selectedUris
                            val flatIndex = visiblePhotos.indexOfFirst { it.id == photo.id }
                            PhotoGridTile(
                                photo = photo,
                                isSelected = isSelected,
                                isMultiSelectMode = uiState.isMultiSelectActive,
                                onClick = {
                                    if (uiState.isMultiSelectActive) {
                                        onPhotoLongClick(photo)
                                    } else if (flatIndex >= 0) {
                                        onPhotoClick(visiblePhotos, flatIndex)
                                    }
                                },
                                onLongClick = { onPhotoLongClick(photo) }
                            )
                        }
                    }

                    item(span = { GridItemSpan(3) }) {
                        Spacer(modifier = Modifier.height(24.dp))
                    }
                }
            }
        }
    }

    if (uiState.showDeleteDialog && uiState.pendingDeletePhotos.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = onDismissDelete,
            title = { Text(stringResource(R.string.gallery_delete_title)) },
            text = {
                Text(
                    "${uiState.pendingDeletePhotos.size} photo(s)\n\n${stringResource(R.string.gallery_delete_msg)}"
                )
            },
            confirmButton = {
                Button(
                    onClick = onConfirmDelete,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(stringResource(R.string.action_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissDelete) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PhotoGridTile(
    photo: PhotoItem,
    isSelected: Boolean,
    isMultiSelectMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val context = LocalContext.current
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(3.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .then(
                if (isSelected) {
                    Modifier.border(2.5.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(3.dp))
                } else {
                    Modifier
                }
            )
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .testTag("photo_tile_${photo.id}")
    ) {
        AsyncImage(
            model = ImageRequest.Builder(context)
                .data(photo.uri)
                .size(360)
                .crossfade(true)
                .build(),
            contentDescription = photo.displayName,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .padding(if (isSelected) 3.dp else 0.dp)
        )

        if (isSelected) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.22f))
            )
        }

        if (photo.extension == "GIF") {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.72f))
                    .padding(horizontal = 5.dp, vertical = 1.dp)
            ) {
                Text("GIF", style = MaterialTheme.typography.labelSmall, color = Color.White)
            }
        }

        if (photo.isFavorite && !isMultiSelectMode) {
            Icon(
                imageVector = Icons.Rounded.Favorite,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(5.dp)
                    .size(16.dp)
            )
        }

        if (isMultiSelectMode) {
            Icon(
                imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                contentDescription = null,
                tint = if (isSelected) MaterialTheme.colorScheme.primary else Color.White,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(5.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(if (isSelected) MaterialTheme.colorScheme.onPrimary else Color.Black.copy(alpha = 0.35f))
            )
        }
    }
}

@Composable
private fun AlbumGridCard(
    album: PhotoAlbum,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val badgeIcon = when (album.name) {
        "Camera" -> Icons.Rounded.CameraAlt
        "Screenshots" -> Icons.Rounded.Screenshot
        "Downloads" -> Icons.Rounded.Download
        else -> Icons.Rounded.Folder
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag("album_card_${album.name}"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            ) {
                if (!album.coverUri.isNullOrBlank()) {
                    AsyncImage(
                        model = ImageRequest.Builder(context)
                            .data(album.coverUri)
                            .size(480)
                            .crossfade(true)
                            .build(),
                        contentDescription = album.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Image,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .size(42.dp)
                            .align(Alignment.Center)
                    )
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.Black.copy(alpha = 0.65f))
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    Icon(
                        imageVector = badgeIcon,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                Text(
                    text = album.name,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${album.photoCount} photos",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun GalleryEmptyOrPermissionView(
    title: String,
    subtitle: String,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    secondaryLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Surface(
            modifier = Modifier.size(84.dp),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.PhotoLibrary,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(42.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(18.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        if (actionLabel != null && onAction != null) {
            Spacer(modifier = Modifier.height(18.dp))
            Button(
                onClick = onAction,
                modifier = Modifier.testTag("gallery_empty_action_btn")
            ) {
                Text(actionLabel)
            }
        }
        if (secondaryLabel != null && onSecondaryAction != null) {
            Spacer(modifier = Modifier.height(6.dp))
            TextButton(
                onClick = onSecondaryAction,
                modifier = Modifier.testTag("gallery_open_settings_btn")
            ) {
                Text(secondaryLabel)
            }
        }
    }
}

private fun groupPhotosByDate(
    photos: List<PhotoItem>,
    todayLabel: String,
    yesterdayLabel: String
): List<Pair<String, List<PhotoItem>>> {
    if (photos.isEmpty()) return emptyList()
    val dateFormat = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())
    val todayCal = Calendar.getInstance()
    val yesterdayCal = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
    val itemCal = Calendar.getInstance()

    val grouped = LinkedHashMap<String, MutableList<PhotoItem>>()
    for (photo in photos) {
        val ts = photo.effectiveTimestampMs
        val key = if (ts <= 0L) {
            "Other"
        } else {
            itemCal.timeInMillis = ts
            when {
                isSameDay(itemCal, todayCal) -> todayLabel
                isSameDay(itemCal, yesterdayCal) -> yesterdayLabel
                else -> dateFormat.format(Date(ts))
            }
        }
        grouped.getOrPut(key) { mutableListOf() }.add(photo)
    }
    return grouped.entries.map { it.key to it.value }
}

private fun isSameDay(a: Calendar, b: Calendar): Boolean {
    return a.get(Calendar.YEAR) == b.get(Calendar.YEAR) &&
        a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
}
