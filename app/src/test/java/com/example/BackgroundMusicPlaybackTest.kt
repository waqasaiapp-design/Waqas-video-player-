package com.example

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.graphics.Bitmap
import android.graphics.drawable.VectorDrawable
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.MediaItemModel
import com.example.data.MediaRepository
import com.example.data.MediaScanner
import com.example.data.RepeatModeOption
import com.example.data.SettingsDataStore
import com.example.data.db.AppDatabase
import com.example.player.MusicArtworkLoader
import com.example.player.PlaybackController
import com.example.player.PlaybackService
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BackgroundMusicPlaybackTest {

    private lateinit var app: Application
    private lateinit var db: AppDatabase
    private lateinit var settingsStore: SettingsDataStore
    private lateinit var repository: MediaRepository

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        settingsStore = SettingsDataStore(app)
        repository = MediaRepository(MediaScanner(app), db.appDao())
        PlaybackService.onServiceReady = null
        PlaybackService.onResumptionRequested = null
        PlaybackService.stopCallback = null
        MusicArtworkLoader.clearCache()
    }

    @After
    fun tearDown() {
        PlaybackService.onServiceReady = null
        PlaybackService.onResumptionRequested = null
        PlaybackService.stopCallback = null
        PlaybackService.activeService = null
        PlaybackService.activePlayer = null
        db.close()
    }

    @Test
    fun `music notification icon is a valid monochrome vector drawable`() {
        val drawable = ContextCompat.getDrawable(app, R.drawable.ic_notif_music)
        assertNotNull("ic_notif_music drawable must exist", drawable)
        assertTrue(
            "Media notification smallIcon must be a VectorDrawable (got ${drawable?.javaClass?.simpleName})",
            drawable is VectorDrawable
        )
    }

    @Test
    fun `PlaybackService initializes single player session and public low-importance channel`() {
        var readyPlayer: ExoPlayer? = null
        PlaybackService.onServiceReady = { readyPlayer = it }

        val controller = Robolectric.buildService(PlaybackService::class.java).create()
        val service = controller.get()

        assertNotNull("activeService must be registered", PlaybackService.activeService)
        assertTrue(PlaybackService.activeService === service)
        assertNotNull("activePlayer must be registered", PlaybackService.activePlayer)
        assertTrue("onServiceReady must fire with activePlayer", readyPlayer === PlaybackService.activePlayer)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = app.getSystemService(NotificationManager::class.java)
            val channel = nm.getNotificationChannel(PlaybackService.CHANNEL_ID)
            assertNotNull("Playback notification channel must exist", channel)
            assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
            assertEquals(Notification.VISIBILITY_PUBLIC, channel.lockscreenVisibility)
        }

        val session = service.onGetSession(
            androidx.media3.session.MediaSession.ControllerInfo.createTestOnlyControllerInfo(
                "com.android.systemui",
                1000,
                1000,
                1,
                1,
                false,
                android.os.Bundle.EMPTY
            )
        )
        assertNotNull("MediaSession must be returned for SystemUI / lock screen", session)

        controller.destroy()
        assertNull("activePlayer must clear after destroy", PlaybackService.activePlayer)
        assertNull("activeService must clear after destroy", PlaybackService.activeService)
    }

    @Test
    fun `lock-screen Previous and Next indices always advance to actual tracks`() {
        assertEquals(C.INDEX_UNSET, PlaybackService.computePreviousTrackIndex(0, 0, C.INDEX_UNSET))
        assertEquals(0, PlaybackService.computePreviousTrackIndex(0, 1, C.INDEX_UNSET))
        assertEquals(1, PlaybackService.computePreviousTrackIndex(2, 3, C.INDEX_UNSET))
        assertEquals(2, PlaybackService.computePreviousTrackIndex(0, 3, C.INDEX_UNSET))
        assertEquals(0, PlaybackService.computePreviousTrackIndex(2, 3, 0))

        assertEquals(C.INDEX_UNSET, PlaybackService.computeNextTrackIndex(0, 0, C.INDEX_UNSET))
        assertEquals(0, PlaybackService.computeNextTrackIndex(0, 1, C.INDEX_UNSET))
        assertEquals(1, PlaybackService.computeNextTrackIndex(0, 3, C.INDEX_UNSET))
        assertEquals(0, PlaybackService.computeNextTrackIndex(2, 3, C.INDEX_UNSET))
        assertEquals(1, PlaybackService.computeNextTrackIndex(2, 3, 1))
    }

    @Test
    fun `ForwardingPlayer controls actual Previous Next Play and Pause on ExoPlayer`() {
        val exo = ExoPlayer.Builder(app).build()
        try {
            val tracks = listOf("song_1", "song_2", "song_3").mapIndexed { idx, id ->
                MediaItem.Builder()
                    .setMediaId(id)
                    .setUri("file:///sdcard/Music/$id.mp3")
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle("Song ${idx + 1}")
                            .setArtist("Artist ${idx + 1}")
                            .build()
                    )
                    .build()
            }
            exo.setMediaItems(tracks, /* startIndex = */ 1, /* startPositionMs = */ 10_000L)
            val lockScreenPlayer = PlaybackService.createLockScreenForwardingPlayer(exo)

            assertTrue(lockScreenPlayer.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS))
            assertTrue(lockScreenPlayer.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM))
            assertTrue(lockScreenPlayer.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
            assertTrue(lockScreenPlayer.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM))
            assertTrue(lockScreenPlayer.hasPreviousMediaItem())
            assertTrue(lockScreenPlayer.hasNextMediaItem())

            // Play & Pause control real playback state
            lockScreenPlayer.play()
            assertTrue("play() must enable playWhenReady", exo.playWhenReady)
            lockScreenPlayer.pause()
            assertFalse("pause() must disable playWhenReady", exo.playWhenReady)

            // Previous jumps to actual previous song (index 1 -> 0) instead of restarting track 1
            lockScreenPlayer.seekToPrevious()
            assertEquals("Previous must move from index 1 to 0", 0, exo.currentMediaItemIndex)
            assertTrue("Previous must resume playback", exo.playWhenReady)

            // Previous from index 0 wraps to last song (index 2)
            lockScreenPlayer.seekToPrevious()
            assertEquals("Previous at index 0 must wrap to last song", 2, exo.currentMediaItemIndex)

            // Next from last song wraps to first song (index 0)
            lockScreenPlayer.seekToNext()
            assertEquals("Next at last index must wrap to 0", 0, exo.currentMediaItemIndex)

            // Next moves to actual next song (index 0 -> 1)
            lockScreenPlayer.seekToNext()
            assertEquals("Next at index 0 must move to 1", 1, exo.currentMediaItemIndex)
        } finally {
            exo.release()
        }
    }

    @Test
    fun `PlaybackService onTaskRemoved keeps running when actively playing and stops when paused`() {
        val controller = Robolectric.buildService(PlaybackService::class.java).create()
        val service = controller.get()

        // Empty/paused -> stops self cleanly
        service.onTaskRemoved(null)
        assertTrue("Empty/paused service should stop on task removal", Shadows.shadowOf(service).isStoppedBySelf)
        controller.destroy()

        // Create fresh instance with an active queued item playing
        val controller2 = Robolectric.buildService(PlaybackService::class.java).create()
        val service2 = controller2.get()
        val player2 = PlaybackService.activePlayer!!
        player2.setMediaItem(
            MediaItem.Builder()
                .setMediaId("s1")
                .setUri("file:///sdcard/Music/s1.mp3")
                .build()
        )
        player2.playWhenReady = true
        service2.onTaskRemoved(null)
        assertFalse(
            "Playing music service must stay alive when app is minimized/removed from recents",
            Shadows.shadowOf(service2).isStoppedBySelf
        )

        controller2.destroy()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    @Test
    fun `MusicArtworkLoader scales large artwork and provides fallback disc art bytes`() {
        val bigBitmap = Bitmap.createBitmap(1200, 900, Bitmap.Config.ARGB_8888)
        val scaledBytes = MusicArtworkLoader.bitmapToJpegBytes(bigBitmap)
        bigBitmap.recycle()

        assertTrue("Scaled artwork JPEG bytes must not be empty", scaledBytes.isNotEmpty())
        val decoded = android.graphics.BitmapFactory.decodeByteArray(scaledBytes, 0, scaledBytes.size)
        assertNotNull(decoded)
        assertTrue("Artwork width must be capped at 512px", decoded.width <= 512)
        assertTrue("Artwork height must be capped at 512px", decoded.height <= 512)
        decoded.recycle()

        val fallbackBytes = MusicArtworkLoader.getDefaultArtworkBytes(app)
        assertNotNull("Default album artwork bytes should exist for lock screen fallback", fallbackBytes)
        assertTrue(fallbackBytes!!.isNotEmpty())
    }

    @Test
    fun `SettingsDataStore and PlaybackController persist and restore queue position shuffle and repeat`() = runBlocking {
        assertEquals(Player.REPEAT_MODE_OFF, PlaybackController.toExoRepeatMode(RepeatModeOption.OFF))
        assertEquals(Player.REPEAT_MODE_ALL, PlaybackController.toExoRepeatMode(RepeatModeOption.ALL))
        assertEquals(Player.REPEAT_MODE_ONE, PlaybackController.toExoRepeatMode(RepeatModeOption.ONE))
        assertEquals(RepeatModeOption.OFF, PlaybackController.fromExoRepeatMode(Player.REPEAT_MODE_OFF))
        assertEquals(RepeatModeOption.ALL, PlaybackController.fromExoRepeatMode(Player.REPEAT_MODE_ALL))
        assertEquals(RepeatModeOption.ONE, PlaybackController.fromExoRepeatMode(Player.REPEAT_MODE_ONE))

        val song1 = sampleAudio("1", "Track One", "Artist A", 180_000L)
        val song2 = sampleAudio("2", "Track Two", "Artist B", 210_000L)
        settingsStore.saveMusicSession(
            lastUri = song2.uriString,
            positionMs = 45_000L,
            queueUris = listOf(song1.uriString, song2.uriString)
        )
        settingsStore.setMusicShuffle(true)
        settingsStore.setMusicRepeat(RepeatModeOption.ALL)

        val saved = settingsStore.getSavedMusicState()
        assertEquals(song2.uriString, saved.lastUri)
        assertEquals(45_000L, saved.lastPositionMs)
        assertEquals(listOf(song1.uriString, song2.uriString), saved.queueUris)
        assertTrue(saved.shuffleEnabled)
        assertEquals(RepeatModeOption.ALL, saved.repeatMode)

        val pc = PlaybackController(app, repository, settingsStore)
        try {
            pc.restoreLastMusicSessionIfIdle(listOf(song1, song2))
            val state = pc.uiState.value
            assertEquals(song2.uriString, state.currentItem?.uriString)
            assertEquals(1, state.currentIndex)
            assertEquals(2, state.queue.size)
            assertEquals(45_000L, state.positionMs)
            assertTrue(state.isAudioOnlyMode)
            assertFalse("Restored session should start paused until user presses Play", state.isPlaying)
            assertTrue(state.shuffleEnabled)
            assertEquals(RepeatModeOption.ALL, state.repeatMode)
        } finally {
            pc.releaseAll()
        }
    }

    @Test
    fun `first play binds PlayerView and emits activeExoPlayer once PlaybackService becomes ready`() {
        PlaybackService.activePlayer = null
        PlaybackService.activeService = null
        val componentName = android.content.ComponentName(app, PlaybackService::class.java)
        Shadows.shadowOf(app).declareComponentUnbindable(componentName)

        val pc = PlaybackController(app, repository, settingsStore)
        val playerView = androidx.media3.ui.PlayerView(app)
        val livePlayer = ExoPlayer.Builder(app).build()
        try {
            assertNull("Before service starts, activeExoPlayer is null", pc.activeExoPlayer.value)

            // Simulate VideoPlayerScreen mounting PlayerView before PlaybackService binds
            pc.attachExoPlayerView(playerView)
            assertNull("PlayerView has no player yet before service starts", playerView.player)

            // Simulate PlaybackService completing initialization asynchronously on first play
            PlaybackService.activePlayer = livePlayer
            PlaybackService.onServiceReady?.invoke(livePlayer)
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

            assertTrue(
                "activeExoPlayer StateFlow must emit live ExoPlayer as soon as service is ready",
                pc.activeExoPlayer.value === livePlayer
            )
            assertTrue(
                "Already-attached PlayerView must immediately receive live ExoPlayer on first play",
                playerView.player === livePlayer
            )

            // A newly attached PlayerView (e.g. mini player) also binds immediately
            val miniPlayerView = androidx.media3.ui.PlayerView(app)
            pc.attachExoPlayerView(miniPlayerView)
            assertTrue(miniPlayerView.player === livePlayer)
        } finally {
            pc.releaseAll()
            livePlayer.release()
            PlaybackService.activePlayer = null
            PlaybackService.activeService = null
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun `lock-screen Previous and Next switch videos via queue and single-item fallback callbacks`() {
        val exo = ExoPlayer.Builder(app).build()
        try {
            val videoItems = listOf("vid_1", "vid_2", "vid_3").mapIndexed { idx, id ->
                MediaItem.Builder()
                    .setMediaId("content://media/external/video/media/$id")
                    .setUri("file:///sdcard/Download/$id.mp4")
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle("Video ${idx + 1}")
                            .setArtist("Download")
                            .setMediaType(MediaMetadata.MEDIA_TYPE_VIDEO)
                            .build()
                    )
                    .build()
            }

            // 1. Multi-item video queue (matches fixed executeExoStart)
            exo.setMediaItems(videoItems, /* startIndex = */ 1, /* startPositionMs = */ 8_000L)
            val lockPlayer = PlaybackService.createLockScreenForwardingPlayer(exo)
            lockPlayer.seekToNext()
            assertEquals("Lock-screen Next must advance video 2 -> video 3", 2, exo.currentMediaItemIndex)
            lockPlayer.seekToPrevious()
            assertEquals("Lock-screen Previous must jump video 3 -> video 2", 1, exo.currentMediaItemIndex)
            lockPlayer.seekToPrevious()
            assertEquals("Lock-screen Previous must jump video 2 -> video 1", 0, exo.currentMediaItemIndex)

            // 2. Single-item ExoPlayer fallback delegates to PlaybackController skip callbacks
            var prevCalled = 0
            var nextCalled = 0
            PlaybackService.onSkipPreviousRequested = { prevCalled++; true }
            PlaybackService.onSkipNextRequested = { nextCalled++; true }
            exo.setMediaItem(videoItems.first(), 8_000L)
            lockPlayer.seekToNext()
            lockPlayer.seekToPrevious()
            assertEquals("Single-item lock-screen Next must delegate to callback", 1, nextCalled)
            assertEquals("Single-item lock-screen Previous must delegate to callback", 1, prevCalled)
        } finally {
            PlaybackService.onSkipPreviousRequested = null
            PlaybackService.onSkipNextRequested = null
            exo.release()
        }
    }

    private fun sampleAudio(id: String, title: String, artist: String, durationMs: Long) = MediaItemModel(
        id = id,
        uriString = "content://media/external/audio/media/$id",
        title = title,
        fileName = "$title.mp3",
        folderName = "Music",
        folderPath = "/storage/emulated/0/Music",
        mimeType = "audio/mpeg",
        durationMs = durationMs,
        sizeBytes = 5_000_000L,
        dateAddedSec = 1000L,
        dateModifiedSec = 1000L,
        isVideo = false,
        artist = artist,
        album = "Test Album"
    )
}
