package com.example.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "media_records")
data class MediaRecordEntity(
    @PrimaryKey val uriString: String,
    val title: String,
    val fileName: String,
    val folderName: String,
    val mimeType: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val isVideo: Boolean,
    val width: Int = 0,
    val height: Int = 0,
    val lastPositionMs: Long = 0L,
    val lastPlayedAt: Long = 0L,
    val isFavorite: Boolean = false,
    val isPrivate: Boolean = false,
    val playCount: Int = 0
)

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "playlist_items",
    primaryKeys = ["playlistId", "uriString"],
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("playlistId")]
)
data class PlaylistItemEntity(
    val playlistId: Long,
    val uriString: String,
    val title: String,
    val fileName: String,
    val durationMs: Long,
    val isVideo: Boolean,
    val addedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "photo_favorites")
data class PhotoFavoriteEntity(
    @PrimaryKey val uriString: String,
    val addedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "transfer_history")
data class TransferHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val transferId: String,
    val direction: String, // SEND or RECEIVE
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val transferredBytes: Long,
    val peerName: String,
    val transport: String,
    val status: String, // COMPLETED, FAILED, CANCELLED, PAUSED
    val sha256: String,
    val savedPath: String,
    val speedBytesPerSec: Long,
    val timestampMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey val id: String,
    val sourceUrl: String,
    val originalPageUrl: String,
    val platform: String, // DIRECT, YOUTUBE, TIKTOK, FACEBOOK, INSTAGRAM, OTHER
    val fileName: String,
    val mimeType: String,
    val formatLabel: String,
    val qualityLabel: String,
    val isAudioOnly: Boolean,
    val saveLocation: String, // MOVIES or DOWNLOADS
    val totalBytes: Long,
    val downloadedBytes: Long,
    val supportsRangeResume: Boolean,
    val status: String, // QUEUED, DOWNLOADING, PAUSED, COMPLETED, FAILED, CANCELLED
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long = -1L,
    val savedUriString: String = "",
    val savedAbsolutePath: String = "",
    val errorMessage: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
)


