package com.example.player

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.example.MainActivity
import com.example.R
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Single authoritative Media3 [MediaSessionService] for background music playback,
 * lock-screen controls, notification shade controls, and Bluetooth/headset integration.
 *
 * - Owns the sole [ExoPlayer] instance for Media3 playback (prevents duplicate services/players).
 * - Uses [DefaultMediaNotificationProvider] with a monochrome vector smallIcon and a dedicated
 *   low-importance playback channel compatible with Android 14, 15, and 16.
 * - Uses [ForwardingPlayer] so Previous and Next on the lock screen, notification panel, and
 *   Bluetooth headphones always jump to the actual previous/next song in the active queue.
 * - Keeps playback running when minimized, closed from foreground, or when the screen is locked
 *   via `foregroundServiceType="mediaPlayback"` and `WAKE_MODE_LOCAL`.
 * - Handles audio focus (calls/ducking) and noisy audio (Bluetooth disconnect/headset unplug).
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private var exoPlayer: ExoPlayer? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()

        val notificationProvider = DefaultMediaNotificationProvider.Builder(this)
            .setChannelId(CHANNEL_ID)
            .setChannelName(R.string.notif_channel_playback)
            .setNotificationId(PLAYBACK_NOTIF_ID)
            .build()
            .apply {
                setSmallIcon(R.drawable.ic_notif_music)
            }
        setMediaNotificationProvider(notificationProvider)

        val renderersFactory = DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)

        val extractorsFactory = androidx.media3.extractor.DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setConstantBitrateSeekingAlwaysEnabled(true)
            .setTsExtractorFlags(
                androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                    androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory.FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS or
                    androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
            )

        val mediaSourceFactory = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(this, extractorsFactory)

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val player = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setSeekBackIncrementMs(10_000L)
            .setSeekForwardIncrementMs(10_000L)
            .build()

        val sessionPlayer = createLockScreenForwardingPlayer(player)

        val sessionActivityPendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_MUSIC_PLAYER, true)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val sessionCallback = object : MediaSession.Callback {
            override fun onAddMediaItems(
                mediaSession: MediaSession,
                controller: MediaSession.ControllerInfo,
                mediaItems: MutableList<MediaItem>
            ): ListenableFuture<MutableList<MediaItem>> {
                val resolved = mediaItems.map { item ->
                    if (item.localConfiguration?.uri != null) {
                        item
                    } else if (item.mediaId.isNotBlank()) {
                        item.buildUpon().setUri(Uri.parse(item.mediaId)).build()
                    } else {
                        item
                    }
                }.toMutableList()
                return Futures.immediateFuture(resolved)
            }

            override fun onPlaybackResumption(
                mediaSession: MediaSession,
                controller: MediaSession.ControllerInfo
            ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                val resumed = onResumptionRequested?.invoke()
                if (resumed != null && resumed.mediaItems.isNotEmpty()) {
                    return Futures.immediateFuture(resumed)
                }
                return super.onPlaybackResumption(mediaSession, controller)
            }
        }

        // Prevent duplicate MediaSession crashes if Android restarts PlaybackService while a stale instance exists
        val previous = activeService
        if (previous != null && previous !== this) {
            previous.releaseSessionResources()
        }

        mediaSession = MediaSession.Builder(this, sessionPlayer)
            .setId(SESSION_ID)
            .setSessionActivity(sessionActivityPendingIntent)
            .setCallback(sessionCallback)
            .build()

        exoPlayer = player
        activePlayer = player
        activeService = this
        onServiceReady?.invoke(player)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    fun updateAudioContentType(isMusic: Boolean) {
        val player = exoPlayer ?: return
        val contentType = if (isMusic) C.AUDIO_CONTENT_TYPE_MUSIC else C.AUDIO_CONTENT_TYPE_MOVIE
        val attrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(contentType)
            .build()
        runCatching { player.setAudioAttributes(attrs, /* handleAudioFocus = */ true) }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = exoPlayer
        val shouldKeepPlaying = player != null &&
            player.playWhenReady &&
            player.mediaItemCount > 0 &&
            player.playbackState != Player.STATE_ENDED
        if (!shouldKeepPlaying) {
            stopSelf()
        }
    }

    private fun releaseSessionResources() {
        mediaSession?.run { release() }
        mediaSession = null
        exoPlayer?.release()
        exoPlayer = null
        if (activeService === this) {
            activePlayer = null
            activeService = null
        }
    }

    override fun onDestroy() {
        onServiceReady = null
        onSkipPreviousRequested = null
        onSkipNextRequested = null
        releaseSessionResources()
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                val manager = getSystemService(NotificationManager::class.java)
                if (manager?.getNotificationChannel(CHANNEL_ID) == null) {
                    val channel = NotificationChannel(
                        CHANNEL_ID,
                        getString(R.string.notif_channel_playback),
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = getString(R.string.notif_channel_desc)
                        setShowBadge(false)
                        enableVibration(false)
                        setSound(null, null)
                        lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                    }
                    manager?.createNotificationChannel(channel)
                }
            }.onFailure { err ->
                Log.w(TAG, "Notification channel init skipped: ${err.message}")
            }
        }
    }

    fun startForegroundForLibVlc(title: String, isPlaying: Boolean) {
        ensureNotificationChannel()
        val openIntent = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_MUSIC_PLAYER, true)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            11,
            Intent(this, PlaybackService::class.java).setAction(ACTION_STOP_PLAYBACK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif_music)
            .setContentTitle(title)
            .setContentText(if (isPlaying) "Playing" else "Paused")
            .setContentIntent(openIntent)
            .setOngoing(isPlaying)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(android.R.drawable.ic_media_pause, getString(R.string.action_stop), stopIntent)
            .build()
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    LIBVLC_NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(LIBVLC_NOTIF_ID, notification)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_PLAYBACK) {
            stopCallback?.invoke()
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                } else {
                    @Suppress("DEPRECATION")
                    stopForeground(true)
                }
            }
            stopSelf()
            return START_NOT_STICKY
        }
        return super.onStartCommand(intent, flags, startId)
    }

    companion object {
        private const val TAG = "PlaybackService"
        const val SESSION_ID = "waqas_media_session"
        const val CHANNEL_ID = "waqas_media_playback_channel"
        const val ACTION_STOP_PLAYBACK = "com.example.action.STOP_PLAYBACK"
        const val EXTRA_OPEN_MUSIC_PLAYER = "com.example.extra.OPEN_MUSIC_PLAYER"
        const val PLAYBACK_NOTIF_ID = 4200
        private const val LIBVLC_NOTIF_ID = 4201

        @Volatile
        var activePlayer: ExoPlayer? = null

        @Volatile
        var activeService: PlaybackService? = null

        @Volatile
        var stopCallback: (() -> Unit)? = null

        @Volatile
        var onServiceReady: ((ExoPlayer) -> Unit)? = null

        @Volatile
        var onResumptionRequested: (() -> MediaSession.MediaItemsWithStartPosition?)? = null

        @Volatile
        var onSkipPreviousRequested: (() -> Boolean)? = null

        @Volatile
        var onSkipNextRequested: (() -> Boolean)? = null

        /**
         * Wraps [player] so lock-screen, notification, and Bluetooth Previous/Next buttons
         * always move to the actual previous/next song in the queue immediately (rather than
         * restarting the current song when >3s in).
         */
        internal fun createLockScreenForwardingPlayer(player: Player): Player {
            return object : ForwardingPlayer(player) {
                override fun getAvailableCommands(): Player.Commands {
                    val base = super.getAvailableCommands()
                    if (mediaItemCount <= 0) return base
                    return base.buildUpon()
                        .add(COMMAND_SEEK_TO_PREVIOUS)
                        .add(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                        .add(COMMAND_SEEK_TO_NEXT)
                        .add(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                        .build()
                }

                override fun isCommandAvailable(command: Int): Boolean {
                    if (mediaItemCount > 0 && (
                            command == COMMAND_SEEK_TO_PREVIOUS ||
                                command == COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM ||
                                command == COMMAND_SEEK_TO_NEXT ||
                                command == COMMAND_SEEK_TO_NEXT_MEDIA_ITEM
                            )
                    ) {
                        return true
                    }
                    return super.isCommandAvailable(command)
                }

                override fun hasPreviousMediaItem(): Boolean =
                    if (mediaItemCount > 1) true else super.hasPreviousMediaItem()

                override fun hasNextMediaItem(): Boolean =
                    if (mediaItemCount > 1) true else super.hasNextMediaItem()

                override fun seekToPrevious() {
                    if (wrappedPlayer.mediaItemCount <= 1 && onSkipPreviousRequested?.invoke() == true) {
                        return
                    }
                    jumpToPreviousTrack(wrappedPlayer)
                }

                override fun seekToPreviousMediaItem() {
                    if (wrappedPlayer.mediaItemCount <= 1 && onSkipPreviousRequested?.invoke() == true) {
                        return
                    }
                    jumpToPreviousTrack(wrappedPlayer)
                }

                override fun seekToNext() {
                    if (wrappedPlayer.mediaItemCount <= 1 && onSkipNextRequested?.invoke() == true) {
                        return
                    }
                    jumpToNextTrack(wrappedPlayer)
                }

                override fun seekToNextMediaItem() {
                    if (wrappedPlayer.mediaItemCount <= 1 && onSkipNextRequested?.invoke() == true) {
                        return
                    }
                    jumpToNextTrack(wrappedPlayer)
                }
            }
        }

        internal fun computePreviousTrackIndex(
            currentIndex: Int,
            mediaItemCount: Int,
            previousTimelineIndex: Int
        ): Int {
            if (mediaItemCount <= 0) return C.INDEX_UNSET
            if (mediaItemCount == 1) return 0
            if (previousTimelineIndex in 0 until mediaItemCount && previousTimelineIndex != currentIndex) {
                return previousTimelineIndex
            }
            return if (currentIndex > 0) currentIndex - 1 else mediaItemCount - 1
        }

        internal fun computeNextTrackIndex(
            currentIndex: Int,
            mediaItemCount: Int,
            nextTimelineIndex: Int
        ): Int {
            if (mediaItemCount <= 0) return C.INDEX_UNSET
            if (mediaItemCount == 1) return 0
            if (nextTimelineIndex in 0 until mediaItemCount && nextTimelineIndex != currentIndex) {
                return nextTimelineIndex
            }
            return if (currentIndex + 1 in 0 until mediaItemCount) currentIndex + 1 else 0
        }

        internal fun jumpToPreviousTrack(player: Player) {
            val count = player.mediaItemCount
            if (count <= 0) return
            val timelinePrev = if (player.currentTimeline.isEmpty) {
                C.INDEX_UNSET
            } else {
                player.currentTimeline.getPreviousWindowIndex(
                    player.currentMediaItemIndex,
                    player.repeatMode,
                    player.shuffleModeEnabled
                )
            }
            val target = computePreviousTrackIndex(player.currentMediaItemIndex, count, timelinePrev)
            if (target in 0 until count) {
                player.seekToDefaultPosition(target)
                if (player.playbackState == Player.STATE_IDLE) {
                    player.prepare()
                }
                player.playWhenReady = true
            }
        }

        internal fun jumpToNextTrack(player: Player) {
            val count = player.mediaItemCount
            if (count <= 0) return
            val timelineNext = if (player.currentTimeline.isEmpty) {
                C.INDEX_UNSET
            } else {
                player.currentTimeline.getNextWindowIndex(
                    player.currentMediaItemIndex,
                    player.repeatMode,
                    player.shuffleModeEnabled
                )
            }
            val target = computeNextTrackIndex(player.currentMediaItemIndex, count, timelineNext)
            if (target in 0 until count) {
                player.seekToDefaultPosition(target)
                if (player.playbackState == Player.STATE_IDLE) {
                    player.prepare()
                }
                player.playWhenReady = true
            }
        }
    }
}
