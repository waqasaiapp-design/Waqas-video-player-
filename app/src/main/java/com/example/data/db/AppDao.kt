package com.example.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface AppDao {
    @Query("SELECT * FROM media_records")
    fun observeAllRecords(): Flow<List<MediaRecordEntity>>

    @Query("SELECT * FROM media_records WHERE uriString = :uriString LIMIT 1")
    suspend fun getRecord(uriString: String): MediaRecordEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRecord(record: MediaRecordEntity)

    @Query("UPDATE media_records SET lastPositionMs = :positionMs, lastPlayedAt = :playedAt, durationMs = CASE WHEN :durationMs > 0 THEN :durationMs ELSE durationMs END WHERE uriString = :uriString")
    suspend fun updatePlaybackProgress(uriString: String, positionMs: Long, durationMs: Long, playedAt: Long)

    @Query("UPDATE media_records SET isFavorite = :favorite WHERE uriString = :uriString")
    suspend fun setFavorite(uriString: String, favorite: Boolean)

    @Query("UPDATE media_records SET isPrivate = :isPrivate WHERE uriString = :uriString")
    suspend fun setPrivate(uriString: String, isPrivate: Boolean)

    @Query("UPDATE media_records SET lastPositionMs = 0, lastPlayedAt = 0, playCount = 0")
    suspend fun clearPlaybackHistory()

    @Query("DELETE FROM media_records WHERE uriString = :uriString")
    suspend fun deleteRecord(uriString: String)

    // Playlists
    @Query("SELECT * FROM playlists ORDER BY createdAt DESC")
    fun observePlaylists(): Flow<List<PlaylistEntity>>

    @Query("SELECT * FROM playlist_items ORDER BY addedAt ASC")
    fun observeAllPlaylistItems(): Flow<List<PlaylistItemEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylist(playlist: PlaylistEntity): Long

    @Query("DELETE FROM playlists WHERE id = :playlistId")
    suspend fun deletePlaylist(playlistId: Long)

    @Query("UPDATE playlists SET name = :newName WHERE id = :playlistId")
    suspend fun renamePlaylist(playlistId: Long, newName: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylistItem(item: PlaylistItemEntity)

    @Query("DELETE FROM playlist_items WHERE playlistId = :playlistId AND uriString = :uriString")
    suspend fun removePlaylistItem(playlistId: Long, uriString: String)

    // Photo favorites (strictly separated from videos)
    @Query("SELECT uriString FROM photo_favorites")
    fun observeFavoritePhotoUris(): Flow<List<String>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addPhotoFavorite(entity: PhotoFavoriteEntity)

    @Query("DELETE FROM photo_favorites WHERE uriString = :uriString")
    suspend fun removePhotoFavorite(uriString: String)

    // Transfer history (Zapya-style Share system)
    @Query("SELECT * FROM transfer_history ORDER BY timestampMs DESC")
    fun observeTransferHistory(): Flow<List<TransferHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTransferHistory(entry: TransferHistoryEntity): Long

    @Query("DELETE FROM transfer_history WHERE id = :id")
    suspend fun deleteTransferHistory(id: Long)

    @Query("DELETE FROM transfer_history")
    suspend fun clearTransferHistory()

    // Video Downloader
    @Query("SELECT * FROM downloads ORDER BY createdAtMs DESC")
    fun observeDownloads(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads ORDER BY createdAtMs ASC")
    suspend fun getAllDownloads(): List<DownloadEntity>

    @Query("SELECT * FROM downloads WHERE id = :id LIMIT 1")
    suspend fun getDownload(id: String): DownloadEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDownload(entity: DownloadEntity)

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun deleteDownload(id: String)

    @Query("DELETE FROM downloads WHERE status IN ('COMPLETED', 'FAILED', 'CANCELLED')")
    suspend fun clearFinishedDownloads()
}


