package com.example.data

import android.net.Uri
import com.example.data.db.AppDao
import com.example.data.db.MediaRecordEntity
import com.example.data.db.PlaylistEntity
import com.example.data.db.PlaylistItemEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine

class MediaRepository(
    private val scanner: MediaScanner,
    private val dao: AppDao
) {
    private val _rawVideos = MutableStateFlow<List<MediaItemModel>>(emptyList())
    private val _rawAudio = MutableStateFlow<List<MediaItemModel>>(emptyList())
    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    val allVideosFlow: Flow<List<MediaItemModel>> =
        combine(_rawVideos, dao.observeAllRecords()) { scanned, records ->
            val byUri = records.associateBy { it.uriString }
            scanned.map { item -> mergeRecord(item, byUri[item.uriString]) }
        }

    val allAudioFlow: Flow<List<MediaItemModel>> =
        combine(_rawAudio, dao.observeAllRecords()) { scanned, records ->
            val byUri = records.associateBy { it.uriString }
            scanned.map { item -> mergeRecord(item, byUri[item.uriString]) }
        }

    val recentRecordsFlow: Flow<List<MediaRecordEntity>> = dao.observeAllRecords()

    val playlistsFlow: Flow<List<PlaylistWithCount>> =
        combine(dao.observePlaylists(), dao.observeAllPlaylistItems()) { playlists, items ->
            val grouped = items.groupBy { it.playlistId }
            playlists.map { pl ->
                val list = grouped[pl.id].orEmpty()
                PlaylistWithCount(
                    id = pl.id,
                    name = pl.name,
                    createdAt = pl.createdAt,
                    itemCount = list.size,
                    itemUris = list.map { it.uriString }
                )
            }
        }

    suspend fun refreshLibrary() {
        _isScanning.value = true
        try {
            val videos = scanner.scanVideos()
            val audio = scanner.scanAudio()
            _rawVideos.value = videos
            _rawAudio.value = audio
        } finally {
            _isScanning.value = false
        }
    }

    suspend fun resolveExternalUri(uri: Uri, mimeOverride: String? = null): MediaItemModel {
        val base = scanner.buildItemFromUri(uri, mimeOverride)
        val existing = dao.getRecord(base.uriString)
        return mergeRecord(base, existing)
    }

    suspend fun getMediaDetails(item: MediaItemModel): MediaDetailsInfo = scanner.extractDetails(item)

    suspend fun savePlaybackProgress(item: MediaItemModel, positionMs: Long, durationMs: Long) {
        val now = System.currentTimeMillis()
        val existing = dao.getRecord(item.uriString)
        if (existing == null) {
            dao.upsertRecord(
                MediaRecordEntity(
                    uriString = item.uriString,
                    title = item.title,
                    fileName = item.fileName,
                    folderName = item.folderName,
                    mimeType = item.mimeType,
                    durationMs = if (durationMs > 0L) durationMs else item.durationMs,
                    sizeBytes = item.sizeBytes,
                    isVideo = item.isVideo,
                    width = item.width,
                    height = item.height,
                    lastPositionMs = positionMs.coerceAtLeast(0L),
                    lastPlayedAt = now,
                    playCount = 1
                )
            )
        } else {
            dao.updatePlaybackProgress(
                uriString = item.uriString,
                positionMs = positionMs.coerceAtLeast(0L),
                durationMs = durationMs,
                playedAt = now
            )
        }
    }

    suspend fun markPlayed(item: MediaItemModel) {
        val now = System.currentTimeMillis()
        val existing = dao.getRecord(item.uriString)
        if (existing == null) {
            dao.upsertRecord(
                MediaRecordEntity(
                    uriString = item.uriString,
                    title = item.title,
                    fileName = item.fileName,
                    folderName = item.folderName,
                    mimeType = item.mimeType,
                    durationMs = item.durationMs,
                    sizeBytes = item.sizeBytes,
                    isVideo = item.isVideo,
                    width = item.width,
                    height = item.height,
                    lastPositionMs = item.lastPositionMs,
                    lastPlayedAt = now,
                    playCount = 1
                )
            )
        } else {
            dao.upsertRecord(existing.copy(lastPlayedAt = now, playCount = existing.playCount + 1))
        }
    }

    suspend fun toggleFavorite(item: MediaItemModel) {
        val existing = dao.getRecord(item.uriString)
        val newFav = !(existing?.isFavorite ?: item.isFavorite)
        if (existing == null) {
            dao.upsertRecord(
                MediaRecordEntity(
                    uriString = item.uriString,
                    title = item.title,
                    fileName = item.fileName,
                    folderName = item.folderName,
                    mimeType = item.mimeType,
                    durationMs = item.durationMs,
                    sizeBytes = item.sizeBytes,
                    isVideo = item.isVideo,
                    width = item.width,
                    height = item.height,
                    isFavorite = newFav
                )
            )
        } else {
            dao.setFavorite(item.uriString, newFav)
        }
    }

    suspend fun setPrivate(item: MediaItemModel, isPrivate: Boolean) {
        val existing = dao.getRecord(item.uriString)
        if (existing == null) {
            dao.upsertRecord(
                MediaRecordEntity(
                    uriString = item.uriString,
                    title = item.title,
                    fileName = item.fileName,
                    folderName = item.folderName,
                    mimeType = item.mimeType,
                    durationMs = item.durationMs,
                    sizeBytes = item.sizeBytes,
                    isVideo = item.isVideo,
                    width = item.width,
                    height = item.height,
                    isPrivate = isPrivate
                )
            )
        } else {
            dao.setPrivate(item.uriString, isPrivate)
        }
    }

    suspend fun clearHistory() {
        dao.clearPlaybackHistory()
    }

    suspend fun createPlaylist(name: String): Long {
        return dao.insertPlaylist(PlaylistEntity(name = name.trim()))
    }

    suspend fun deletePlaylist(id: Long) {
        dao.deletePlaylist(id)
    }

    suspend fun renamePlaylist(id: Long, newName: String) {
        dao.renamePlaylist(id, newName.trim())
    }

    suspend fun addItemToPlaylist(playlistId: Long, item: MediaItemModel) {
        dao.insertPlaylistItem(
            PlaylistItemEntity(
                playlistId = playlistId,
                uriString = item.uriString,
                title = item.title,
                fileName = item.fileName,
                durationMs = item.durationMs,
                isVideo = item.isVideo
            )
        )
    }

    suspend fun removeItemFromPlaylist(playlistId: Long, uriString: String) {
        dao.removePlaylistItem(playlistId, uriString)
    }

    suspend fun renameMedia(item: MediaItemModel, newBaseName: String): Result<String> {
        val result = scanner.renameMedia(item, newBaseName)
        if (result.isSuccess) {
            refreshLibrary()
        }
        return result
    }

    suspend fun deleteMedia(item: MediaItemModel): Result<Unit> {
        val result = scanner.deleteMedia(item)
        if (result.isSuccess) {
            dao.deleteRecord(item.uriString)
            refreshLibrary()
        }
        return result
    }

    suspend fun onExternalDeleteSuccess(item: MediaItemModel) {
        dao.deleteRecord(item.uriString)
        refreshLibrary()
    }

    private fun mergeRecord(item: MediaItemModel, record: MediaRecordEntity?): MediaItemModel {
        if (record == null) return item
        return item.copy(
            durationMs = if (item.durationMs > 0L) item.durationMs else record.durationMs,
            lastPositionMs = record.lastPositionMs,
            lastPlayedAt = record.lastPlayedAt,
            isFavorite = record.isFavorite,
            isPrivate = record.isPrivate,
            playCount = record.playCount
        )
    }
}
