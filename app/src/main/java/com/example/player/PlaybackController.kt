package com.example.player

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.example.data.AppSettings
import com.example.data.AspectRatioMode
import com.example.data.DecoderMode
import com.example.data.MediaItemModel
import com.example.data.MediaRepository
import com.example.data.PlaybackEngine
import com.example.data.PlayerUiState
import com.example.data.RepeatModeOption
import com.example.data.SettingsDataStore
import com.example.data.SubtitleCue
import com.example.data.TrackOption
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer as VlcMediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout

@OptIn(UnstableApi::class)
class PlaybackController(
    private val context: Context,
    private val repository: MediaRepository,
    private val settingsStore: SettingsDataStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _uiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    private var localFallbackExoPlayer: ExoPlayer? = null
    private var mediaController: MediaController? = null
    private var attachedExoListener: Player? = null

    private var libVlc: LibVLC? = null
    private var vlcPlayer: VlcMediaPlayer? = null
    private var attachedVlcLayout: VLCVideoLayout? = null
    private var currentVlcPfd: android.os.ParcelFileDescriptor? = null

    private var externalCues: List<SubtitleCue> = emptyList()
    private var currentSettings: AppSettings = AppSettings()

    private var tickerJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var lastSaveTimeMs = 0L
    private var triedFallbackForCurrentItem = false
    private var autoSwitchedVideoTrack = false
    private var pendingVlcSeekMs: Long = 0L
    private var currentReport: MediaInspectionReport? = null

    private val vlcPreferredExtensions = setOf(
        "avi", "flv", "wmv", "rmvb", "vob", "asf", "mpg", "mpeg", "divx", "ts", "m2ts", "ogv"
    )

    private val exoListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (_uiState.value.activeEngine == PlaybackEngine.MEDIA3) {
                _uiState.update { it.copy(isPlaying = isPlaying, isBuffering = false) }
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (_uiState.value.activeEngine != PlaybackEngine.MEDIA3) return
            when (playbackState) {
                Player.STATE_BUFFERING -> _uiState.update { it.copy(isBuffering = true) }
                Player.STATE_READY -> {
                    val p = getActiveExoPlayer()
                    _uiState.update {
                        it.copy(
                            isBuffering = false,
                            durationMs = p?.duration?.coerceAtLeast(0L) ?: it.durationMs,
                            errorMessage = null
                        )
                    }
                    refreshExoTracks()
                }
                Player.STATE_ENDED -> {
                    _uiState.update { it.copy(isPlaying = false, isBuffering = false) }
                    saveCurrentPosition(resetIfFinished = true)
                    playNext(autoAdvance = true)
                }
                Player.STATE_IDLE -> {
                    _uiState.update { it.copy(isBuffering = false) }
                }
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (_uiState.value.activeEngine == PlaybackEngine.MEDIA3 && videoSize.width > 0 && videoSize.height > 0) {
                _uiState.update { it.copy(videoWidth = videoSize.width, videoHeight = videoSize.height) }
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            if (_uiState.value.activeEngine == PlaybackEngine.MEDIA3) {
                refreshExoTracks()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (_uiState.value.activeEngine != PlaybackEngine.MEDIA3) return
            val item = _uiState.value.currentItem ?: return
            if (currentSettings.defaultEngine == PlaybackEngine.AUTO && !triedFallbackForCurrentItem) {
                triedFallbackForCurrentItem = true
                _uiState.update {
                    it.copy(
                        statusNotice = "Switching to LibVLC engine for better format compatibility…",
                        errorMessage = null
                    )
                }
                val pos = getActiveExoPlayer()?.currentPosition?.coerceAtLeast(0L) ?: _uiState.value.positionMs
                startItemWithEngine(item, PlaybackEngine.LIBVLC, pos)
            } else {
                _uiState.update {
                    it.copy(
                        isPlaying = false,
                        isBuffering = false,
                        errorMessage = error.localizedMessage ?: "Failed to decode media with Media3."
                    )
                }
            }
        }
    }

    init {
        PlaybackService.stopCallback = { stopPlayback() }
        scope.launch {
            settingsStore.settingsFlow.collect { settings ->
                currentSettings = settings
            }
        }
        startTicker()
    }

    private var mediaSessionConnecting = false

    private fun connectMediaSession() {
        if (mediaController != null || mediaSessionConnecting) return
        mediaSessionConnecting = true
        runCatching {
            val sessionToken = SessionToken(context, ComponentName(context, PlaybackService::class.java))
            val controllerFuture = MediaController.Builder(context, sessionToken).buildAsync()
            controllerFuture.addListener(
                {
                    mediaSessionConnecting = false
                    runCatching {
                        mediaController = controllerFuture.get()
                        attachExoListenerIfNeeded()
                    }
                },
                ContextCompat.getMainExecutor(context)
            )
        }.onFailure {
            mediaSessionConnecting = false
        }
    }

    fun getActiveExoPlayer(): ExoPlayer? {
        connectMediaSession()
        val servicePlayer = PlaybackService.activePlayer
        if (servicePlayer != null) {
            if (attachedExoListener !== servicePlayer) {
                attachedExoListener?.removeListener(exoListener)
                servicePlayer.addListener(exoListener)
                attachedExoListener = servicePlayer
            }
            return servicePlayer
        }
        if (localFallbackExoPlayer == null) {
            val renderersFactory = DefaultRenderersFactory(context)
                .setEnableDecoderFallback(true)
            val audioAttributes = AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build()
            localFallbackExoPlayer = ExoPlayer.Builder(context, renderersFactory)
                .setAudioAttributes(audioAttributes, true)
                .setHandleAudioBecomingNoisy(true)
                .build()
        }
        val fallback = localFallbackExoPlayer!!
        if (attachedExoListener !== fallback) {
            attachedExoListener?.removeListener(exoListener)
            fallback.addListener(exoListener)
            attachedExoListener = fallback
        }
        return fallback
    }

    private fun attachExoListenerIfNeeded() {
        PlaybackService.activePlayer?.let { p ->
            if (attachedExoListener !== p) {
                attachedExoListener?.removeListener(exoListener)
                p.addListener(exoListener)
                attachedExoListener = p
            }
        }
    }

    fun getOrCreateVlcPlayer(): VlcMediaPlayer {
        val existing = vlcPlayer
        if (existing != null) return existing

        val args = arrayListOf(
            "--no-drop-late-frames",
            "--no-skip-frames",
            "--audio-time-stretch",
            "--network-caching=1500",
            "--file-caching=1500"
        )
        val vlc = LibVLC(context, args)
        val mp = VlcMediaPlayer(vlc)
        mp.setEventListener { event ->
            mainHandler.post {
                if (_uiState.value.activeEngine != PlaybackEngine.LIBVLC) return@post
                when (event.type) {
                    VlcMediaPlayer.Event.Playing -> {
                        val targetSeek = pendingVlcSeekMs
                        if (targetSeek > 0L) {
                            pendingVlcSeekMs = 0L
                            runCatching { mp.time = targetSeek }
                        }
                        _uiState.update {
                            it.copy(
                                isPlaying = true,
                                isBuffering = false,
                                errorMessage = null
                            )
                        }
                        refreshVlcTracks()
                        if (_uiState.value.isAudioOnlyMode) {
                            _uiState.value.currentItem?.let { item ->
                                PlaybackService.activeService?.startForegroundForLibVlc(item.title, true)
                            }
                        }
                    }
                    VlcMediaPlayer.Event.Paused -> {
                        _uiState.update { it.copy(isPlaying = false, isBuffering = false) }
                    }
                    VlcMediaPlayer.Event.Buffering -> {
                        _uiState.update { it.copy(isBuffering = event.buffering < 100f) }
                    }
                    VlcMediaPlayer.Event.TimeChanged -> {
                        val len = mp.length.coerceAtLeast(0L)
                        val pos = event.timeChanged.coerceAtLeast(0L)
                        _uiState.update {
                            it.copy(
                                positionMs = pos,
                                durationMs = if (len > 0L) len else it.durationMs,
                                activeSubtitleText = if (it.subtitlesEnabled) {
                                    SubtitleParser.findActiveCue(externalCues, pos, currentSettings.subtitleStyle.delayMs)
                                } else null
                            )
                        }
                    }
                    VlcMediaPlayer.Event.LengthChanged -> {
                        val len = event.lengthChanged.coerceAtLeast(0L)
                        if (len > 0L) _uiState.update { it.copy(durationMs = len) }
                    }
                    VlcMediaPlayer.Event.EndReached -> {
                        _uiState.update { it.copy(isPlaying = false, isBuffering = false) }
                        saveCurrentPosition(resetIfFinished = true)
                        playNext(autoAdvance = true)
                    }
                    VlcMediaPlayer.Event.EncounteredError -> {
                        pendingVlcSeekMs = 0L
                        _uiState.update {
                            it.copy(
                                isPlaying = false,
                                isBuffering = false,
                                errorMessage = "LibVLC could not play this file. It may be corrupted, encrypted, or use an unsupported codec."
                            )
                        }
                    }
                    VlcMediaPlayer.Event.ESAdded,
                    VlcMediaPlayer.Event.ESDeleted,
                    VlcMediaPlayer.Event.ESSelected -> {
                        refreshVlcTracks()
                    }
                    VlcMediaPlayer.Event.Vout -> {
                        val videoTrack = mp.currentVideoTrack
                        if (videoTrack != null && videoTrack.width > 0 && videoTrack.height > 0) {
                            _uiState.update {
                                it.copy(videoWidth = videoTrack.width, videoHeight = videoTrack.height)
                            }
                        }
                    }
                }
            }
        }
        libVlc = vlc
        vlcPlayer = mp
        attachedVlcLayout?.let { layout ->
            runCatching { mp.attachViews(layout, null, true, false) }
        }
        return mp
    }

    fun attachVlcLayout(layout: VLCVideoLayout?) {
        if (attachedVlcLayout === layout) return
        attachedVlcLayout?.let {
            runCatching { vlcPlayer?.detachViews() }
        }
        attachedVlcLayout = layout
        if (layout != null && _uiState.value.activeEngine == PlaybackEngine.LIBVLC) {
            runCatching {
                getOrCreateVlcPlayer().attachViews(layout, null, true, false)
                applyVlcAspectRatio(_uiState.value.aspectRatio)
            }
        }
    }

    fun playItem(
        item: MediaItemModel,
        queue: List<MediaItemModel> = listOf(item),
        audioOnly: Boolean = !item.isVideo,
        openPlayerScreen: Boolean = item.isVideo && !audioOnly
    ) {
        scope.launch {
            val settings = settingsStore.settingsFlow.first()
            currentSettings = settings
            saveCurrentPosition()
            triedFallbackForCurrentItem = false
            autoSwitchedVideoTrack = false
            pendingVlcSeekMs = 0L
            currentReport = null
            externalCues = emptyList()

            val resolvedQueue = queue.ifEmpty { listOf(item) }
            val index = resolvedQueue.indexOfFirst { it.uriString == item.uriString }.coerceAtLeast(0)
            val resumePos = if (item.durationMs > 0L && item.lastPositionMs > item.durationMs - 5_000L) {
                0L
            } else {
                item.lastPositionMs
            }

            _uiState.update {
                it.copy(
                    currentItem = item,
                    queue = resolvedQueue,
                    currentIndex = index,
                    positionMs = resumePos,
                    durationMs = item.durationMs,
                    playbackSpeed = settings.defaultSpeed,
                    videoWidth = 0,
                    videoHeight = 0,
                    videoTracks = emptyList(),
                    audioTracks = emptyList(),
                    subtitleTracks = emptyList(),
                    detectedContainerInfo = null,
                    isProprietaryWrapperWarning = false,
                    isBuffering = true,
                    errorMessage = null,
                    statusNotice = null,
                    externalSubtitleName = null,
                    externalSubtitleUri = null,
                    activeSubtitleText = null,
                    audioDelayMs = 0L,
                    isAudioOnlyMode = audioOnly,
                    isFloatingMiniMode = false,
                    isPlayerScreenOpen = openPlayerScreen
                )
            }

            // Inspect real container/codec off the main thread before deciding playback engine
            val report = MediaFileInspector.inspect(
                context = context,
                uri = item.uri,
                isVideoExpected = item.isVideo && !audioOnly
            )
            currentReport = report

            // Guard against rapid item switch while inspecting
            if (_uiState.value.currentItem?.uriString != item.uriString) return@launch

            if (!report.isPlayableContainer) {
                stopExoInternal(releaseLocal = true)
                stopVlcInternal()
                _uiState.update {
                    it.copy(
                        isPlaying = false,
                        isBuffering = false,
                        detectedContainerInfo = report.detectedContainer,
                        isProprietaryWrapperWarning = report.hasPlayitSignature,
                        errorMessage = report.errorReason ?: "This file is not a valid playable media file."
                    )
                }
                return@launch
            }

            val chosenEngine = chooseEngineFor(item, settings.defaultEngine, report)
            val wrapperWarning = report.hasPlayitSignature ||
                (report.hasMultipleVideoTracks && report.videoTracks.any { it.width in 1..900 })
            val autoNotice = when {
                chosenEngine == PlaybackEngine.LIBVLC && settings.defaultEngine == PlaybackEngine.AUTO &&
                    report.hasPlayitSignature -> "Detected PLAYit metadata · opened with LibVLC"
                chosenEngine == PlaybackEngine.LIBVLC && settings.defaultEngine == PlaybackEngine.AUTO &&
                    report.hasMultipleVideoTracks -> "Multiple video tracks detected · opened with LibVLC"
                chosenEngine == PlaybackEngine.LIBVLC && settings.defaultEngine == PlaybackEngine.AUTO &&
                    report.detectedContainer !in setOf("Unknown", "MP4", "M4V", "MOV", "3GP", "MKV", "WebM", "Stream") ->
                    "Opened ${report.detectedContainer} with LibVLC engine"
                else -> null
            }

            _uiState.update {
                it.copy(
                    activeEngine = chosenEngine,
                    detectedContainerInfo = report.detectedContainer.takeIf { c -> c != "Unknown" && c != "Stream" },
                    isProprietaryWrapperWarning = wrapperWarning,
                    statusNotice = autoNotice
                )
            }

            repository.markPlayed(item)
            startItemWithEngine(item, chosenEngine, resumePos)
        }
    }

    private fun chooseEngineFor(
        item: MediaItemModel,
        preferred: PlaybackEngine,
        report: MediaInspectionReport? = null
    ): PlaybackEngine {
        if (!item.isVideo && preferred != PlaybackEngine.LIBVLC) {
            // Use Media3 ExoPlayer for audio playback & MediaSession controls
            return PlaybackEngine.MEDIA3
        }
        return when (preferred) {
            PlaybackEngine.MEDIA3 -> PlaybackEngine.MEDIA3
            PlaybackEngine.LIBVLC -> PlaybackEngine.LIBVLC
            PlaybackEngine.AUTO -> {
                val ext = item.extension.lowercase()
                if (report?.recommendedEngine == PlaybackEngine.LIBVLC ||
                    ext in vlcPreferredExtensions ||
                    currentSettings.decoderMode == DecoderMode.SOFTWARE
                ) {
                    PlaybackEngine.LIBVLC
                } else {
                    PlaybackEngine.MEDIA3
                }
            }
        }
    }

    private fun startItemWithEngine(item: MediaItemModel, engine: PlaybackEngine, startPosMs: Long) {
        _uiState.update {
            it.copy(
                activeEngine = engine,
                isBuffering = true,
                errorMessage = null,
                videoTracks = emptyList()
            )
        }

        if (engine == PlaybackEngine.MEDIA3) {
            pendingVlcSeekMs = 0L
            stopVlcInternal()
            val player = getActiveExoPlayer() ?: return
            val metadata = MediaMetadata.Builder()
                .setTitle(item.title)
                .setArtist(item.artist.ifBlank { item.folderName })
                .setAlbumTitle(item.album)
                .setArtworkUri(item.albumArtUri?.let { Uri.parse(it) })
                .build()
            val mediaItem = MediaItem.Builder()
                .setUri(item.uri)
                .setMediaId(item.uriString)
                .setMimeType(item.mimeType.takeIf { it.isNotBlank() && it != "video/*" && it != "audio/*" })
                .setMediaMetadata(metadata)
                .build()
            player.setMediaItem(mediaItem, startPosMs.coerceAtLeast(0L))
            player.setPlaybackSpeed(_uiState.value.playbackSpeed)
            player.prepare()
            player.playWhenReady = true
            _uiState.update { it.copy(isPlaying = true) }
        } else {
            // Release Media3 local decoder cleanly so LibVLC can claim hardware decoders safely
            stopExoInternal(releaseLocal = true)
            pendingVlcSeekMs = startPosMs.coerceAtLeast(0L)
            val mp = getOrCreateVlcPlayer()
            val vlc = libVlc ?: return
            runCatching {
                runCatching { currentVlcPfd?.close() }
                currentVlcPfd = null
                val media = when (item.uri.scheme) {
                    "content" -> {
                        val pfd = context.contentResolver.openFileDescriptor(item.uri, "r")
                        if (pfd != null) {
                            currentVlcPfd = pfd
                            Media(vlc, pfd.fileDescriptor)
                        } else {
                            Media(vlc, item.uri)
                        }
                    }
                    else -> Media(vlc, item.uri)
                }
                when (currentSettings.decoderMode) {
                    DecoderMode.HARDWARE -> {
                        media.setHWDecoderEnabled(true, true)
                        media.addOption(":avcodec-hw=any")
                    }
                    DecoderMode.SOFTWARE -> {
                        media.setHWDecoderEnabled(false, false)
                        media.addOption(":avcodec-hw=none")
                    }
                    DecoderMode.AUTO -> {
                        media.setHWDecoderEnabled(true, false)
                        media.addOption(":avcodec-hw=any")
                    }
                }
                attachedVlcLayout?.let { layout ->
                    runCatching { mp.attachViews(layout, null, true, false) }
                }
                mp.media = media
                media.release()
                mp.rate = _uiState.value.playbackSpeed
                mp.play()
                applyVlcAspectRatio(_uiState.value.aspectRatio)
            }.onFailure { err ->
                pendingVlcSeekMs = 0L
                _uiState.update {
                    it.copy(
                        isPlaying = false,
                        isBuffering = false,
                        errorMessage = err.localizedMessage ?: "Failed to open file with LibVLC."
                    )
                }
            }
        }
    }

    fun switchEngine(targetEngine: PlaybackEngine) {
        val item = _uiState.value.currentItem ?: return
        val pos = _uiState.value.positionMs
        triedFallbackForCurrentItem = true
        _uiState.update {
            it.copy(
                statusNotice = "Switched to ${if (targetEngine == PlaybackEngine.LIBVLC) "LibVLC" else "Media3"}",
                errorMessage = null
            )
        }
        startItemWithEngine(item, targetEngine, pos)
    }

    fun dismissWrapperWarning() {
        _uiState.update { it.copy(isProprietaryWrapperWarning = false) }
    }

    fun togglePlayPause() {
        val state = _uiState.value
        if (state.currentItem == null) return
        if (state.activeEngine == PlaybackEngine.MEDIA3) {
            val player = getActiveExoPlayer() ?: return
            if (player.isPlaying) {
                player.pause()
                saveCurrentPosition()
            } else {
                player.play()
            }
        } else {
            val mp = vlcPlayer ?: return
            if (mp.isPlaying) {
                mp.pause()
                saveCurrentPosition()
            } else {
                mp.play()
            }
        }
    }

    fun pause() {
        if (_uiState.value.activeEngine == PlaybackEngine.MEDIA3) {
            getActiveExoPlayer()?.pause()
        } else {
            vlcPlayer?.pause()
        }
        saveCurrentPosition()
    }

    fun resume() {
        if (_uiState.value.activeEngine == PlaybackEngine.MEDIA3) {
            getActiveExoPlayer()?.play()
        } else {
            vlcPlayer?.play()
        }
    }

    fun seekTo(positionMs: Long) {
        val target = positionMs.coerceIn(0L, _uiState.value.durationMs.coerceAtLeast(positionMs))
        if (_uiState.value.activeEngine == PlaybackEngine.MEDIA3) {
            getActiveExoPlayer()?.seekTo(target)
        } else {
            pendingVlcSeekMs = 0L
            vlcPlayer?.time = target
        }
        _uiState.update {
            it.copy(
                positionMs = target,
                activeSubtitleText = if (it.subtitlesEnabled) {
                    SubtitleParser.findActiveCue(externalCues, target, currentSettings.subtitleStyle.delayMs)
                } else null
            )
        }
    }

    fun seekBy(deltaMs: Long) {
        seekTo(_uiState.value.positionMs + deltaMs)
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.25f, 4.0f)
        if (_uiState.value.activeEngine == PlaybackEngine.MEDIA3) {
            getActiveExoPlayer()?.setPlaybackSpeed(clamped)
        } else {
            vlcPlayer?.rate = clamped
        }
        _uiState.update { it.copy(playbackSpeed = clamped) }
    }

    fun setAspectRatio(mode: AspectRatioMode) {
        _uiState.update { it.copy(aspectRatio = mode) }
        if (_uiState.value.activeEngine == PlaybackEngine.LIBVLC) {
            applyVlcAspectRatio(mode)
        }
    }

    private fun applyVlcAspectRatio(mode: AspectRatioMode) {
        val mp = vlcPlayer ?: return
        mp.aspectRatio = when (mode) {
            AspectRatioMode.RATIO_16_9 -> "16:9"
            AspectRatioMode.RATIO_4_3 -> "4:3"
            AspectRatioMode.FILL -> "16:9"
            else -> null
        }
        mp.scale = when (mode) {
            AspectRatioMode.ZOOM_CROP -> 1.25f
            AspectRatioMode.ORIGINAL -> 1.0f
            else -> 0f
        }
    }

    fun toggleShuffle() {
        _uiState.update { it.copy(shuffleEnabled = !it.shuffleEnabled) }
    }

    fun cycleRepeatMode() {
        _uiState.update { state ->
            val next = when (state.repeatMode) {
                RepeatModeOption.OFF -> RepeatModeOption.ALL
                RepeatModeOption.ALL -> RepeatModeOption.ONE
                RepeatModeOption.ONE -> RepeatModeOption.OFF
            }
            state.copy(repeatMode = next)
        }
    }

    fun openFullMusicPlayer() {
        _uiState.update { it.copy(isFullMusicPlayerOpen = true) }
    }

    fun closeFullMusicPlayer() {
        _uiState.update { it.copy(isFullMusicPlayerOpen = false) }
    }

    fun playShuffled(queue: List<MediaItemModel>) {
        if (queue.isEmpty()) return
        val shuffled = queue.shuffled()
        _uiState.update { it.copy(shuffleEnabled = true) }
        playItem(
            item = shuffled.first(),
            queue = shuffled,
            audioOnly = true,
            openPlayerScreen = false
        )
        openFullMusicPlayer()
    }

    fun playNext(autoAdvance: Boolean = false) {
        val state = _uiState.value
        if (state.queue.isEmpty()) return

        if (autoAdvance && state.repeatMode == RepeatModeOption.ONE && state.currentItem != null) {
            seekTo(0L)
            resume()
            return
        }

        val nextIndex = when {
            state.shuffleEnabled && state.queue.size > 1 -> {
                val candidates = state.queue.indices.filter { it != state.currentIndex }
                candidates.random()
            }
            state.currentIndex + 1 in state.queue.indices -> state.currentIndex + 1
            !autoAdvance || state.repeatMode == RepeatModeOption.ALL -> 0
            else -> -1
        }

        if (nextIndex in state.queue.indices) {
            playItem(
                item = state.queue[nextIndex],
                queue = state.queue,
                audioOnly = state.isAudioOnlyMode,
                openPlayerScreen = state.isPlayerScreenOpen
            )
        }
    }

    fun playPrevious() {
        val state = _uiState.value
        if (state.positionMs > 5_000L) {
            seekTo(0L)
            return
        }
        val prevIndex = if (state.currentIndex - 1 in state.queue.indices) {
            state.currentIndex - 1
        } else if (state.queue.isNotEmpty() && state.repeatMode == RepeatModeOption.ALL) {
            state.queue.lastIndex
        } else {
            -1
        }
        if (prevIndex in state.queue.indices) {
            playItem(
                item = state.queue[prevIndex],
                queue = state.queue,
                audioOnly = state.isAudioOnlyMode,
                openPlayerScreen = state.isPlayerScreenOpen
            )
        }
    }

    fun addToQueue(item: MediaItemModel) {
        _uiState.update { state ->
            if (state.queue.any { it.uriString == item.uriString }) {
                state.copy(statusNotice = "Already in queue")
            } else {
                state.copy(
                    queue = state.queue + item,
                    statusNotice = "Added to queue"
                )
            }
        }
    }

    fun removeFromQueue(index: Int) {
        _uiState.update { state ->
            if (index !in state.queue.indices) return@update state
            val mutable = state.queue.toMutableList()
            mutable.removeAt(index)
            val newIndex = when {
                mutable.isEmpty() -> -1
                index < state.currentIndex -> state.currentIndex - 1
                index == state.currentIndex -> state.currentIndex.coerceAtMost(mutable.lastIndex)
                else -> state.currentIndex
            }
            state.copy(queue = mutable, currentIndex = newIndex)
        }
    }

    fun playQueueIndex(index: Int) {
        val state = _uiState.value
        if (index in state.queue.indices) {
            playItem(
                item = state.queue[index],
                queue = state.queue,
                audioOnly = state.isAudioOnlyMode,
                openPlayerScreen = state.isPlayerScreenOpen
            )
        }
    }

    fun loadExternalSubtitle(uri: Uri, displayName: String) {
        scope.launch {
            val cues = SubtitleParser.parseUri(context, uri, displayName)
            externalCues = cues
            _uiState.update {
                it.copy(
                    externalSubtitleName = displayName,
                    externalSubtitleUri = uri.toString(),
                    subtitlesEnabled = true,
                    statusNotice = if (cues.isNotEmpty()) {
                        "Loaded subtitle: $displayName (${cues.size} lines)"
                    } else {
                        "No readable subtitle cues found in $displayName"
                    }
                )
            }
        }
    }

    fun toggleSubtitlesEnabled(enabled: Boolean) {
        _uiState.update {
            it.copy(
                subtitlesEnabled = enabled,
                activeSubtitleText = if (enabled) it.activeSubtitleText else null
            )
        }
        if (_uiState.value.activeEngine == PlaybackEngine.MEDIA3) {
            getActiveExoPlayer()?.let { p ->
                p.trackSelectionParameters = p.trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !enabled)
                    .build()
            }
        } else {
            val mp = vlcPlayer ?: return
            mp.spuTrack = if (enabled) {
                _uiState.value.subtitleTracks.firstOrNull()?.vlcTrackId ?: -1
            } else {
                -1
            }
        }
    }

    fun selectVideoTrack(option: TrackOption) {
        if (_uiState.value.activeEngine == PlaybackEngine.MEDIA3) {
            val player = getActiveExoPlayer() ?: return
            val group = player.currentTracks.groups.getOrNull(option.groupIndex) ?: return
            player.trackSelectionParameters = player.trackSelectionParameters
                .buildUpon()
                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex))
                .build()
            _uiState.update { it.copy(statusNotice = "Selected ${option.label}") }
            refreshExoTracks()
        } else {
            vlcPlayer?.videoTrack = option.vlcTrackId
            _uiState.update { it.copy(statusNotice = "Selected ${option.label}") }
            refreshVlcTracks()
        }
    }

    fun selectAudioTrack(option: TrackOption) {
        if (_uiState.value.activeEngine == PlaybackEngine.MEDIA3) {
            val player = getActiveExoPlayer() ?: return
            val group = player.currentTracks.groups.getOrNull(option.groupIndex) ?: return
            player.trackSelectionParameters = player.trackSelectionParameters
                .buildUpon()
                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex))
                .build()
            refreshExoTracks()
        } else {
            vlcPlayer?.audioTrack = option.vlcTrackId
            refreshVlcTracks()
        }
    }

    fun selectSubtitleTrack(option: TrackOption?) {
        if (option == null) {
            externalCues = emptyList()
            _uiState.update {
                it.copy(
                    subtitlesEnabled = false,
                    externalSubtitleName = null,
                    activeSubtitleText = null
                )
            }
            if (_uiState.value.activeEngine == PlaybackEngine.MEDIA3) {
                getActiveExoPlayer()?.let { p ->
                    p.trackSelectionParameters = p.trackSelectionParameters
                        .buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                        .build()
                }
            } else {
                vlcPlayer?.spuTrack = -1
            }
            return
        }
        externalCues = emptyList()
        _uiState.update { it.copy(subtitlesEnabled = true, externalSubtitleName = null, activeSubtitleText = null) }
        if (_uiState.value.activeEngine == PlaybackEngine.MEDIA3) {
            val player = getActiveExoPlayer() ?: return
            val group = player.currentTracks.groups.getOrNull(option.groupIndex) ?: return
            player.trackSelectionParameters = player.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex))
                .build()
            refreshExoTracks()
        } else {
            vlcPlayer?.spuTrack = option.vlcTrackId
            refreshVlcTracks()
        }
    }

    fun setAudioDelayMs(delayMs: Long) {
        val clamped = delayMs.coerceIn(-10_000L, 10_000L)
        _uiState.update { it.copy(audioDelayMs = clamped) }
        if (_uiState.value.activeEngine == PlaybackEngine.LIBVLC) {
            vlcPlayer?.setAudioDelay(clamped * 1000L) // LibVLC expects microseconds
        }
    }

    fun setSleepTimerMinutes(minutes: Int) {
        sleepTimerJob?.cancel()
        if (minutes <= 0) {
            _uiState.update { it.copy(sleepTimerRemainingSec = 0) }
            return
        }
        var remaining = minutes * 60
        _uiState.update { it.copy(sleepTimerRemainingSec = remaining) }
        sleepTimerJob = scope.launch {
            while (remaining > 0) {
                delay(1000L)
                remaining--
                _uiState.update { it.copy(sleepTimerRemainingSec = remaining) }
            }
            pause()
            _uiState.update { it.copy(statusNotice = "Sleep timer paused playback") }
        }
    }

    fun openPlayerScreen() {
        _uiState.update { it.copy(isPlayerScreenOpen = true, isFloatingMiniMode = false) }
    }

    fun minimizeToFloating() {
        _uiState.update { it.copy(isPlayerScreenOpen = false, isFloatingMiniMode = true) }
    }

    fun switchToBackgroundAudio() {
        _uiState.update { it.copy(isPlayerScreenOpen = false, isAudioOnlyMode = true, isFloatingMiniMode = false) }
    }

    fun closePlayerUi(keepPlayingInBackground: Boolean) {
        if (!keepPlayingInBackground || !currentSettings.backgroundPlaybackEnabled) {
            stopPlayback()
        } else {
            _uiState.update { it.copy(isPlayerScreenOpen = false, isFloatingMiniMode = false) }
        }
    }

    fun clearNotice() {
        _uiState.update { it.copy(statusNotice = null) }
    }

    fun retryCurrent() {
        val item = _uiState.value.currentItem ?: return
        startItemWithEngine(item, _uiState.value.activeEngine, _uiState.value.positionMs)
    }

    fun stopPlayback() {
        saveCurrentPosition()
        pendingVlcSeekMs = 0L
        stopExoInternal(releaseLocal = true)
        stopVlcInternal()
        sleepTimerJob?.cancel()
        externalCues = emptyList()
        _uiState.update {
            PlayerUiState(
                aspectRatio = it.aspectRatio,
                playbackSpeed = currentSettings.defaultSpeed
            )
        }
    }

    private fun stopExoInternal(releaseLocal: Boolean = false) {
        PlaybackService.activePlayer?.stop()
        PlaybackService.activePlayer?.clearMediaItems()
        localFallbackExoPlayer?.let { local ->
            local.stop()
            local.clearMediaItems()
            if (releaseLocal) {
                if (attachedExoListener === local) {
                    local.removeListener(exoListener)
                    attachedExoListener = null
                }
                local.release()
                localFallbackExoPlayer = null
            }
        }
    }

    private fun stopVlcInternal() {
        runCatching {
            vlcPlayer?.stop()
            vlcPlayer?.detachViews()
        }
        runCatching { currentVlcPfd?.close() }
        currentVlcPfd = null
    }

    private fun refreshExoTracks() {
        val player = PlaybackService.activePlayer ?: localFallbackExoPlayer ?: return
        val videos = mutableListOf<TrackOption>()
        val audio = mutableListOf<TrackOption>()
        val subs = mutableListOf<TrackOption>()
        var hasVideoGroups = false
        var anyVideoSupported = false
        var selectedVideoPixels = -1L
        var bestSupportedPixels = -1L
        var bestSupportedGroup = -1
        var bestSupportedTrack = -1
        var bestSupportedW = 0
        var bestSupportedH = 0

        player.currentTracks.groups.forEachIndexed { gIdx, group ->
            for (tIdx in 0 until group.length) {
                val format = group.getTrackFormat(tIdx)
                val lang = format.language ?: "und"
                val label = format.label
                    ?: if (lang != "und") lang.uppercase() else "Track ${tIdx + 1}"
                val selected = group.isTrackSelected(tIdx)
                when (group.type) {
                    C.TRACK_TYPE_VIDEO -> {
                        hasVideoGroups = true
                        val supported = group.isTrackSupported(tIdx)
                        val w = format.width.coerceAtLeast(0)
                        val h = format.height.coerceAtLeast(0)
                        val pixels = w.toLong() * h.toLong()
                        val codec = format.sampleMimeType?.substringAfter('/')?.uppercase() ?: "VIDEO"
                        val res = if (w > 0 && h > 0) " · ${w}×${h}" else ""
                        val status = if (!supported) " (Unsupported)" else ""
                        if (supported) {
                            anyVideoSupported = true
                            if (selected) selectedVideoPixels = pixels
                            if (pixels > bestSupportedPixels) {
                                bestSupportedPixels = pixels
                                bestSupportedGroup = gIdx
                                bestSupportedTrack = tIdx
                                bestSupportedW = w
                                bestSupportedH = h
                            }
                        }
                        videos.add(
                            TrackOption(
                                id = "exo_v_${gIdx}_$tIdx",
                                label = "Video ${videos.size + 1} · $codec$res$status",
                                language = lang,
                                isSelected = selected,
                                groupIndex = gIdx,
                                trackIndex = tIdx
                            )
                        )
                    }
                    C.TRACK_TYPE_AUDIO -> {
                        audio.add(
                            TrackOption(
                                id = "exo_a_${gIdx}_$tIdx",
                                label = "$label (${format.sampleMimeType?.substringAfter('/')?.uppercase() ?: "AUDIO"})",
                                language = lang,
                                isSelected = selected,
                                groupIndex = gIdx,
                                trackIndex = tIdx
                            )
                        )
                    }
                    C.TRACK_TYPE_TEXT -> {
                        subs.add(
                            TrackOption(
                                id = "exo_s_${gIdx}_$tIdx",
                                label = label,
                                language = lang,
                                isSelected = selected,
                                groupIndex = gIdx,
                                trackIndex = tIdx
                            )
                        )
                    }
                }
            }
        }

        val state = _uiState.value
        val item = state.currentItem
        val hasMultiVideo = videos.size > 1

        _uiState.update {
            it.copy(
                videoTracks = videos,
                audioTracks = audio,
                subtitleTracks = subs,
                isProprietaryWrapperWarning = it.isProprietaryWrapperWarning || hasMultiVideo
            )
        }

        // Auto-fallback to LibVLC if Media3 reports video tracks exist but NONE are supported
        if (item != null && item.isVideo && !state.isAudioOnlyMode &&
            hasVideoGroups && !anyVideoSupported && !triedFallbackForCurrentItem
        ) {
            triedFallbackForCurrentItem = true
            val pos = player.currentPosition.coerceAtLeast(0L)
            _uiState.update {
                it.copy(
                    statusNotice = "Unsupported video codec in Media3 · switching to LibVLC…",
                    errorMessage = null
                )
            }
            startItemWithEngine(item, PlaybackEngine.LIBVLC, pos)
            return
        }

        // Auto-switch once to a strictly higher-resolution supported video track
        // (avoids low-res 768×432 promo Track 0 when a real HD Track 1 exists)
        if (!autoSwitchedVideoTrack && videos.size > 1 && bestSupportedGroup >= 0 &&
            selectedVideoPixels in 0L until bestSupportedPixels
        ) {
            autoSwitchedVideoTrack = true
            val targetGroup = player.currentTracks.groups.getOrNull(bestSupportedGroup)
            if (targetGroup != null) {
                player.trackSelectionParameters = player.trackSelectionParameters
                    .buildUpon()
                    .setOverrideForType(TrackSelectionOverride(targetGroup.mediaTrackGroup, bestSupportedTrack))
                    .build()
                _uiState.update {
                    it.copy(statusNotice = "Switched to higher-resolution track (${bestSupportedW}×${bestSupportedH})")
                }
            }
        }
    }

    private fun refreshVlcTracks() {
        val mp = vlcPlayer ?: return
        val videoList = runCatching { mp.videoTracks }.getOrNull().orEmpty()
        val audioList = runCatching { mp.audioTracks }.getOrNull().orEmpty()
        val spuList = runCatching { mp.spuTracks }.getOrNull().orEmpty()
        val currentVideo = mp.videoTrack
        val currentAudio = mp.audioTrack
        val currentSpu = mp.spuTrack
        val videos = videoList.filter { it.id >= 0 }.map { tr ->
            TrackOption(
                id = "vlc_v_${tr.id}",
                label = tr.name ?: "Video ${tr.id}",
                language = "",
                isSelected = tr.id == currentVideo,
                vlcTrackId = tr.id
            )
        }
        val audio = audioList.filter { it.id >= 0 }.map { tr ->
            TrackOption(
                id = "vlc_a_${tr.id}",
                label = tr.name ?: "Audio ${tr.id}",
                language = "",
                isSelected = tr.id == currentAudio,
                vlcTrackId = tr.id
            )
        }
        val subs = spuList.filter { it.id >= 0 }.map { tr ->
            TrackOption(
                id = "vlc_s_${tr.id}",
                label = tr.name ?: "Subtitle ${tr.id}",
                language = "",
                isSelected = tr.id == currentSpu,
                vlcTrackId = tr.id
            )
        }
        _uiState.update {
            it.copy(
                videoTracks = videos,
                audioTracks = audio,
                subtitleTracks = subs,
                isProprietaryWrapperWarning = it.isProprietaryWrapperWarning || videos.size > 1
            )
        }
    }

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch {
            while (true) {
                delay(250L)
                val state = _uiState.value
                if (state.currentItem != null && state.activeEngine == PlaybackEngine.MEDIA3) {
                    val p = PlaybackService.activePlayer ?: localFallbackExoPlayer
                    if (p != null) {
                        val pos = p.currentPosition.coerceAtLeast(0L)
                        val dur = p.duration.coerceAtLeast(0L)
                        val cue = if (state.subtitlesEnabled) {
                            SubtitleParser.findActiveCue(externalCues, pos, currentSettings.subtitleStyle.delayMs)
                        } else null
                        _uiState.update {
                            it.copy(
                                positionMs = pos,
                                durationMs = if (dur > 0L) dur else it.durationMs,
                                activeSubtitleText = cue
                            )
                        }
                    }
                }
                val now = System.currentTimeMillis()
                if (state.isPlaying && state.currentItem != null && now - lastSaveTimeMs > 5_000L) {
                    lastSaveTimeMs = now
                    saveCurrentPosition()
                }
            }
        }
    }

    fun saveCurrentPosition(resetIfFinished: Boolean = false) {
        val state = _uiState.value
        val item = state.currentItem ?: return
        val pos = if (resetIfFinished) 0L else state.positionMs
        val dur = state.durationMs
        scope.launch {
            repository.savePlaybackProgress(item, pos, dur)
        }
    }

    fun releaseAll() {
        saveCurrentPosition()
        tickerJob?.cancel()
        sleepTimerJob?.cancel()
        stopVlcInternal()
        runCatching {
            vlcPlayer?.release()
            libVlc?.release()
        }
        vlcPlayer = null
        libVlc = null
        localFallbackExoPlayer?.let { local ->
            if (attachedExoListener === local) {
                local.removeListener(exoListener)
                attachedExoListener = null
            }
            local.release()
        }
        localFallbackExoPlayer = null
        mediaController?.release()
        mediaController = null
    }
}
