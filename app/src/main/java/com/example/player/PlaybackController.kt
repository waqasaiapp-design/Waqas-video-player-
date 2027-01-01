package com.example.player

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Log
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
import android.content.Intent
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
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
import kotlinx.coroutines.withContext
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer as VlcMediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File
import java.lang.ref.WeakReference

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

    private val _activeExoPlayer = MutableStateFlow<ExoPlayer?>(PlaybackService.activePlayer)
    val activeExoPlayer: StateFlow<ExoPlayer?> = _activeExoPlayer.asStateFlow()

    private var localFallbackExoPlayer: ExoPlayer? = null
    private var mediaController: MediaController? = null
    private var attachedExoListener: Player? = null
    private var activePlayerViewRef: WeakReference<PlayerView>? = null

    private var libVlc: LibVLC? = null
    private var vlcPlayer: VlcMediaPlayer? = null
    private var attachedVlcLayout: VLCVideoLayout? = null
    private var currentVlcPfd: ParcelFileDescriptor? = null

    private data class PendingVlcStart(
        val item: MediaItemModel,
        val startPosMs: Long,
        val forceSoftware: Boolean
    )
    private var pendingVlcStart: PendingVlcStart? = null

    private data class PendingExoStart(
        val item: MediaItemModel,
        val queue: List<MediaItemModel>,
        val startPosMs: Long,
        val isAudioOnly: Boolean
    )
    private var pendingExoStart: PendingExoStart? = null
    private var pendingExoFallbackRunnable: Runnable? = null
    private var artworkJob: Job? = null
    private var lastSavedQueueKey: String = ""
    private var restoredLastSessionOnce: Boolean = false

    private var externalCues: List<SubtitleCue> = emptyList()
    private var currentSettings: AppSettings = AppSettings()

    private var tickerJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var lastSaveTimeMs = 0L

    // Per-item fallback chain tracking (prevents infinite loops while guaranteeing HW->SW & cross-engine fallback)
    private var playbackGeneration = 0
    private var vlcStartTimestampMs = 0L
    private var vlcHasVout = false
    private var pendingVlcStartRunnable: Runnable? = null
    private var vlcWatchdogRunnable: Runnable? = null
    private var triedMedia3 = false
    private var triedVlcHw = false
    private var triedVlcSw = false
    private var currentVlcUsingSw = false
    private var manualEngineSelection = false
    private var autoSwitchedVideoTrack = false
    private var pendingVlcSeekMs: Long = 0L
    private var isUserScrubbing: Boolean = false
    private var seekGuardTargetMs: Long = 0L
    private var seekGuardUntilMs: Long = 0L
    private var lastSeekDispatchAtMs: Long = 0L
    private var lastSeekDispatchPosMs: Long = -1L
    private var vlcIsSeekable: Boolean = true
    private var currentReport: MediaInspectionReport? = null
    private var recoveredMediaFile: File? = null
    private var effectivePlaybackItem: MediaItemModel? = null
    private var vlcLastAutoSelectedTrackId: Int = -1
    private val diagLines = mutableListOf<String>()
    private val volumeBoostEngine = VolumeBoostEngine()
    private var initialBoostLoaded = false

    private fun clearRecoveredMedia() {
        val f = recoveredMediaFile
        recoveredMediaFile = null
        effectivePlaybackItem = null
        if (f != null) {
            runCatching { f.delete() }
        }
    }

    private fun playbackItemFor(item: MediaItemModel): MediaItemModel {
        val eff = effectivePlaybackItem
        return if (eff != null && eff.id == item.id && eff.fileName == item.fileName) eff else item
    }

    private fun clearSeekGuard() {
        isUserScrubbing = false
        seekGuardTargetMs = 0L
        seekGuardUntilMs = 0L
        lastSeekDispatchAtMs = 0L
        lastSeekDispatchPosMs = -1L
    }

    private fun cancelVlcRunnables() {
        pendingVlcStartRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingVlcStartRunnable = null
        vlcWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        vlcWatchdogRunnable = null
    }

    private val vlcPreferredExtensions = setOf(
        "avi", "flv", "wmv", "rmvb", "vob", "asf", "mpg", "mpeg", "divx", "ts", "m2ts", "ogv"
    )

    private fun logDiag(line: String) {
        Log.d(TAG, line)
        diagLines.add(line)
        if (diagLines.size > 40) diagLines.removeAt(0)
        val joined = diagLines.joinToString("\n")
        _uiState.update { it.copy(diagnosticLog = joined) }
    }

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
                    val now = System.currentTimeMillis()
                    val reportedPos = p?.currentPosition?.coerceAtLeast(0L) ?: _uiState.value.positionMs
                    val acceptPos = SeekGestureMath.shouldAcceptEnginePositionTick(
                        reportedPosMs = reportedPos,
                        guardTargetMs = seekGuardTargetMs,
                        guardUntilMs = seekGuardUntilMs,
                        nowMs = now,
                        isUserScrubbing = isUserScrubbing
                    )
                    if (acceptPos && seekGuardUntilMs > 0L) {
                        seekGuardUntilMs = 0L
                    }
                    _uiState.update {
                        it.copy(
                            isBuffering = false,
                            positionMs = if (acceptPos) reportedPos else it.positionMs,
                            bufferedPositionMs = p?.bufferedPosition?.coerceAtLeast(0L) ?: it.bufferedPositionMs,
                            isSeekable = p?.isCurrentMediaItemSeekable ?: true,
                            durationMs = p?.duration?.coerceAtLeast(0L) ?: it.durationMs,
                            errorMessage = null
                        )
                    }
                    applyCurrentVolumeBoost()
                    refreshExoTracks()
                }
                Player.STATE_ENDED -> {
                    val p = getActiveExoPlayerIfReady()
                    val queueManagedByExo = (p?.mediaItemCount ?: 0) > 1
                    _uiState.update { it.copy(isPlaying = false, isBuffering = false) }
                    saveCurrentPosition(resetIfFinished = true)
                    if (!queueManagedByExo) {
                        playNext(autoAdvance = true)
                    }
                }
                Player.STATE_IDLE -> {
                    _uiState.update { it.copy(isBuffering = false) }
                }
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (_uiState.value.activeEngine != PlaybackEngine.MEDIA3) return
            if (mediaItem == null) return
            val state = _uiState.value
            val p = PlaybackService.activePlayer ?: localFallbackExoPlayer
            val idxFromPlayer = p?.currentMediaItemIndex ?: -1
            val matchedIndex = state.queue.indexOfFirst { it.uriString == mediaItem.mediaId }
                .takeIf { it >= 0 }
                ?: if (idxFromPlayer in state.queue.indices) idxFromPlayer else return
            val matchedItem = state.queue[matchedIndex]
            if (state.currentItem?.uriString == matchedItem.uriString && state.currentIndex == matchedIndex) {
                return
            }
            val dur = p?.duration?.takeIf { it > 0L } ?: matchedItem.durationMs
            val pos = p?.currentPosition?.coerceAtLeast(0L) ?: 0L
            _uiState.update {
                it.copy(
                    currentItem = matchedItem,
                    currentIndex = matchedIndex,
                    positionMs = pos,
                    durationMs = dur,
                    isBuffering = false,
                    errorMessage = null
                )
            }
            scope.launch {
                repository.markPlayed(matchedItem)
                if (state.isAudioOnlyMode || !matchedItem.isVideo) {
                    saveMusicSessionInternal(matchedItem, pos, state.queue)
                }
            }
            if (state.isAudioOnlyMode) {
                loadAndApplyArtwork(matchedItem, state.queue, matchedIndex)
            }
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            if (_uiState.value.shuffleEnabled != shuffleModeEnabled) {
                _uiState.update { it.copy(shuffleEnabled = shuffleModeEnabled) }
                scope.launch { settingsStore.setMusicShuffle(shuffleModeEnabled) }
            }
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            val mapped = fromExoRepeatMode(repeatMode)
            if (_uiState.value.repeatMode != mapped) {
                _uiState.update { it.copy(repeatMode = mapped) }
                scope.launch { settingsStore.setMusicRepeat(mapped) }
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

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            if (_uiState.value.activeEngine == PlaybackEngine.MEDIA3 && audioSessionId > 0) {
                applyCurrentVolumeBoost(explicitExoSessionId = audioSessionId)
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (_uiState.value.activeEngine != PlaybackEngine.MEDIA3) return
            val item = _uiState.value.currentItem ?: return
            val errDetail = PlaybackFallbackPolicy.describeMedia3Exception(
                error = error,
                hasPlayitMarker = currentReport?.hasPlayitSignature == true
            )
            logDiag(errDetail)

            val pos = getActiveExoPlayer()?.currentPosition?.coerceAtLeast(0L) ?: _uiState.value.positionMs
            when (
                val decision = PlaybackFallbackPolicy.decideAfterMedia3Error(
                    manualSelection = manualEngineSelection,
                    triedVlcHw = triedVlcHw,
                    triedVlcSw = triedVlcSw,
                    errorCodeName = error.errorCodeName,
                    detailedError = errDetail
                )
            ) {
                is FallbackDecision.SwitchEngine -> {
                    logDiag(decision.logReason)
                    _uiState.update { it.copy(statusNotice = decision.notice, errorMessage = null) }
                    startItemWithEngine(item, decision.target, pos, forceSoftware = decision.forceSoftware)
                }
                is FallbackDecision.ShowError -> {
                    showFinalDiagnosticError(decision.message)
                }
            }
        }
    }

    init {
        PlaybackService.stopCallback = { stopPlayback() }
        PlaybackService.onSkipPreviousRequested = {
            if (_uiState.value.queue.size > 1) {
                mainHandler.post { playPrevious() }
                true
            } else {
                false
            }
        }
        PlaybackService.onSkipNextRequested = {
            if (_uiState.value.queue.size > 1) {
                mainHandler.post { playNext(autoAdvance = false) }
                true
            } else {
                false
            }
        }
        PlaybackService.onServiceReady = { player ->
            mainHandler.post {
                attachExoListenerTo(player)
                _activeExoPlayer.value = player
                activePlayerViewRef?.get()?.let { pv ->
                    if (pv.player !== player) pv.player = player
                }
                val s = _uiState.value
                player.shuffleModeEnabled = s.shuffleEnabled
                player.repeatMode = toExoRepeatMode(s.repeatMode)
                pendingExoFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
                pendingExoFallbackRunnable = null
                pendingExoStart?.let { pending ->
                    pendingExoStart = null
                    executeExoStart(
                        player = player,
                        item = pending.item,
                        queue = pending.queue,
                        startPosMs = pending.startPosMs,
                        isAudioOnly = pending.isAudioOnly
                    )
                }
            }
        }
        PlaybackService.onResumptionRequested = {
            buildResumptionItems()
        }
        scope.launch {
            val savedMusic = settingsStore.getSavedMusicState()
            _uiState.update {
                it.copy(
                    shuffleEnabled = savedMusic.shuffleEnabled,
                    repeatMode = savedMusic.repeatMode
                )
            }
            PlaybackService.activePlayer?.let { p ->
                p.shuffleModeEnabled = savedMusic.shuffleEnabled
                p.repeatMode = toExoRepeatMode(savedMusic.repeatMode)
            }
        }
        scope.launch {
            settingsStore.settingsFlow.collect { settings ->
                currentSettings = settings
                if (!initialBoostLoaded) {
                    initialBoostLoaded = true
                    _uiState.update { it.copy(volumeBoostPercent = settings.volumeBoostPercent) }
                    applyCurrentVolumeBoost()
                }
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
                        PlaybackService.activePlayer?.let { player ->
                            _activeExoPlayer.value = player
                            activePlayerViewRef?.get()?.let { pv ->
                                if (pv.player !== player) pv.player = player
                            }
                            pendingExoFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
                            pendingExoFallbackRunnable = null
                            pendingExoStart?.let { pending ->
                                pendingExoStart = null
                                executeExoStart(
                                    player = player,
                                    item = pending.item,
                                    queue = pending.queue,
                                    startPosMs = pending.startPosMs,
                                    isAudioOnly = pending.isAudioOnly
                                )
                            }
                        }
                    }.onFailure { err ->
                        Log.w(TAG, "MediaController connect failed: ${err.message}")
                    }
                },
                ContextCompat.getMainExecutor(context)
            )
        }.onFailure {
            mediaSessionConnecting = false
        }
    }

    fun ensureMediaSessionConnected() {
        val current = PlaybackService.activePlayer ?: localFallbackExoPlayer
        if (current != null && _activeExoPlayer.value !== current) {
            _activeExoPlayer.value = current
        }
        connectMediaSession()
    }

    private fun getActiveExoPlayerIfReady(): ExoPlayer? {
        return PlaybackService.activePlayer ?: localFallbackExoPlayer
    }

    private fun attachExoListenerTo(player: Player) {
        if (attachedExoListener !== player) {
            attachedExoListener?.removeListener(exoListener)
            player.addListener(exoListener)
            attachedExoListener = player
        }
    }

    fun attachExoPlayerView(playerView: PlayerView?) {
        activePlayerViewRef = playerView?.let { WeakReference(it) }
        if (playerView != null) {
            val current = PlaybackService.activePlayer ?: localFallbackExoPlayer
            if (current != null) {
                if (_activeExoPlayer.value !== current) {
                    _activeExoPlayer.value = current
                }
                if (playerView.player !== current) {
                    playerView.player = current
                }
            }
            connectMediaSession()
        }
    }

    fun getActiveExoPlayer(): ExoPlayer? {
        connectMediaSession()
        val servicePlayer = PlaybackService.activePlayer
        if (servicePlayer != null) {
            attachExoListenerTo(servicePlayer)
            // Release any stale fallback player so only the single service ExoPlayer runs
            localFallbackExoPlayer?.let { local ->
                local.stop()
                local.clearMediaItems()
                local.release()
                localFallbackExoPlayer = null
            }
            if (_activeExoPlayer.value !== servicePlayer) {
                _activeExoPlayer.value = servicePlayer
            }
            activePlayerViewRef?.get()?.let { pv ->
                if (pv.player !== servicePlayer) pv.player = servicePlayer
            }
            return servicePlayer
        }
        return localFallbackExoPlayer
    }

    private fun getOrCreateFallbackExoPlayer(): ExoPlayer {
        val servicePlayer = PlaybackService.activePlayer
        if (servicePlayer != null) {
            attachExoListenerTo(servicePlayer)
            return servicePlayer
        }
        if (localFallbackExoPlayer == null) {
            val renderersFactory = DefaultRenderersFactory(context)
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
            val mediaSourceFactory = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(context, extractorsFactory)
            val audioAttributes = AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build()
            localFallbackExoPlayer = ExoPlayer.Builder(context, renderersFactory)
                .setMediaSourceFactory(mediaSourceFactory)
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
        if (_activeExoPlayer.value !== fallback) {
            _activeExoPlayer.value = fallback
        }
        activePlayerViewRef?.get()?.let { pv ->
            if (pv.player !== fallback) pv.player = fallback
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
            "--file-caching=1500",
            "--no-metadata-network-access"
        )
        val vlc = LibVLC(context, args)
        val mp = VlcMediaPlayer(vlc)
        mp.setEventListener { event ->
            val eventGen = playbackGeneration
            mainHandler.post {
                if (eventGen != playbackGeneration) return@post
                if (_uiState.value.activeEngine != PlaybackEngine.LIBVLC) return@post
                when (event.type) {
                    VlcMediaPlayer.Event.Playing -> {
                        applyCurrentVolumeBoost()
                        val audioDelay = _uiState.value.audioDelayMs
                        if (audioDelay != 0L) {
                            runCatching { mp.setAudioDelay(audioDelay * 1000L) }
                        }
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
                        logDiag("LibVLC (${if (currentVlcUsingSw) "SW" else "HW"}) playing started")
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
                    VlcMediaPlayer.Event.SeekableChanged -> {
                        val seekable = runCatching { event.seekable }.getOrElse { mp.isSeekable }
                        vlcIsSeekable = seekable
                        _uiState.update { it.copy(isSeekable = seekable) }
                    }
                    VlcMediaPlayer.Event.TimeChanged -> {
                        val len = mp.length.coerceAtLeast(0L)
                        val pos = event.timeChanged.coerceAtLeast(0L)
                        val now = System.currentTimeMillis()
                        val acceptPos = SeekGestureMath.shouldAcceptEnginePositionTick(
                            reportedPosMs = pos,
                            guardTargetMs = seekGuardTargetMs,
                            guardUntilMs = seekGuardUntilMs,
                            nowMs = now,
                            isUserScrubbing = isUserScrubbing
                        )
                        if (acceptPos && seekGuardUntilMs > 0L) {
                            seekGuardUntilMs = 0L
                        }
                        _uiState.update {
                            it.copy(
                                positionMs = if (acceptPos) pos else it.positionMs,
                                durationMs = if (len > 0L) len else it.durationMs,
                                isSeekable = runCatching { mp.isSeekable }.getOrDefault(vlcIsSeekable),
                                activeSubtitleText = if (it.subtitlesEnabled) {
                                    SubtitleParser.findActiveCue(
                                        externalCues,
                                        if (acceptPos) pos else it.positionMs,
                                        currentSettings.subtitleStyle.delayMs
                                    )
                                } else null
                            )
                        }
                    }
                    VlcMediaPlayer.Event.LengthChanged -> {
                        val len = event.lengthChanged.coerceAtLeast(0L)
                        if (len > 0L) {
                            _uiState.update {
                                it.copy(
                                    durationMs = len,
                                    isSeekable = runCatching { mp.isSeekable }.getOrDefault(vlcIsSeekable)
                                )
                            }
                        }
                    }
                    VlcMediaPlayer.Event.EndReached -> {
                        val elapsedMs = System.currentTimeMillis() - vlcStartTimestampMs
                        val state = _uiState.value
                        val item = state.currentItem
                        val likelyFailedEarly = item != null &&
                            item.isVideo &&
                            !state.isAudioOnlyMode &&
                            !vlcHasVout &&
                            elapsedMs < 900L &&
                            (item.durationMs <= 0L || item.durationMs > 2_500L)
                        if (likelyFailedEarly && item != null) {
                            logDiag("LibVLC (${if (currentVlcUsingSw) "SW" else "HW"}) ended after ${elapsedMs}ms with no video output")
                            when (
                                val decision = PlaybackFallbackPolicy.decideAfterVlcError(
                                    manualSelection = manualEngineSelection,
                                    usingSoftware = currentVlcUsingSw,
                                    triedVlcSw = triedVlcSw,
                                    triedMedia3 = triedMedia3,
                                    detailedError = "LibVLC (${if (currentVlcUsingSw) "SW" else "HW"}) stopped immediately without rendering video."
                                )
                            ) {
                                is FallbackDecision.SwitchEngine -> {
                                    logDiag(decision.logReason)
                                    _uiState.update { it.copy(statusNotice = decision.notice, errorMessage = null) }
                                    startItemWithEngine(item, decision.target, state.positionMs, forceSoftware = decision.forceSoftware)
                                    return@post
                                }
                                is FallbackDecision.ShowError -> {
                                    showFinalDiagnosticError(decision.message)
                                    return@post
                                }
                            }
                        }
                        _uiState.update { it.copy(isPlaying = false, isBuffering = false) }
                        saveCurrentPosition(resetIfFinished = true)
                        playNext(autoAdvance = true)
                    }
                    VlcMediaPlayer.Event.EncounteredError -> {
                        cancelVlcRunnables()
                        val pos = _uiState.value.positionMs
                        pendingVlcSeekMs = 0L
                        val item = _uiState.value.currentItem
                        val modeLabel = if (currentVlcUsingSw) "SW" else "HW"
                        val errMsg = "LibVLC ($modeLabel) failed to decode this file."
                        logDiag(errMsg)
                        if (item != null) {
                            when (
                                val decision = PlaybackFallbackPolicy.decideAfterVlcError(
                                    manualSelection = manualEngineSelection,
                                    usingSoftware = currentVlcUsingSw,
                                    triedVlcSw = triedVlcSw,
                                    triedMedia3 = triedMedia3,
                                    detailedError = errMsg
                                )
                            ) {
                                is FallbackDecision.SwitchEngine -> {
                                    logDiag(decision.logReason)
                                    _uiState.update { it.copy(statusNotice = decision.notice, errorMessage = null) }
                                    startItemWithEngine(item, decision.target, pos, forceSoftware = decision.forceSoftware)
                                }
                                is FallbackDecision.ShowError -> showFinalDiagnosticError(decision.message)
                            }
                        } else {
                            showFinalDiagnosticError(errMsg)
                        }
                    }
                    VlcMediaPlayer.Event.ESAdded,
                    VlcMediaPlayer.Event.ESDeleted,
                    VlcMediaPlayer.Event.ESSelected -> {
                        refreshVlcTracks()
                    }
                    VlcMediaPlayer.Event.Vout -> {
                        if (event.voutCount > 0) {
                            vlcHasVout = true
                            vlcWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
                            vlcWatchdogRunnable = null
                        }
                        val videoTrack = mp.currentVideoTrack
                        if (videoTrack != null && videoTrack.width > 0 && videoTrack.height > 0) {
                            vlcHasVout = true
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
            runCatching {
                mp.detachViews()
                mp.attachViews(layout, null, true, /* useTextureView = */ false)
            }
        }
        return mp
    }

    fun attachVlcLayout(layout: VLCVideoLayout?) {
        if (attachedVlcLayout === layout) return
        if (attachedVlcLayout != null) {
            runCatching { vlcPlayer?.detachViews() }
        }
        attachedVlcLayout = layout
        if (layout != null && _uiState.value.activeEngine == PlaybackEngine.LIBVLC) {
            runCatching {
                val mp = getOrCreateVlcPlayer()
                mp.detachViews()
                mp.attachViews(layout, null, true, /* useTextureView = */ false)
                applyVlcAspectRatio(_uiState.value.aspectRatio)
            }
            // Start queued LibVLC playback as soon as VLCVideoLayout is mounted (fixes black/error race!)
            pendingVlcStart?.let { pending ->
                pendingVlcStart = null
                pendingVlcStartRunnable?.let { mainHandler.removeCallbacks(it) }
                pendingVlcStartRunnable = null
                launchVlcPlayback(pending.item, pending.startPosMs, pending.forceSoftware)
            }
        }
    }

    fun detachVlcLayout(layout: VLCVideoLayout) {
        if (attachedVlcLayout === layout) {
            runCatching { vlcPlayer?.detachViews() }
            attachedVlcLayout = null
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
            playbackGeneration++
            cancelVlcRunnables()
            vlcHasVout = false
            triedMedia3 = false
            triedVlcHw = false
            triedVlcSw = false
            manualEngineSelection = false
            autoSwitchedVideoTrack = false
            vlcLastAutoSelectedTrackId = -1
            pendingVlcSeekMs = 0L
            pendingVlcStart = null
            currentReport = null
            clearRecoveredMedia()
            externalCues = emptyList()
            diagLines.clear()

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
                    activeDecoderLabel = "",
                    diagnosticLog = "",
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

            logDiag("Opening: ${item.fileName} (${item.uri.scheme}://)")

            // Inspect real container, codecs, profiles, decoder support & URI permissions off main thread
            val report = MediaFileInspector.inspect(
                context = context,
                uri = item.uri,
                isVideoExpected = item.isVideo && !audioOnly
            )
            currentReport = report
            if (report.diagnosticSummary.isNotBlank()) {
                logDiag(report.diagnosticSummary)
            }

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

            // If an unencrypted real MP4/MKV/MPEG-TS container is appended/hidden inside a wrapper, extract & play it!
            var activeItemForPlayback = item
            val embedded = report.embeddedContainer
            if (embedded != null) {
                logDiag("Found embedded stream: ${embedded.reason}")
                _uiState.update { it.copy(statusNotice = "Extracting real video stream (${embedded.containerType})…") }
                val extractResult = withContext(Dispatchers.IO) {
                    PlayitSmartMuxerHelper.extractEmbeddedContainer(context, item.uri, embedded)
                }
                extractResult.onSuccess { extractedFile ->
                    recoveredMediaFile = extractedFile
                    val extMime = when (embedded.containerType) {
                        "MKV" -> "video/x-matroska"
                        "WebM" -> "video/webm"
                        "MPEG-TS" -> "video/mp2t"
                        else -> "video/mp4"
                    }
                    activeItemForPlayback = item.copy(
                        uriString = Uri.fromFile(extractedFile).toString(),
                        mimeType = extMime
                    )
                    effectivePlaybackItem = activeItemForPlayback
                    logDiag("Extracted embedded ${embedded.containerType} (${extractedFile.length() / 1024} KB)")
                }.onFailure { err ->
                    logDiag("Embedded extraction failed: ${err.message}")
                }
            }

            if (_uiState.value.currentItem?.uriString != item.uriString) return@launch

            val chosenEngine = chooseEngineFor(activeItemForPlayback, settings.defaultEngine, report)
            val forceVlcSw = chosenEngine == PlaybackEngine.LIBVLC && settings.decoderMode == DecoderMode.SOFTWARE
            val wrapperWarning = (report.hasPlayitSignature && recoveredMediaFile == null) ||
                (report.hasMultipleVideoTracks && report.videoTracks.any { it.width in 1..900 })
            val autoNotice = when {
                recoveredMediaFile != null -> "Recovered hidden ${embedded?.containerType ?: "video"} stream automatically"
                chosenEngine == PlaybackEngine.LIBVLC && settings.defaultEngine == PlaybackEngine.AUTO &&
                    report.looksLikePlayitDecoyOnly -> "PLAYit Smart-Muxer file detected · trying LibVLC"
                chosenEngine == PlaybackEngine.LIBVLC && settings.defaultEngine == PlaybackEngine.AUTO &&
                    report.hasPlayitSignature -> "Detected PLAYit metadata · opened with LibVLC"
                chosenEngine == PlaybackEngine.LIBVLC && settings.defaultEngine == PlaybackEngine.AUTO &&
                    report.hasMultipleVideoTracks -> "Multiple video tracks detected · opened with LibVLC"
                chosenEngine == PlaybackEngine.LIBVLC && settings.defaultEngine == PlaybackEngine.AUTO &&
                    report.audioTracks.any { !it.decoderSupported } -> "Unsupported audio codec for Media3 · opened with LibVLC"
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
            startItemWithEngine(activeItemForPlayback, chosenEngine, resumePos, forceSoftware = forceVlcSw)
        }
    }

    private fun chooseEngineFor(
        item: MediaItemModel,
        preferred: PlaybackEngine,
        report: MediaInspectionReport? = null
    ): PlaybackEngine {
        if (!item.isVideo && preferred != PlaybackEngine.LIBVLC) {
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

    private fun startItemWithEngine(
        item: MediaItemModel,
        engine: PlaybackEngine,
        startPosMs: Long,
        forceSoftware: Boolean = false
    ) {
        clearSeekGuard()
        vlcIsSeekable = true
        _uiState.update {
            it.copy(
                activeEngine = engine,
                positionMs = startPosMs.coerceAtLeast(0L),
                bufferedPositionMs = 0L,
                isSeekable = true,
                activeDecoderLabel = when {
                    engine == PlaybackEngine.LIBVLC && forceSoftware -> "SW"
                    engine == PlaybackEngine.LIBVLC -> "HW"
                    else -> "HW"
                },
                isBuffering = true,
                errorMessage = null,
                videoTracks = emptyList()
            )
        }

        val engineItem = playbackItemFor(item)
        playbackGeneration++
        cancelVlcRunnables()
        vlcHasVout = false
        autoSwitchedVideoTrack = false
        vlcLastAutoSelectedTrackId = -1
        val currentGen = playbackGeneration

        if (engine == PlaybackEngine.MEDIA3) {
            triedMedia3 = true
            pendingVlcStart = null
            pendingVlcSeekMs = 0L
            stopVlcInternal()
            val servicePlayer = PlaybackService.activePlayer
            val audioOnly = _uiState.value.isAudioOnlyMode
            val queueSnapshot = _uiState.value.queue.ifEmpty { listOf(item) }
            if (servicePlayer != null) {
                pendingExoStart = null
                pendingExoFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
                pendingExoFallbackRunnable = null
                executeExoStart(servicePlayer, item, queueSnapshot, startPosMs, audioOnly)
            } else {
                // Avoid creating a rogue second ExoPlayer; connect to PlaybackService and start immediately on ready
                pendingExoStart = PendingExoStart(item, queueSnapshot, startPosMs, audioOnly)
                connectMediaSession()
                pendingExoFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
                val fallbackRunnable = Runnable {
                    if (currentGen != playbackGeneration) return@Runnable
                    val stillPending = pendingExoStart ?: return@Runnable
                    pendingExoStart = null
                    val target = PlaybackService.activePlayer ?: getOrCreateFallbackExoPlayer()
                    executeExoStart(
                        player = target,
                        item = stillPending.item,
                        queue = stillPending.queue,
                        startPosMs = stillPending.startPosMs,
                        isAudioOnly = stillPending.isAudioOnly
                    )
                }
                pendingExoFallbackRunnable = fallbackRunnable
                mainHandler.postDelayed(fallbackRunnable, 1_500L)
            }
        } else {
            stopExoInternal(releaseLocal = true)
            if (forceSoftware) triedVlcSw = true else triedVlcHw = true
            currentVlcUsingSw = forceSoftware
            // If Compose hasn't mounted VLCVideoLayout yet, defer play() until attachVlcLayout fires!
            if (attachedVlcLayout == null && _uiState.value.isPlayerScreenOpen && !_uiState.value.isAudioOnlyMode) {
                pendingVlcStart = PendingVlcStart(engineItem, startPosMs, forceSoftware)
                logDiag("Waiting for VLCVideoLayout surface before starting LibVLC (${if (forceSoftware) "SW" else "HW"})")
                // Safety fallback: if layout doesn't attach in 800ms (e.g. floating/audio mode), start anyway
                val runnable = Runnable {
                    if (currentGen != playbackGeneration) return@Runnable
                    val stillPending = pendingVlcStart
                    if (stillPending != null && stillPending.item.uriString == engineItem.uriString) {
                        pendingVlcStart = null
                        launchVlcPlayback(stillPending.item, stillPending.startPosMs, stillPending.forceSoftware)
                    }
                }
                pendingVlcStartRunnable = runnable
                mainHandler.postDelayed(runnable, 800L)
            } else {
                pendingVlcStart = null
                launchVlcPlayback(engineItem, startPosMs, forceSoftware)
            }
        }
    }

    private fun launchVlcPlayback(item: MediaItemModel, startPosMs: Long, forceSoftware: Boolean) {
        val currentGen = playbackGeneration
        pendingVlcSeekMs = startPosMs.coerceAtLeast(0L)
        vlcStartTimestampMs = System.currentTimeMillis()
        vlcHasVout = false
        val mp = getOrCreateVlcPlayer()
        val vlc = libVlc ?: return
        val modeName = if (forceSoftware) "SW" else "HW"
        logDiag("Attempt: LibVLC ($modeName)")
        try {
            runCatching { mp.stop() }
            runCatching { currentVlcPfd?.close() }
            currentVlcPfd = null

            val readablePath = if (recoveredMediaFile != null) {
                recoveredMediaFile?.absolutePath
            } else {
                currentReport?.resolvedReadablePath
            }
            val media: Media = when {
                !readablePath.isNullOrBlank() && runCatching { File(readablePath).canRead() }.getOrDefault(false) -> {
                    logDiag("LibVLC source: readable path ($readablePath)")
                    Media(vlc, readablePath)
                }
                item.uri.scheme.equals("content", ignoreCase = true) -> {
                    val pfd = try {
                        context.contentResolver.openFileDescriptor(item.uri, "r")
                    } catch (sec: SecurityException) {
                        throw SecurityException("Permission denied opening video URI (${sec.localizedMessage ?: "no read access"}). Re-open it from the file picker.")
                    }
                    if (pfd != null) {
                        if (pfd.statSize >= 0L) {
                            currentVlcPfd = pfd
                            logDiag("LibVLC source: content:// ParcelFileDescriptor (${pfd.statSize} bytes)")
                            Media(vlc, pfd.fileDescriptor)
                        } else {
                            runCatching { pfd.close() }
                            logDiag("LibVLC source: content:// URI direct (unknown statSize)")
                            Media(vlc, item.uri)
                        }
                    } else {
                        logDiag("LibVLC source: content:// URI direct")
                        Media(vlc, item.uri)
                    }
                }
                else -> {
                    logDiag("LibVLC source: URI (${item.uri.scheme})")
                    Media(vlc, item.uri)
                }
            }

            if (forceSoftware) {
                media.setHWDecoderEnabled(false, false)
                media.addOption(":avcodec-hw=none")
                media.addOption(":no-mediacodec-dr")
                currentVlcUsingSw = true
            } else if (currentSettings.decoderMode == DecoderMode.SOFTWARE) {
                media.setHWDecoderEnabled(false, false)
                media.addOption(":avcodec-hw=none")
                currentVlcUsingSw = true
            } else if (currentSettings.decoderMode == DecoderMode.HARDWARE) {
                media.setHWDecoderEnabled(true, true)
                currentVlcUsingSw = false
            } else {
                media.setHWDecoderEnabled(true, false)
                currentVlcUsingSw = false
            }

            attachedVlcLayout?.let { layout ->
                runCatching {
                    mp.detachViews()
                    mp.attachViews(layout, null, true, /* useTextureView = */ false)
                }
            }
            mp.media = media
            media.release()
            mp.rate = _uiState.value.playbackSpeed
            mp.play()
            applyCurrentVolumeBoost()
            applyVlcAspectRatio(_uiState.value.aspectRatio)

            // Black-screen HW decoder watchdog: if no Vout arrives within 3.5s on a video, retry SW
            if (!forceSoftware && item.isVideo && !_uiState.value.isAudioOnlyMode && !triedVlcSw) {
                val watchdog = Runnable {
                    if (currentGen != playbackGeneration) return@Runnable
                    val state = _uiState.value
                    if (state.activeEngine == PlaybackEngine.LIBVLC && !currentVlcUsingSw && !vlcHasVout && state.videoWidth == 0) {
                        logDiag("LibVLC (HW) produced no video output after 3.5s -> retrying LibVLC (SW)")
                        _uiState.update {
                            it.copy(
                                statusNotice = "Hardware decoder showed no video · retrying software decoding…",
                                errorMessage = null
                            )
                        }
                        startItemWithEngine(item, PlaybackEngine.LIBVLC, state.positionMs, forceSoftware = true)
                    }
                }
                vlcWatchdogRunnable = watchdog
                mainHandler.postDelayed(watchdog, 3_500L)
            }
        } catch (err: Throwable) {
            pendingVlcSeekMs = 0L
            val msg = err.localizedMessage ?: err.javaClass.simpleName
            logDiag("LibVLC open error: $msg")
            if (err is SecurityException) {
                showFinalDiagnosticError(msg)
            } else if (!forceSoftware && !triedVlcSw) {
                startItemWithEngine(item, PlaybackEngine.LIBVLC, startPosMs, forceSoftware = true)
            } else {
                showFinalDiagnosticError("Failed to open file with LibVLC: $msg")
            }
        }
    }

    private fun showFinalDiagnosticError(engineError: String) {
        val report = currentReport
        val triedSummary = buildList {
            if (triedMedia3) add("Media3")
            if (triedVlcHw) add("LibVLC HW")
            if (triedVlcSw) add("LibVLC SW")
        }.joinToString(" → ")
        val message = buildString {
            append(engineError)
            if (triedSummary.isNotBlank()) {
                append("\nEngines tried: $triedSummary")
            }
            if (report != null) {
                append("\n")
                append(report.detectedContainer)
                if (report.videoTracks.isNotEmpty()) {
                    append(" · Video: ${report.videoTracks.joinToString(", ") { it.label }}")
                }
                if (report.audioTracks.isNotEmpty()) {
                    append(" · Audio: ${report.audioTracks.joinToString(", ") { it.label }}")
                }
                if (report.hasPlayitSignature && !report.hasMultipleVideoTracks) {
                    append("\nThis file is locked by PLAYit Smart Muxer — only the 'Install PLAYit player' banner is readable without PLAYit's proprietary key. Disable Smart Muxer in VidMate/downloader settings, or trim/re-export the video once inside PLAYit.")
                }
            }
        }
        _uiState.update {
            it.copy(
                isPlaying = false,
                isBuffering = false,
                errorMessage = message
            )
        }
    }

    fun captureScreenshot() {
        val state = _uiState.value
        val item = state.currentItem ?: return
        if (state.isCapturingScreenshot || state.isAudioOnlyMode) return
        _uiState.update { it.copy(isCapturingScreenshot = true) }

        scope.launch {
            val result = VideoScreenshotSaver.captureAndSaveFrame(
                context = context,
                videoTitle = item.title.ifBlank { item.fileName },
                videoUri = item.uri,
                positionMs = state.positionMs,
                videoWidth = state.videoWidth,
                videoHeight = state.videoHeight,
                playerView = activePlayerViewRef?.get(),
                vlcLayout = attachedVlcLayout,
                isLibVlcActive = state.activeEngine == PlaybackEngine.LIBVLC
            )
            result.onSuccess { saved ->
                logDiag("Screenshot saved: ${saved.displayPath} (${saved.width}×${saved.height})")
                _uiState.update {
                    it.copy(
                        isCapturingScreenshot = false,
                        statusNotice = "Screenshot saved to Pictures/WAQAS VIDEO SCREENSHOTS"
                    )
                }
            }.onFailure { err ->
                val msg = err.localizedMessage ?: "Screenshot failed"
                logDiag("Screenshot failed: $msg")
                _uiState.update {
                    it.copy(
                        isCapturingScreenshot = false,
                        statusNotice = "Screenshot failed: $msg"
                    )
                }
            }
        }
    }

    fun switchEngine(targetEngine: PlaybackEngine, forceSoftware: Boolean = false) {
        val item = _uiState.value.currentItem ?: return
        val pos = if (seekGuardUntilMs > System.currentTimeMillis() && seekGuardTargetMs > 0L) {
            seekGuardTargetMs
        } else {
            _uiState.value.positionMs
        }
        clearSeekGuard()
        manualEngineSelection = true
        val label = when {
            targetEngine == PlaybackEngine.LIBVLC && forceSoftware -> "LibVLC (SW)"
            targetEngine == PlaybackEngine.LIBVLC -> "LibVLC"
            else -> "Media3"
        }
        logDiag("Manual switch -> $label at ${pos}ms")
        _uiState.update {
            it.copy(
                statusNotice = "Switched to $label",
                errorMessage = null
            )
        }
        startItemWithEngine(item, targetEngine, pos, forceSoftware = forceSoftware)
    }

    fun dismissWrapperWarning() {
        _uiState.update { it.copy(isProprietaryWrapperWarning = false) }
    }

    fun beginScrubbing() {
        isUserScrubbing = true
    }

    fun cancelScrubbing() {
        isUserScrubbing = false
    }

    fun togglePlayPause() {
        val state = _uiState.value
        val item = state.currentItem ?: return
        if (state.activeEngine == PlaybackEngine.MEDIA3) {
            val player = getActiveExoPlayer()
            if (player == null || player.mediaItemCount == 0) {
                startItemWithEngine(item, PlaybackEngine.MEDIA3, state.positionMs)
                return
            }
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
            getActiveExoPlayerIfReady()?.pause()
        } else {
            vlcPlayer?.pause()
        }
        saveCurrentPosition()
    }

    fun resume() {
        val state = _uiState.value
        val item = state.currentItem ?: return
        if (state.activeEngine == PlaybackEngine.MEDIA3) {
            val player = getActiveExoPlayer()
            if (player == null || player.mediaItemCount == 0) {
                startItemWithEngine(item, PlaybackEngine.MEDIA3, state.positionMs)
            } else {
                player.play()
            }
        } else {
            vlcPlayer?.play()
        }
    }

    fun seekTo(positionMs: Long): Boolean {
        isUserScrubbing = false
        val state = _uiState.value
        val activeEngine = state.activeEngine
        val now = System.currentTimeMillis()

        val engineSeekable = if (activeEngine == PlaybackEngine.MEDIA3) {
            val p = getActiveExoPlayer()
            if (p != null) {
                if (p.playbackState == Player.STATE_IDLE || p.mediaItemCount == 0) false
                else p.isCurrentMediaItemSeekable
            } else false
        } else {
            val mp = vlcPlayer
            if (mp != null) runCatching { mp.isSeekable }.getOrDefault(vlcIsSeekable) else false
        }

        val target = SeekGestureMath.clampSeekTarget(
            targetMs = positionMs,
            durationMs = state.durationMs,
            isSeekable = engineSeekable
        )
        if (target == null) {
            _uiState.update {
                it.copy(
                    isSeekable = false,
                    statusNotice = "Seeking is not supported for this media format or stream."
                )
            }
            return false
        }

        // Coalesce duplicate rapid seek commands targeting nearly the same timestamp.
        if (lastSeekDispatchPosMs >= 0L &&
            now - lastSeekDispatchAtMs < 40L &&
            kotlin.math.abs(target - lastSeekDispatchPosMs) < 120L
        ) {
            return true
        }
        lastSeekDispatchAtMs = now
        lastSeekDispatchPosMs = target
        seekGuardTargetMs = target
        seekGuardUntilMs = now + 950L

        if (activeEngine == PlaybackEngine.MEDIA3) {
            val player = getActiveExoPlayer() ?: return false
            player.seekTo(target)
        } else {
            val mp = vlcPlayer ?: return false
            pendingVlcSeekMs = 0L
            val sought = runCatching {
                mp.time = target
                val len = mp.length.coerceAtLeast(state.durationMs)
                if (len > 0L && kotlin.math.abs(mp.time - target) > 2_000L) {
                    mp.position = (target.toFloat() / len.toFloat()).coerceIn(0f, 0.998f)
                }
                true
            }.getOrDefault(false)
            if (!sought) {
                seekGuardUntilMs = 0L
                _uiState.update { it.copy(statusNotice = "Unable to seek in this video format.") }
                return false
            }
        }

        _uiState.update {
            it.copy(
                positionMs = target,
                isSeekable = true,
                activeSubtitleText = if (it.subtitlesEnabled) {
                    SubtitleParser.findActiveCue(externalCues, target, currentSettings.subtitleStyle.delayMs)
                } else null
            )
        }
        return true
    }

    fun seekBy(deltaMs: Long): Boolean {
        val base = if (seekGuardUntilMs > System.currentTimeMillis() && seekGuardTargetMs >= 0L) {
            seekGuardTargetMs
        } else {
            _uiState.value.positionMs
        }
        return seekTo(base + deltaMs)
    }

    fun updateSettings(action: suspend (SettingsDataStore) -> Unit) {
        scope.launch { action(settingsStore) }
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

    fun setVolumeBoostPercent(percent: Int, persist: Boolean = true) {
        val clamped = VolumeBoostEngine.clampBoostPercent(percent)
        val unmute = clamped > VolumeBoostEngine.MIN_BOOST_PERCENT && _uiState.value.isMuted
        _uiState.update {
            it.copy(
                volumeBoostPercent = clamped,
                isMuted = if (unmute) false else it.isMuted
            )
        }
        applyCurrentVolumeBoost()
        if (persist) {
            scope.launch { settingsStore.setVolumeBoostPercent(clamped) }
        }
    }

    fun adjustVolumeBoostBy(deltaPercent: Int) {
        setVolumeBoostPercent(_uiState.value.volumeBoostPercent + deltaPercent)
    }

    fun toggleMute() {
        _uiState.update { it.copy(isMuted = !it.isMuted) }
        applyCurrentVolumeBoost()
    }

    fun resetVolumeBoost() {
        _uiState.update {
            it.copy(
                volumeBoostPercent = VolumeBoostEngine.MIN_BOOST_PERCENT,
                isMuted = false,
                audioLimiterActive = false,
                statusNotice = "Volume reset to normal (100%)"
            )
        }
        applyCurrentVolumeBoost()
        scope.launch { settingsStore.setVolumeBoostPercent(VolumeBoostEngine.MIN_BOOST_PERCENT) }
    }

    fun setVolumeBoostGestureEnabled(enabled: Boolean) {
        scope.launch { settingsStore.setVolumeBoostGestureEnabled(enabled) }
    }

    private fun applyCurrentVolumeBoost(explicitExoSessionId: Int? = null) {
        val state = _uiState.value
        val boost = VolumeBoostEngine.clampBoostPercent(state.volumeBoostPercent)
        val muted = state.isMuted

        if (state.activeEngine == PlaybackEngine.MEDIA3) {
            val player = PlaybackService.activePlayer ?: localFallbackExoPlayer
            if (player != null) {
                player.volume = VolumeBoostEngine.computeExoVolume(muted)
                val sessionId = explicitExoSessionId ?: player.audioSessionId
                val applied = volumeBoostEngine.applyToExoAudioSession(sessionId, boost, muted)
                val limiterOn = applied && volumeBoostEngine.isLimiterActive
                _uiState.update { it.copy(audioLimiterActive = limiterOn) }
                if (boost > VolumeBoostEngine.MIN_BOOST_PERCENT && !muted) {
                    logDiag("Audio Boost (Media3): $boost% (${VolumeBoostEngine.computeGainDbLabel(boost, limiterOn)}) limiter=${if (limiterOn) "ON" else "soft-cap"}")
                }
            }
        } else {
            // Release Media3 AudioEffect objects before using LibVLC internal pre-amp (prevents double-boost)
            volumeBoostEngine.releaseAudioEffects()
            val mp = vlcPlayer
            if (mp != null) {
                val targetVol = VolumeBoostEngine.computeLibVlcVolume(boost, muted)
                runCatching { mp.volume = targetVol }
                _uiState.update { it.copy(audioLimiterActive = boost > VolumeBoostEngine.MIN_BOOST_PERCENT) }
                if (boost > VolumeBoostEngine.MIN_BOOST_PERCENT && !muted) {
                    logDiag("Audio Boost (LibVLC native): $targetVol%")
                }
            }
        }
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
        val next = !_uiState.value.shuffleEnabled
        _uiState.update { it.copy(shuffleEnabled = next) }
        if (_uiState.value.activeEngine == PlaybackEngine.MEDIA3) {
            getActiveExoPlayerIfReady()?.shuffleModeEnabled = next
        }
        scope.launch { settingsStore.setMusicShuffle(next) }
    }

    fun cycleRepeatMode() {
        val next = when (_uiState.value.repeatMode) {
            RepeatModeOption.OFF -> RepeatModeOption.ALL
            RepeatModeOption.ALL -> RepeatModeOption.ONE
            RepeatModeOption.ONE -> RepeatModeOption.OFF
        }
        _uiState.update { it.copy(repeatMode = next) }
        if (_uiState.value.activeEngine == PlaybackEngine.MEDIA3) {
            getActiveExoPlayerIfReady()?.repeatMode = toExoRepeatMode(next)
        }
        scope.launch { settingsStore.setMusicRepeat(next) }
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
        scope.launch { settingsStore.setMusicShuffle(true) }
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

        val exo = getActiveExoPlayerIfReady()
        if (state.activeEngine == PlaybackEngine.MEDIA3 && exo != null && exo.mediaItemCount > 1) {
            if (!autoAdvance || state.repeatMode == RepeatModeOption.ALL || exo.hasNextMediaItem() || state.shuffleEnabled) {
                PlaybackService.jumpToNextTrack(exo)
                return
            }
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
        if (state.queue.isEmpty()) return

        val exo = getActiveExoPlayerIfReady()
        if (state.activeEngine == PlaybackEngine.MEDIA3 && exo != null && exo.mediaItemCount > 1) {
            PlaybackService.jumpToPreviousTrack(exo)
            return
        }

        val prevIndex = when {
            state.currentIndex - 1 in state.queue.indices -> state.currentIndex - 1
            state.queue.size > 1 -> state.queue.lastIndex
            else -> 0
        }
        if (prevIndex == state.currentIndex) {
            seekTo(0L)
            resume()
            return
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
        val state = _uiState.value
        if (state.queue.any { it.uriString == item.uriString }) {
            _uiState.update { it.copy(statusNotice = "Already in queue") }
            return
        }
        val newQueue = state.queue + item
        _uiState.update {
            it.copy(
                queue = newQueue,
                statusNotice = "Added to queue"
            )
        }
        val exo = getActiveExoPlayerIfReady()
        if (state.activeEngine == PlaybackEngine.MEDIA3 && exo != null && exo.mediaItemCount > 0) {
            exo.addMediaItem(buildMediaItem(item, MusicArtworkLoader.getCached(item.albumArtUri ?: item.uriString)))
        }
        if (state.isAudioOnlyMode) {
            state.currentItem?.let { current ->
                scope.launch { saveMusicSessionInternal(current, state.positionMs, newQueue, forceQueue = true) }
            }
        }
    }

    fun removeFromQueue(index: Int) {
        val state = _uiState.value
        if (index !in state.queue.indices) return
        val mutable = state.queue.toMutableList()
        mutable.removeAt(index)
        val newIndex = when {
            mutable.isEmpty() -> -1
            index < state.currentIndex -> state.currentIndex - 1
            index == state.currentIndex -> state.currentIndex.coerceAtMost(mutable.lastIndex)
            else -> state.currentIndex
        }
        _uiState.update { it.copy(queue = mutable, currentIndex = newIndex) }
        val exo = getActiveExoPlayerIfReady()
        if (state.activeEngine == PlaybackEngine.MEDIA3 && exo != null && index in 0 until exo.mediaItemCount) {
            exo.removeMediaItem(index)
        }
        val active = mutable.getOrNull(newIndex) ?: state.currentItem
        if (active != null && state.isAudioOnlyMode) {
            scope.launch { saveMusicSessionInternal(active, state.positionMs, mutable, forceQueue = true) }
        }
    }

    fun playQueueIndex(index: Int) {
        val state = _uiState.value
        if (index !in state.queue.indices) return
        val exo = getActiveExoPlayerIfReady()
        if (state.activeEngine == PlaybackEngine.MEDIA3 && exo != null && index in 0 until exo.mediaItemCount) {
            exo.seekToDefaultPosition(index)
            exo.playWhenReady = true
            return
        }
        playItem(
            item = state.queue[index],
            queue = state.queue,
            audioOnly = state.isAudioOnlyMode,
            openPlayerScreen = state.isPlayerScreenOpen
        )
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
            vlcPlayer?.setAudioDelay(clamped * 1000L)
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
        PlaybackService.activeService?.updateAudioContentType(isMusic = true)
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
        startItemWithEngine(
            item,
            _uiState.value.activeEngine,
            _uiState.value.positionMs,
            forceSoftware = currentVlcUsingSw
        )
    }

    fun stopPlayback() {
        saveCurrentPosition()
        playbackGeneration++
        cancelVlcRunnables()
        pendingExoStart = null
        pendingExoFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingExoFallbackRunnable = null
        artworkJob?.cancel()
        vlcHasVout = false
        pendingVlcSeekMs = 0L
        pendingVlcStart = null
        clearSeekGuard()
        vlcIsSeekable = true
        stopExoInternal(releaseLocal = true)
        stopVlcInternal()
        clearRecoveredMedia()
        sleepTimerJob?.cancel()
        externalCues = emptyList()
        _uiState.update {
            PlayerUiState(
                aspectRatio = it.aspectRatio,
                playbackSpeed = currentSettings.defaultSpeed,
                shuffleEnabled = it.shuffleEnabled,
                repeatMode = it.repeatMode
            )
        }
    }

    private fun stopExoInternal(releaseLocal: Boolean = false) {
        volumeBoostEngine.releaseAudioEffects()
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
                if (activePlayerViewRef?.get()?.player === local) {
                    activePlayerViewRef?.get()?.player = PlaybackService.activePlayer
                }
                local.release()
                localFallbackExoPlayer = null
                _activeExoPlayer.value = PlaybackService.activePlayer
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
        val videoCandidates = mutableListOf<VideoTrackCandidate>()
        val audio = mutableListOf<TrackOption>()
        val subs = mutableListOf<TrackOption>()
        var hasVideoGroups = false
        var anyVideoSupported = false
        var hasAudioGroups = false
        var anyAudioSupported = false
        var selectedVideoTrackId = ""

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
                        val br = format.bitrate.coerceAtLeast(0)
                        val fps = format.frameRate.coerceAtLeast(0f)
                        val codec = format.sampleMimeType?.substringAfter('/')?.uppercase() ?: "VIDEO"
                        val res = if (w > 0 && h > 0) " · ${w}×${h}" else ""
                        val kbps = if (br > 0) " · ${br / 1000}kbps" else ""
                        val status = if (!supported) " (Unsupported)" else ""
                        val trackOptId = "exo_v_${gIdx}_$tIdx"
                        if (supported) anyVideoSupported = true
                        if (selected) selectedVideoTrackId = trackOptId
                        videoCandidates.add(
                            VideoTrackCandidate(
                                id = trackOptId,
                                index = videoCandidates.size,
                                groupIndex = gIdx,
                                trackIndex = tIdx,
                                width = w,
                                height = h,
                                bitrate = br,
                                frameRate = fps,
                                supported = supported,
                                codecMime = format.sampleMimeType.orEmpty()
                            )
                        )
                        videos.add(
                            TrackOption(
                                id = trackOptId,
                                label = "Video ${videos.size + 1} · $codec$res$kbps$status",
                                language = lang,
                                isSelected = selected,
                                groupIndex = gIdx,
                                trackIndex = tIdx
                            )
                        )
                    }
                    C.TRACK_TYPE_AUDIO -> {
                        hasAudioGroups = true
                        val supported = group.isTrackSupported(tIdx)
                        if (supported) anyAudioSupported = true
                        val codec = format.sampleMimeType?.substringAfter('/')?.uppercase() ?: "AUDIO"
                        val status = if (!supported) " (Unsupported)" else ""
                        audio.add(
                            TrackOption(
                                id = "exo_a_${gIdx}_$tIdx",
                                label = "$label ($codec)$status",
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
        val selection = PlayitSmartMuxerHelper.pickBestVideoTrack(videoCandidates)
        val bestTrackUnsupportedInMedia3 = hasMultiVideo &&
            selection.bestOverall != null &&
            !selection.bestOverall.supported

        _uiState.update {
            it.copy(
                videoTracks = videos,
                audioTracks = audio,
                subtitleTracks = subs,
                isProprietaryWrapperWarning = it.isProprietaryWrapperWarning || hasMultiVideo || selection.likelyDecoyDetected
            )
        }

        // Auto-fallback to LibVLC if Media3 cannot decode video OR audio tracks, missed video track,
        // OR only supports a decoy track while the real movie track needs LibVLC!
        val trackFallback = PlaybackFallbackPolicy.decideAfterMedia3Tracks(
            isVideoItem = item != null && item.isVideo,
            isAudioOnlyMode = state.isAudioOnlyMode,
            manualSelection = manualEngineSelection,
            triedVlcHw = triedVlcHw,
            hasVideoGroups = hasVideoGroups,
            anyVideoSupported = anyVideoSupported,
            hasAudioGroups = hasAudioGroups,
            anyAudioSupported = anyAudioSupported,
            bestVideoTrackUnsupportedInMedia3 = bestTrackUnsupportedInMedia3
        )
        if (item != null && trackFallback != null) {
            val pos = player.currentPosition.coerceAtLeast(0L)
            logDiag(trackFallback.logReason)
            _uiState.update { it.copy(statusNotice = trackFallback.notice, errorMessage = null) }
            startItemWithEngine(item, trackFallback.target, pos, forceSoftware = trackFallback.forceSoftware)
            return
        }

        // Smart auto-switch to the REAL video track (using bitrate + fps + resolution, not just pixels!)
        val bestSupported = selection.bestSupported
        if (!autoSwitchedVideoTrack && hasMultiVideo && bestSupported != null && bestSupported.id != selectedVideoTrackId) {
            autoSwitchedVideoTrack = true
            val targetGroup = player.currentTracks.groups.getOrNull(bestSupported.groupIndex)
            if (targetGroup != null) {
                player.trackSelectionParameters = player.trackSelectionParameters
                    .buildUpon()
                    .setOverrideForType(TrackSelectionOverride(targetGroup.mediaTrackGroup, bestSupported.trackIndex))
                    .build()
                logDiag("Auto-switched video track to #${bestSupported.index + 1} (${bestSupported.width}×${bestSupported.height}, ${bestSupported.bitrate / 1000}kbps)")
                _uiState.update {
                    it.copy(statusNotice = "Switched to real video track (${bestSupported.width}×${bestSupported.height})")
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

        // Read actual track metadata from Media.tracks and ALWAYS release native Media handle
        val mediaVideoMeta = mutableMapOf<Int, IMedia.VideoTrack>()
        val media = mp.media
        try {
            if (media != null) {
                val count = media.trackCount
                for (i in 0 until count) {
                    val tr = media.getTrack(i)
                    if (tr is IMedia.VideoTrack) {
                        mediaVideoMeta[tr.id] = tr
                    }
                }
            }
        } catch (_: Throwable) {
            // Ignore transient unparsed media reads
        } finally {
            runCatching { media?.release() }
        }

        val candidates = mutableListOf<VideoTrackCandidate>()
        val videos = videoList.filter { it.id >= 0 }.mapIndexed { idx, tr ->
            val meta = mediaVideoMeta[tr.id]
            val w = meta?.width ?: 0
            val h = meta?.height ?: 0
            val br = meta?.bitrate ?: 0
            val fps = if (meta != null && meta.frameRateDen > 0) {
                meta.frameRateNum.toFloat() / meta.frameRateDen.toFloat()
            } else 0f
            candidates.add(
                VideoTrackCandidate(
                    id = "vlc_v_${tr.id}",
                    index = idx,
                    vlcTrackId = tr.id,
                    width = w,
                    height = h,
                    bitrate = br,
                    frameRate = fps,
                    supported = true
                )
            )
            val res = if (w > 0 && h > 0) " · ${w}×${h}" else ""
            val kbps = if (br > 0) " · ${br / 1000}kbps" else ""
            TrackOption(
                id = "vlc_v_${tr.id}",
                label = "${tr.name ?: "Video ${idx + 1}"}$res$kbps",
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
        val selection = PlayitSmartMuxerHelper.pickBestVideoTrack(candidates)
        _uiState.update {
            it.copy(
                videoTracks = videos,
                audioTracks = audio,
                subtitleTracks = subs,
                isProprietaryWrapperWarning = it.isProprietaryWrapperWarning || videos.size > 1 || selection.likelyDecoyDetected
            )
        }

        // Smart auto-switch in LibVLC once metadata is parsed (don't lock out on initial empty track info!)
        val hasRealMeta = candidates.any { it.pixels > 0L || it.bitrate > 0 || it.frameRate > 0f }
        val best = selection.bestSupported
        if (candidates.size > 1 && hasRealMeta && best != null &&
            best.vlcTrackId >= 0 &&
            best.vlcTrackId != currentVideo &&
            vlcLastAutoSelectedTrackId != best.vlcTrackId
        ) {
            vlcLastAutoSelectedTrackId = best.vlcTrackId
            autoSwitchedVideoTrack = true
            runCatching { mp.videoTrack = best.vlcTrackId }
            logDiag("LibVLC auto-switched to real video track #${best.index + 1} (${best.width}×${best.height}, ${best.bitrate / 1000}kbps)")
            _uiState.update {
                it.copy(statusNotice = "Switched to real video track (${if (best.width > 0) "${best.width}×${best.height}" else "Track ${best.index + 1}"})")
            }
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
                        val buffered = p.bufferedPosition.coerceAtLeast(0L)
                        val seekable = if (p.playbackState == Player.STATE_IDLE || p.mediaItemCount == 0) {
                            state.isSeekable
                        } else {
                            p.isCurrentMediaItemSeekable
                        }
                        val now = System.currentTimeMillis()
                        val acceptPos = SeekGestureMath.shouldAcceptEnginePositionTick(
                            reportedPosMs = pos,
                            guardTargetMs = seekGuardTargetMs,
                            guardUntilMs = seekGuardUntilMs,
                            nowMs = now,
                            isUserScrubbing = isUserScrubbing
                        )
                        if (acceptPos && seekGuardUntilMs > 0L) {
                            seekGuardUntilMs = 0L
                        }
                        val displayPos = if (acceptPos) pos else state.positionMs
                        val cue = if (state.subtitlesEnabled) {
                            SubtitleParser.findActiveCue(externalCues, displayPos, currentSettings.subtitleStyle.delayMs)
                        } else null
                        _uiState.update {
                            it.copy(
                                positionMs = displayPos,
                                bufferedPositionMs = buffered,
                                isSeekable = seekable,
                                durationMs = if (dur > 0L) dur else it.durationMs,
                                activeSubtitleText = cue
                            )
                        }
                    }
                }
                val now = System.currentTimeMillis()
                if (state.isPlaying && !isUserScrubbing && state.currentItem != null && now - lastSaveTimeMs > 5_000L) {
                    lastSaveTimeMs = now
                    saveCurrentPosition()
                }
            }
        }
    }

    private fun executeExoStart(
        player: ExoPlayer,
        item: MediaItemModel,
        queue: List<MediaItemModel>,
        startPosMs: Long,
        isAudioOnly: Boolean
    ) {
        attachExoListenerTo(player)
        PlaybackService.activeService?.updateAudioContentType(isMusic = isAudioOnly)
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .clearOverrides()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, isAudioOnly && !item.isVideo)
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !_uiState.value.subtitlesEnabled)
            .build()
        player.shuffleModeEnabled = _uiState.value.shuffleEnabled
        player.repeatMode = toExoRepeatMode(_uiState.value.repeatMode)
        logDiag("Attempt: Media3 ExoPlayer (single PlaybackService, queue=${queue.size.coerceAtLeast(1)})")

        val safeStart = startPosMs.coerceAtLeast(0L)
        if (queue.isNotEmpty()) {
            val targetIdx = queue.indexOfFirst { it.uriString == item.uriString }.coerceAtLeast(0)
            val mediaItems = queue.map { qItem ->
                val engineQ = if (qItem.uriString == item.uriString) playbackItemFor(qItem) else qItem
                buildMediaItem(engineQ, MusicArtworkLoader.getCached(qItem.albumArtUri ?: qItem.uriString))
            }
            player.setMediaItems(mediaItems, targetIdx, safeStart)
            if (isAudioOnly || !item.isVideo) {
                scope.launch { saveMusicSessionInternal(item, safeStart, queue, forceQueue = true) }
                loadAndApplyArtwork(item, queue, targetIdx)
            }
        } else {
            val engineItem = playbackItemFor(item)
            val mediaItem = buildMediaItem(engineItem, MusicArtworkLoader.getCached(item.albumArtUri ?: item.uriString))
            player.setMediaItem(mediaItem, safeStart)
        }
        player.setPlaybackSpeed(_uiState.value.playbackSpeed)
        if (_activeExoPlayer.value !== player) {
            _activeExoPlayer.value = player
        }
        activePlayerViewRef?.get()?.let { pv ->
            if (pv.player !== player) pv.player = player
        }
        player.prepare()
        player.playWhenReady = true
        _uiState.update { it.copy(isPlaying = true) }
    }

    private fun buildMediaItem(item: MediaItemModel, artworkBytes: ByteArray? = null): MediaItem {
        val artist = item.artist.ifBlank { item.folderName.ifBlank { "Unknown Artist" } }
        val album = item.album.ifBlank { item.folderName }
        val metaBuilder = MediaMetadata.Builder()
            .setTitle(item.title)
            .setDisplayTitle(item.title)
            .setArtist(artist)
            .setAlbumTitle(album)
            .setIsPlayable(true)
            .setIsBrowsable(false)
            .setMediaType(if (item.isVideo) MediaMetadata.MEDIA_TYPE_VIDEO else MediaMetadata.MEDIA_TYPE_MUSIC)
            .setArtworkUri(item.albumArtUri?.takeIf { it.isNotBlank() }?.let { Uri.parse(it) })
        if (artworkBytes != null && artworkBytes.isNotEmpty()) {
            metaBuilder.setArtworkData(artworkBytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
        }
        val safeMime = PlaybackFallbackPolicy.resolveMedia3MimeTypeOverride(item.mimeType, item.uri.scheme)
        return MediaItem.Builder()
            .setUri(item.uri)
            .setMediaId(item.uriString)
            .setMimeType(safeMime)
            .setMediaMetadata(metaBuilder.build())
            .build()
    }

    private fun loadAndApplyArtwork(
        item: MediaItemModel,
        queue: List<MediaItemModel>,
        currentIndex: Int
    ) {
        artworkJob?.cancel()
        artworkJob = scope.launch {
            val bytes = MusicArtworkLoader.loadArtworkBytes(context, item)
            if (bytes != null && bytes.isNotEmpty()) {
                val player = PlaybackService.activePlayer ?: localFallbackExoPlayer
                if (player != null && _uiState.value.currentItem?.uriString == item.uriString) {
                    val idx = (0 until player.mediaItemCount).firstOrNull {
                        player.getMediaItemAt(it).mediaId == item.uriString
                    }
                    if (idx != null) {
                        val updated = buildMediaItem(playbackItemFor(item), bytes)
                        runCatching { player.replaceMediaItem(idx, updated) }
                    }
                }
            }
            // Pre-warm neighboring track artwork so lock-screen Previous/Next updates feel instant
            listOf(currentIndex - 1, currentIndex + 1)
                .filter { it in queue.indices && it != currentIndex }
                .forEach { nIdx ->
                    runCatching { MusicArtworkLoader.loadArtworkBytes(context, queue[nIdx]) }
                }
        }
    }

    private suspend fun saveMusicSessionInternal(
        item: MediaItemModel,
        positionMs: Long,
        queue: List<MediaItemModel>,
        forceQueue: Boolean = false
    ) {
        val queueUris = queue.map { it.uriString }
        val key = queueUris.joinToString(",")
        if (forceQueue || key != lastSavedQueueKey) {
            lastSavedQueueKey = key
            settingsStore.saveMusicSession(item.uriString, positionMs, queueUris)
        } else {
            settingsStore.saveMusicPositionOnly(item.uriString, positionMs)
        }
    }

    /**
     * Restores the last played music track, queue, and position (paused) once after app launch
     * so the user can resume seamlessly from the mini player or lock screen.
     */
    suspend fun restoreLastMusicSessionIfIdle(audioTracks: List<MediaItemModel>) {
        if (restoredLastSessionOnce || audioTracks.isEmpty()) return
        if (_uiState.value.currentItem != null) {
            restoredLastSessionOnce = true
            return
        }
        restoredLastSessionOnce = true
        val saved = settingsStore.getSavedMusicState()
        if (saved.lastUri.isBlank()) return
        val byUri = audioTracks.associateBy { it.uriString }
        val restoredQueue = saved.queueUris.mapNotNull { byUri[it] }.ifEmpty {
            byUri[saved.lastUri]?.let { listOf(it) } ?: return
        }
        val targetItem = byUri[saved.lastUri] ?: return
        val targetIndex = restoredQueue.indexOfFirst { it.uriString == targetItem.uriString }.coerceAtLeast(0)
        val clampedPos = if (targetItem.durationMs > 0L && saved.lastPositionMs > targetItem.durationMs - 5_000L) {
            0L
        } else {
            saved.lastPositionMs.coerceAtLeast(0L)
        }
        _uiState.update {
            it.copy(
                currentItem = targetItem,
                queue = restoredQueue,
                currentIndex = targetIndex,
                positionMs = clampedPos,
                durationMs = targetItem.durationMs,
                isAudioOnlyMode = true,
                isPlaying = false,
                shuffleEnabled = saved.shuffleEnabled,
                repeatMode = saved.repeatMode
            )
        }
    }

    private fun buildResumptionItems(): MediaSession.MediaItemsWithStartPosition? {
        val state = _uiState.value
        val queue = state.queue.ifEmpty { return null }
        val idx = state.currentIndex.coerceIn(0, queue.lastIndex)
        val items = queue.map { item ->
            buildMediaItem(item, MusicArtworkLoader.getCached(item.albumArtUri ?: item.uriString))
        }
        return MediaSession.MediaItemsWithStartPosition(items, idx, state.positionMs.coerceAtLeast(0L))
    }

    fun saveCurrentPosition(resetIfFinished: Boolean = false) {
        val state = _uiState.value
        val item = state.currentItem ?: return
        val pos = if (resetIfFinished) 0L else state.positionMs
        val dur = state.durationMs
        scope.launch {
            repository.savePlaybackProgress(item, pos, dur)
            if (state.isAudioOnlyMode && !item.isVideo) {
                saveMusicSessionInternal(item, pos, state.queue)
            }
        }
    }

    fun releaseAll() {
        saveCurrentPosition()
        playbackGeneration++
        cancelVlcRunnables()
        pendingExoStart = null
        pendingExoFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingExoFallbackRunnable = null
        artworkJob?.cancel()
        tickerJob?.cancel()
        sleepTimerJob?.cancel()
        volumeBoostEngine.releaseAudioEffects()
        stopVlcInternal()
        clearRecoveredMedia()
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
            if (activePlayerViewRef?.get()?.player === local) {
                activePlayerViewRef?.get()?.player = PlaybackService.activePlayer
            }
            local.release()
        }
        localFallbackExoPlayer = null
        _activeExoPlayer.value = PlaybackService.activePlayer
        mediaController?.release()
        mediaController = null
    }

    companion object {
        private const val TAG = "WaqasPlayback"

        internal fun toExoRepeatMode(option: RepeatModeOption): Int = when (option) {
            RepeatModeOption.OFF -> Player.REPEAT_MODE_OFF
            RepeatModeOption.ALL -> Player.REPEAT_MODE_ALL
            RepeatModeOption.ONE -> Player.REPEAT_MODE_ONE
        }

        internal fun fromExoRepeatMode(mode: Int): RepeatModeOption = when (mode) {
            Player.REPEAT_MODE_ALL -> RepeatModeOption.ALL
            Player.REPEAT_MODE_ONE -> RepeatModeOption.ONE
            else -> RepeatModeOption.OFF
        }
    }
}
