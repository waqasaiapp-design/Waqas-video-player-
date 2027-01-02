package com.example

import android.Manifest
import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Rational
import android.view.ViewGroup
import android.view.WindowManager
import android.content.ContextWrapper
import android.content.res.AssetManager
import android.content.res.Resources
import android.content.BroadcastReceiver
import android.content.IntentFilter
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.example.data.AppLanguage
import com.example.data.MainDestination
import com.example.data.MediaItemModel
import com.example.data.PhotoItem
import com.example.data.PlaybackEngine
import com.example.ui.MainViewModel
import com.example.ui.PhotoGalleryViewModel
import com.example.ui.components.AddToPlaylistDialog
import com.example.ui.components.CreatePlaylistDialog
import com.example.ui.components.DeleteConfirmDialog
import com.example.ui.components.PersistentMiniPlayer
import com.example.ui.components.RenameMediaDialog
import com.example.ui.components.SortDialog
import com.example.ui.components.VideoInfoDialog
import com.example.ui.screens.AudioPlayerScreen
import com.example.ui.screens.FoldersScreen
import com.example.ui.screens.FullMusicPlayerScreen
import com.example.ui.screens.HomeLibraryScreen
import com.example.ui.screens.PhotoGalleryScreen
import com.example.ui.screens.PhotoViewerScreen
import com.example.ui.screens.PrivateFolderScreen
import com.example.ui.screens.SettingsScreen
import com.example.camera.CameraRecordingService
import com.example.camera.CameraViewModel
import com.example.camera.RecordingState
import com.example.editor.EditorMode
import com.example.ui.screens.editor.StudioEditorRootScreen
import com.example.share.ShareViewModel
import com.example.ui.screens.CameraRecorderScreen
import com.example.security.LockCenterViewModel
import com.example.security.VaultMediaType
import com.example.ui.screens.lockcenter.AppSelfLockGate
import com.example.ui.screens.lockcenter.LockCenterScreen
import com.example.ui.screens.lockcenter.OwnerLockScreen
import com.example.ui.screens.lockcenter.VaultImportProgressDialog
import com.example.downloader.DownloadForegroundService
import com.example.downloader.DownloaderViewModel
import com.example.downloader.MediaKind
import com.example.ui.screens.downloader.DownloaderScreen
import com.example.ui.screens.VideoPlayerScreen
import com.example.ui.screens.share.ShareRootScreen
import com.example.update.AppUpdateViewModel
import com.example.ui.screens.wallpapers.WallpaperHubScreen
import com.example.wallpapers.WallpaperViewModel
import androidx.core.content.FileProvider
import com.example.ui.theme.WaqasPlayerTheme
import org.videolan.libvlc.util.VLCVideoLayout
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : FragmentActivity() {

    private lateinit var viewModel: MainViewModel
    private lateinit var photoViewModel: PhotoGalleryViewModel
    private lateinit var shareViewModel: ShareViewModel
    private lateinit var cameraViewModel: CameraViewModel
    private lateinit var lockCenterViewModel: LockCenterViewModel
    private lateinit var downloaderViewModel: DownloaderViewModel
    private lateinit var wallpaperViewModel: WallpaperViewModel
    private lateinit var appUpdateViewModel: AppUpdateViewModel
    private val inPipMode = mutableStateOf(false)
    private var pendingDeleteItem: MediaItemModel? = null
    private var pendingDeletePhotos: List<PhotoItem> = emptyList()

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                lockCenterViewModel.onScreenTurnedOff()
                if (::cameraViewModel.isInitialized) {
                    cameraViewModel.lockCameraAccess()
                }
                if (::downloaderViewModel.isInitialized) {
                    downloaderViewModel.lockStatusAccess()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as WaqasPlayerApp
        viewModel = ViewModelProvider(
            this,
            MainViewModel.Factory(
                repository = app.container.mediaRepository,
                settingsStore = app.container.settingsDataStore,
                playbackController = app.container.playbackController
            )
        )[MainViewModel::class.java]

        photoViewModel = ViewModelProvider(
            this,
            PhotoGalleryViewModel.Factory(app.container.photoRepository)
        )[PhotoGalleryViewModel::class.java]

        shareViewModel = ViewModelProvider(
            this,
            ShareViewModel.Factory(app, app.container.appDao)
        )[ShareViewModel::class.java]

        cameraViewModel = ViewModelProvider(
            this,
            CameraViewModel.Factory(app, app.container.appDao) {
                viewModel.refreshLibrary()
            }
        )[CameraViewModel::class.java]

        lockCenterViewModel = ViewModelProvider(
            this,
            LockCenterViewModel.Factory(
                application = app,
                securityPreferences = app.container.securityPreferences,
                vaultRepository = app.container.vaultRepository
            )
        )[LockCenterViewModel::class.java]
        lockCenterViewModel.onMediaRestoredToGallery = { restoredType ->
            if (restoredType == VaultMediaType.PHOTO) {
                photoViewModel.refreshPhotos()
            } else {
                viewModel.refreshLibrary()
            }
        }

        downloaderViewModel = ViewModelProvider(
            this,
            DownloaderViewModel.Factory(
                engine = app.container.mediaDownloadEngine,
                resolver = com.example.downloader.MediaUrlResolver(
                    cookieProvider = { url ->
                        runCatching { android.webkit.CookieManager.getInstance().getCookie(url).orEmpty() }.getOrDefault("")
                    }
                ),
                statusAuthManager = com.example.security.OwnerAuthManager(
                    stateFile = java.io.File(filesDir, DownloaderViewModel.STATUS_STATE_FILE_NAME)
                )
            )
        )[DownloaderViewModel::class.java]

        lifecycleScope.launch {
            app.container.mediaDownloadEngine.completedEvents.collect { event ->
                if (event.kind == MediaKind.PHOTO) {
                    photoViewModel.refreshPhotos()
                } else {
                    viewModel.refreshLibrary()
                }
            }
        }

        wallpaperViewModel = ViewModelProvider(
            this,
            WallpaperViewModel.Factory(app)
        )[WallpaperViewModel::class.java]

        appUpdateViewModel = ViewModelProvider(
            this,
            AppUpdateViewModel.Factory(app)
        )[AppUpdateViewModel::class.java]

        runCatching {
            ContextCompat.registerReceiver(
                this,
                screenOffReceiver,
                IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }

        handleIncomingIntent(intent)

        setContent {
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            val locale = remember(settings.language) {
                Locale.forLanguageTag(settings.language.code)
            }
            val localizedContext = remember(locale) {
                createLocalizedContext(this@MainActivity, locale)
            }
            val layoutDir = if (settings.language == AppLanguage.URDU) {
                LayoutDirection.Rtl
            } else {
                LayoutDirection.Ltr
            }

            CompositionLocalProvider(
                LocalContext provides localizedContext,
                LocalConfiguration provides localizedContext.resources.configuration,
                LocalLayoutDirection provides layoutDir,
                LocalActivityResultRegistryOwner provides this@MainActivity,
                LocalOnBackPressedDispatcherOwner provides this@MainActivity
            ) {
                WaqasPlayerTheme(
                    themeMode = settings.themeMode,
                    language = settings.language
                ) {
                    WaqasPlayerRoot(
                        activity = this@MainActivity,
                        viewModel = viewModel,
                        photoViewModel = photoViewModel,
                        shareViewModel = shareViewModel,
                        cameraViewModel = cameraViewModel,
                        lockCenterViewModel = lockCenterViewModel,
                        downloaderViewModel = downloaderViewModel,
                        wallpaperViewModel = wallpaperViewModel,
                        appUpdateViewModel = appUpdateViewModel,
                        isInPipMode = inPipMode.value,
                        onEnterPip = { enterVideoPipMode() },
                        onPendingDeleteSet = { pendingDeleteItem = it },
                        getPendingDelete = { pendingDeleteItem },
                        clearPendingDelete = { pendingDeleteItem = null },
                        onPendingPhotosDeleteSet = { pendingDeletePhotos = it },
                        getPendingPhotosDelete = { pendingDeletePhotos },
                        clearPendingPhotosDelete = { pendingDeletePhotos = emptyList() }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::lockCenterViewModel.isInitialized) {
            lockCenterViewModel.onAppResumed()
        }
        if (::downloaderViewModel.isInitialized) {
            downloaderViewModel.checkStatusSessionExpiry()
        }
        if (::photoViewModel.isInitialized && photoViewModel.uiState.value.isGalleryOpen) {
            val full = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
            } else {
                ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            }
            val partial = !full && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
            photoViewModel.onPermissionChanged(full || partial, isPartial = partial)
        }
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            if (::lockCenterViewModel.isInitialized) {
                lockCenterViewModel.onAppBackgrounded()
            }
            if (::cameraViewModel.isInitialized) {
                cameraViewModel.lockCameraAccess()
            }
            if (::downloaderViewModel.isInitialized) {
                downloaderViewModel.lockStatusAccess()
            }
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenOffReceiver) }
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val pState = viewModel.playerState.value
        val cfg = viewModel.settings.value
        if (cfg.autoPipEnabled && pState.isPlayerScreenOpen && pState.isPlaying) {
            enterVideoPipMode()
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPipMode.value = isInPictureInPictureMode
    }

    private fun enterVideoPipMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        ) {
            val state = viewModel.playerState.value
            val aspect = if (state.videoWidth > 0 && state.videoHeight > 0) {
                val ratio = state.videoWidth.toFloat() / state.videoHeight.toFloat()
                when {
                    ratio > 2.3f -> Rational(23, 10)
                    ratio < 0.45f -> Rational(45, 100)
                    else -> Rational(state.videoWidth, state.videoHeight)
                }
            } else {
                Rational(16, 9)
            }
            runCatching {
                val params = PictureInPictureParams.Builder()
                    .setAspectRatio(aspect)
                    .build()
                enterPictureInPictureMode(params)
            }
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra(CameraRecordingService.EXTRA_OPEN_CAMERA, false)) {
            cameraViewModel.openCameraScreen()
            return
        }
        if (intent.getBooleanExtra(DownloadForegroundService.EXTRA_OPEN_DOWNLOADER, false)) {
            viewModel.setDestination(MainDestination.DOWNLOADER)
            return
        }
        if (intent.getBooleanExtra(com.example.player.PlaybackService.EXTRA_OPEN_MUSIC_PLAYER, false)) {
            val pState = viewModel.playerState.value
            if (pState.currentItem != null) {
                if (pState.isAudioOnlyMode || !pState.currentItem.isVideo) {
                    viewModel.playbackController.openFullMusicPlayer()
                } else {
                    viewModel.playbackController.openPlayerScreen()
                }
            } else {
                viewModel.setDestination(MainDestination.AUDIO)
            }
            return
        }
        when (intent.action) {
            Intent.ACTION_VIEW -> {
                intent.data?.let { uri ->
                    if (uri.scheme.equals("content", ignoreCase = true)) {
                        runCatching {
                            contentResolver.takePersistableUriPermission(
                                uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION
                            )
                        }
                    }
                    viewModel.playExternalUri(uri, intent.type)
                }
            }
            Intent.ACTION_SEND -> {
                if (intent.type?.startsWith("text/", ignoreCase = true) == true) {
                    val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty().trim()
                    if (sharedText.isNotEmpty()) {
                        downloaderViewModel.handleIncomingSharedLink(sharedText)
                        viewModel.setDestination(MainDestination.DOWNLOADER)
                        return
                    }
                }
                val streamUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                streamUri?.let { uri ->
                    if (uri.scheme.equals("content", ignoreCase = true)) {
                        runCatching {
                            contentResolver.takePersistableUriPermission(
                                uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION
                            )
                        }
                    }
                    viewModel.playExternalUri(uri, intent.type)
                }
            }
        }
    }

    private fun createLocalizedContext(base: Context, locale: Locale): Context {
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        val configContext = base.createConfigurationContext(config)
        return object : ContextWrapper(base) {
            override fun getResources(): Resources = configContext.resources
            override fun getAssets(): AssetManager = configContext.assets
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun WaqasPlayerRoot(
    activity: FragmentActivity,
    viewModel: MainViewModel,
    photoViewModel: PhotoGalleryViewModel,
    shareViewModel: ShareViewModel,
    cameraViewModel: CameraViewModel,
    lockCenterViewModel: LockCenterViewModel,
    downloaderViewModel: DownloaderViewModel,
    wallpaperViewModel: WallpaperViewModel,
    appUpdateViewModel: AppUpdateViewModel,
    isInPipMode: Boolean,
    onEnterPip: () -> Unit,
    onPendingDeleteSet: (MediaItemModel) -> Unit,
    getPendingDelete: () -> MediaItemModel?,
    clearPendingDelete: () -> Unit,
    onPendingPhotosDeleteSet: (List<PhotoItem>) -> Unit,
    getPendingPhotosDelete: () -> List<PhotoItem>,
    clearPendingPhotosDelete: () -> Unit
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val playerState by viewModel.playerState.collectAsStateWithLifecycle()
    val allVideos by viewModel.allVideos.collectAsStateWithLifecycle()
    val privateVideos by viewModel.privateVideos.collectAsStateWithLifecycle()
    val continueWatching by viewModel.continueWatching.collectAsStateWithLifecycle()
    val recentVideos by viewModel.recentVideos.collectAsStateWithLifecycle()
    val favoriteVideos by viewModel.favoriteVideos.collectAsStateWithLifecycle()
    val folders by viewModel.folders.collectAsStateWithLifecycle()
    val audioTracks by viewModel.audioTracks.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()
    val lockUiState by lockCenterViewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    // Protect Lock Center and optional self-lock from screenshots / Recents.
    // Do NOT apply FLAG_SECURE to the Camera / OwnerLockScreen overlay because FLAG_SECURE turns
    // the entire password screen and preview completely black on streaming emulators and capture displays.
    val shouldProtectScreen = uiState.destination == MainDestination.PRIVATE ||
        lockUiState.isAppSelfLocked
    LaunchedEffect(shouldProtectScreen) {
        if (shouldProtectScreen) {
            activity.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            activity.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    val vaultCoroutineScope = rememberCoroutineScope()
    var api29PendingDeleteQueue by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var pendingVaultDeleteScanPaths by remember { mutableStateOf<List<String>>(emptyList()) }
    var processApi29DeleteQueue: (() -> Unit)? = null

    val notifyGalleryAfterVaultDelete: () -> Unit = {
        runCatching {
            activity.contentResolver.notifyChange(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, null)
            activity.contentResolver.notifyChange(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, null)
        }
        val paths = pendingVaultDeleteScanPaths
        pendingVaultDeleteScanPaths = emptyList()
        if (paths.isNotEmpty()) {
            runCatching {
                MediaScannerConnection.scanFile(activity, paths.toTypedArray(), null, null)
            }
        }
        viewModel.refreshLibrary()
        photoViewModel.refreshPhotos()
        lockCenterViewModel.refreshGalleryPresence()
    }

    val vaultOriginalDeleteLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R && api29PendingDeleteQueue.isNotEmpty()) {
                val finished = api29PendingDeleteQueue.first()
                val rest = api29PendingDeleteQueue.drop(1)
                api29PendingDeleteQueue = rest
                vaultCoroutineScope.launch(Dispatchers.IO) {
                    runCatching { activity.contentResolver.delete(finished, null, null) }
                    withContext(Dispatchers.Main) {
                        if (rest.isNotEmpty()) {
                            processApi29DeleteQueue?.invoke()
                        } else {
                            notifyGalleryAfterVaultDelete()
                            viewModel.showToast("Original file(s) removed from mobile Gallery. Locked copies are safe inside Vault.")
                        }
                    }
                }
            } else {
                api29PendingDeleteQueue = emptyList()
                notifyGalleryAfterVaultDelete()
                viewModel.showToast("Original file(s) removed from mobile Gallery. Locked copies are safe inside Vault.")
            }
        } else {
            api29PendingDeleteQueue = emptyList()
            pendingVaultDeleteScanPaths = emptyList()
            viewModel.refreshLibrary()
            photoViewModel.refreshPhotos()
            lockCenterViewModel.refreshGalleryPresence()
            viewModel.showToast("Original stayed in Gallery. Open Video Vault anytime and tap 'Remove from Gallery'.")
        }
    }

    processApi29DeleteQueue = {
        val next = api29PendingDeleteQueue.firstOrNull()
        if (next != null) {
            vaultCoroutineScope.launch(Dispatchers.IO) {
                var recoverySender: android.content.IntentSender? = null
                try {
                    activity.contentResolver.delete(next, null, null)
                } catch (e: SecurityException) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                        e is android.app.RecoverableSecurityException
                    ) {
                        recoverySender = e.userAction.actionIntent.intentSender
                    }
                } catch (_: Throwable) {
                }
                withContext(Dispatchers.Main) {
                    if (recoverySender != null) {
                        val launched = runCatching {
                            vaultOriginalDeleteLauncher.launch(
                                IntentSenderRequest.Builder(recoverySender).build()
                            )
                        }.isSuccess
                        if (!launched) {
                            api29PendingDeleteQueue = api29PendingDeleteQueue.drop(1)
                            if (api29PendingDeleteQueue.isNotEmpty()) {
                                processApi29DeleteQueue?.invoke()
                            } else {
                                notifyGalleryAfterVaultDelete()
                            }
                        }
                    } else {
                        api29PendingDeleteQueue = api29PendingDeleteQueue.drop(1)
                        if (api29PendingDeleteQueue.isNotEmpty()) {
                            processApi29DeleteQueue?.invoke()
                        } else {
                            notifyGalleryAfterVaultDelete()
                            viewModel.showToast("Original file(s) removed from mobile Gallery. Locked copies are safe inside Vault.")
                        }
                    }
                }
            }
        }
    }

    val requestGalleryRemovalForVault: (List<Uri>) -> Unit = { uris ->
        vaultCoroutineScope.launch(Dispatchers.IO) {
            // Do NOT pre-filter canonical URIs through mediaStoreUriExists(), because Scoped Storage /
            // OEM ROMs can return 0 rows or throw SecurityException on query() while createDeleteRequest still works.
            val candidateUris = uris
                .filter { it.scheme.equals("content", ignoreCase = true) }
                .distinct()

            if (candidateUris.isEmpty()) {
                withContext(Dispatchers.Main) {
                    viewModel.refreshLibrary()
                    photoViewModel.refreshPhotos()
                    lockCenterViewModel.refreshGalleryPresence()
                    viewModel.showToast("Locked inside Vault. Original is already removed or not linked to Gallery.")
                }
                return@launch
            }

            // Snapshot _DATA paths BEFORE deleting so MediaScanner can clear OEM Gallery thumbnails right after removal.
            val pathsToScan = lockCenterViewModel.vaultRepository.queryDataPathsForScan(candidateUris)

            // Try direct MediaStore delete first (succeeds immediately with zero popup for app-owned files).
            // Count as deleted ONLY when deletedRows > 0 — never treat 0 rows as success on OEM ROMs.
            var directDeleted = 0
            val needsApproval = mutableListOf<Uri>()
            candidateUris.forEach { uri ->
                try {
                    val deletedRows = activity.contentResolver.delete(uri, null, null)
                    if (deletedRows > 0) {
                        directDeleted++
                    } else {
                        needsApproval.add(uri)
                    }
                } catch (_: SecurityException) {
                    needsApproval.add(uri)
                } catch (_: Throwable) {
                    needsApproval.add(uri)
                }
            }

            // On Android 11+, prepare createDeleteRequest off the main thread; if a batch contains one stale URI,
            // fall back to filtering only URIs individually accepted by MediaStore.createDeleteRequest.
            var deleteIntentSender: android.content.IntentSender? = null
            var deleteRequestError: Throwable? = null
            if (needsApproval.isNotEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val batchAttempt = runCatching {
                    MediaStore.createDeleteRequest(activity.contentResolver, needsApproval)
                }
                if (batchAttempt.isSuccess) {
                    deleteIntentSender = batchAttempt.getOrNull()?.intentSender
                } else {
                    val validUris = needsApproval.filter { u ->
                        runCatching {
                            MediaStore.createDeleteRequest(activity.contentResolver, listOf(u))
                        }.isSuccess
                    }
                    if (validUris.isNotEmpty()) {
                        val validAttempt = runCatching {
                            MediaStore.createDeleteRequest(activity.contentResolver, validUris)
                        }
                        deleteIntentSender = validAttempt.getOrNull()?.intentSender
                        deleteRequestError = validAttempt.exceptionOrNull()
                    } else {
                        deleteRequestError = batchAttempt.exceptionOrNull()
                    }
                }
            }

            withContext(Dispatchers.Main) {
                if (directDeleted > 0) {
                    pendingVaultDeleteScanPaths = (pendingVaultDeleteScanPaths + pathsToScan).distinct()
                    if (needsApproval.isEmpty()) {
                        notifyGalleryAfterVaultDelete()
                        viewModel.showToast("Removed $directDeleted original file(s) from mobile Gallery. Locked copy is safe in Vault.")
                    } else {
                        viewModel.refreshLibrary()
                        photoViewModel.refreshPhotos()
                        lockCenterViewModel.refreshGalleryPresence()
                    }
                }
                if (needsApproval.isEmpty()) {
                    if (directDeleted == 0) {
                        viewModel.showToast("Locked inside Vault. Original could not be removed automatically — retry from Video Vault.")
                    }
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val sender = deleteIntentSender
                    if (sender != null) {
                        pendingVaultDeleteScanPaths = (pendingVaultDeleteScanPaths + pathsToScan).distinct()
                        runCatching {
                            vaultOriginalDeleteLauncher.launch(
                                IntentSenderRequest.Builder(sender).build()
                            )
                        }.onFailure { err ->
                            pendingVaultDeleteScanPaths = emptyList()
                            lockCenterViewModel.refreshGalleryPresence()
                            viewModel.showToast("Gallery removal request failed: ${err.message ?: "unsupported file URI"}")
                        }
                    } else {
                        lockCenterViewModel.refreshGalleryPresence()
                        viewModel.showToast("Gallery removal request failed: ${deleteRequestError?.message ?: "unsupported file URI"}")
                    }
                } else {
                    pendingVaultDeleteScanPaths = (pendingVaultDeleteScanPaths + pathsToScan).distinct()
                    api29PendingDeleteQueue = needsApproval
                    processApi29DeleteQueue?.invoke()
                }
            }
        }
    }

    // Automatically remove originals from mobile Gallery as soon as encryption + SHA-256 verification completes
    LaunchedEffect(lockUiState.pendingOriginalDeleteUris) {
        if (lockUiState.pendingOriginalDeleteUris.isNotEmpty()) {
            val uris = lockUiState.pendingOriginalDeleteUris.mapNotNull { runCatching { Uri.parse(it) }.getOrNull() }
            lockCenterViewModel.clearPendingOriginalDeletes()
            if (uris.isNotEmpty()) {
                requestGalleryRemovalForVault(uris)
            }
        }
    }

    // Surface Vault status messages when locking/unlocking from outside the Private Vault screen
    LaunchedEffect(lockUiState.statusMessage, uiState.destination) {
        val msg = lockUiState.statusMessage
        if (msg != null && uiState.destination != MainDestination.PRIVATE) {
            viewModel.showToast(msg)
            lockCenterViewModel.clearStatusMessage()
        }
    }

    val requiredPermissions = remember {
        buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                add(Manifest.permission.READ_MEDIA_VIDEO)
                add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                add(Manifest.permission.READ_MEDIA_AUDIO)
                add(Manifest.permission.POST_NOTIFICATIONS)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.READ_MEDIA_VIDEO)
                add(Manifest.permission.READ_MEDIA_AUDIO)
                add(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }.toTypedArray()
    }

    val mediaPermissionCheck = {
        val fullVideo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(activity, Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(activity, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
        val partialVisual = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            ContextCompat.checkSelfPermission(activity, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
        fullVideo || partialVisual
    }

    val audioPermissions = remember {
        buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.READ_MEDIA_AUDIO)
                add(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }.toTypedArray()
    }

    val audioPermissionCheck = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(activity, Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(activity, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    var hasAudioPermission by remember { mutableStateOf(audioPermissionCheck()) }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        val granted = audioPermissionCheck()
        hasAudioPermission = granted
        if (granted) {
            viewModel.refreshLibrary()
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        hasAudioPermission = audioPermissionCheck()
        viewModel.onPermissionStatusChanged(mediaPermissionCheck())
    }

    LaunchedEffect(Unit) {
        val granted = mediaPermissionCheck()
        hasAudioPermission = audioPermissionCheck()
        viewModel.onPermissionStatusChanged(granted)
        if (!granted) {
            kotlinx.coroutines.delay(450)
            permissionLauncher.launch(requiredPermissions)
        }
    }

    LaunchedEffect(audioTracks) {
        if (audioTracks.isNotEmpty()) {
            viewModel.playbackController.restoreLastMusicSessionIfIdle(audioTracks)
        }
    }

    // SAF picker for external video/audio/USB/SD card
    val openMediaLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                activity.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            viewModel.playExternalUri(uri)
        }
    }

    // SAF picker for external SRT / ASS / SSA / VTT subtitles
    val openSubtitleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            var name = uri.lastPathSegment?.substringAfterLast('/') ?: "subtitle.srt"
            runCatching {
                activity.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { c ->
                        if (c.moveToFirst()) {
                            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0) c.getString(idx)?.let { name = it }
                        }
                    }
            }
            viewModel.playbackController.loadExternalSubtitle(uri, name)
        }
    }

    // Scoped storage delete request launcher (Android 11+)
    val deleteRequestLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val pending = getPendingDelete()
        clearPendingDelete()
        if (result.resultCode == android.app.Activity.RESULT_OK && pending != null) {
            viewModel.onSystemDeleteCompleted(pending)
        }
    }

    fun shareItem(item: MediaItemModel) {
        runCatching {
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = item.mimeType.ifBlank { if (item.isVideo) "video/*" else "audio/*" }
                putExtra(Intent.EXTRA_STREAM, item.uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(Intent.createChooser(sendIntent, "Share ${item.title}"))
        }.onFailure {
            viewModel.showToast("Unable to share this file")
        }
    }

    fun launchSystemDeleteApproval(item: MediaItemModel) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                onPendingDeleteSet(item)
                val pi = MediaStore.createDeleteRequest(activity.contentResolver, listOf(item.uri))
                deleteRequestLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
            }.onFailure {
                clearPendingDelete()
                viewModel.showToast("Android denied deleting this file")
            }
        } else {
            viewModel.showToast("Permission required to delete this file")
        }
    }

    val photoUiState by photoViewModel.uiState.collectAsStateWithLifecycle()
    val allPhotos by photoViewModel.allPhotos.collectAsStateWithLifecycle()
    val favoritePhotos by photoViewModel.favoritePhotos.collectAsStateWithLifecycle()
    val photoAlbums by photoViewModel.albums.collectAsStateWithLifecycle()
    val isScanningPhotos by photoViewModel.isScanning.collectAsStateWithLifecycle()

    val photoPermissions = remember {
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
            )
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    val photoFullPermissionCheck = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(activity, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(activity, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    val photoPartialPermissionCheck = {
        !photoFullPermissionCheck() &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            ContextCompat.checkSelfPermission(activity, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
    }

    val photoPermissionCheck = {
        photoFullPermissionCheck() || photoPartialPermissionCheck()
    }

    val photoPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        photoViewModel.onPermissionChanged(photoPermissionCheck(), isPartial = photoPartialPermissionCheck())
    }

    // Scoped storage delete request launcher for photos (Android 11+)
    val photoDeleteRequestLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val pending = getPendingPhotosDelete()
        clearPendingPhotosDelete()
        if (result.resultCode == android.app.Activity.RESULT_OK && pending.isNotEmpty()) {
            photoViewModel.onSystemDeleteCompleted(pending)
        }
    }

    fun sharePhotos(photos: List<PhotoItem>) {
        if (photos.isEmpty()) return
        runCatching {
            val intent = if (photos.size == 1) {
                val p = photos.first()
                Intent(Intent.ACTION_SEND).apply {
                    type = p.mimeType.ifBlank { "image/*" }
                    putExtra(Intent.EXTRA_STREAM, p.uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = "image/*"
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(photos.map { it.uri }))
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            activity.startActivity(Intent.createChooser(intent, "Share Photo(s)"))
        }.onFailure {
            photoViewModel.showToast("Unable to share selected photo(s)")
        }
    }

    fun launchPhotoDeleteApproval(photos: List<PhotoItem>) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                onPendingPhotosDeleteSet(photos)
                val pi = MediaStore.createDeleteRequest(activity.contentResolver, photos.map { it.uri })
                photoDeleteRequestLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
            }.onFailure {
                clearPendingPhotosDelete()
                photoViewModel.showToast("Android denied deleting selected photo(s)")
            }
        } else {
            photoViewModel.showToast("Permission required to delete photo(s)")
        }
    }

    // Show Snackbar toasts
    LaunchedEffect(uiState.toastMessage) {
        val msg = uiState.toastMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearToast()
        }
    }

    // Full-screen Photo Viewer (Home -> Photos Gallery -> Full-screen Photo Viewer)
    if (photoUiState.isGalleryOpen && photoUiState.isViewerOpen) {
        PhotoViewerScreen(
            photos = photoUiState.viewerPhotos,
            initialIndex = photoUiState.viewerStartIndex,
            onClose = { photoViewModel.closeViewer() },
            onToggleFavorite = { photoViewModel.toggleFavorite(it) },
            onShare = { sharePhotos(listOf(it)) },
            onDelete = { photoViewModel.requestDelete(listOf(it)) }
        )
        if (photoUiState.showDeleteDialog && photoUiState.pendingDeletePhotos.isNotEmpty()) {
            DeleteConfirmDialog(
                itemName = photoUiState.pendingDeletePhotos.first().displayName,
                onConfirm = { photoViewModel.confirmDelete { launchPhotoDeleteApproval(it) } },
                onDismiss = { photoViewModel.dismissDeleteDialog() }
            )
        }
        return
    }

    // Dedicated Full-screen Photo Gallery Page (strictly PHOTOS ONLY, zero videos)
    if (photoUiState.isGalleryOpen) {
        LaunchedEffect(Unit) {
            val granted = photoPermissionCheck()
            val isPartial = photoPartialPermissionCheck()
            photoViewModel.onPermissionChanged(granted, isPartial = isPartial)
            if (!granted) {
                photoPermissionLauncher.launch(photoPermissions)
            }
        }
        PhotoGalleryScreen(
            uiState = photoUiState,
            allPhotos = allPhotos,
            favoritePhotos = favoritePhotos,
            albums = photoAlbums,
            isScanning = isScanningPhotos,
            onCloseGallery = { photoViewModel.closeGallery() },
            onRequestPermission = { photoPermissionLauncher.launch(photoPermissions) },
            onOpenSettings = {
                runCatching {
                    val intent = Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", activity.packageName, null)
                    ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                    activity.startActivity(intent)
                }
            },
            onRefresh = {
                photoViewModel.onPermissionChanged(photoPermissionCheck(), isPartial = photoPartialPermissionCheck())
                photoViewModel.refreshPhotos()
            },
            onSelectTab = { photoViewModel.selectTab(it) },
            onOpenAlbum = { photoViewModel.openAlbum(it) },
            onPhotoClick = { list, index -> photoViewModel.openViewer(list, index) },
            onPhotoLongClick = { photoViewModel.toggleSelection(it) },
            onSelectAll = { photoViewModel.selectAll(it) },
            onClearSelection = { photoViewModel.clearSelection() },
            onSharePhotos = { sharePhotos(it) },
            onFavoriteSelected = { photoViewModel.favoriteSelected(it) },
            onRequestDelete = { photoViewModel.requestDelete(it) },
            onConfirmDelete = { photoViewModel.confirmDelete { launchPhotoDeleteApproval(it) } },
            onDismissDelete = { photoViewModel.dismissDeleteDialog() },
            onClearToast = { photoViewModel.clearToast() }
        )
        return
    }

    // Camera Video Recorder state, permissions & delete launcher
    val cameraUiState by cameraViewModel.uiState.collectAsStateWithLifecycle()
    val cameraOwnerState by cameraViewModel.ownerAuthState.collectAsStateWithLifecycle()
    val cameraRecordings by cameraViewModel.recordings.collectAsStateWithLifecycle()
    val downloaderUiState by downloaderViewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(uiState.destination, cameraUiState.isScreenOpen) {
        if (uiState.destination != MainDestination.DOWNLOADER || cameraUiState.isScreenOpen) {
            downloaderViewModel.lockStatusAccess()
        }
    }

    LaunchedEffect(downloaderUiState.isStatusUnlocked, downloaderUiState.statusUnlockedAtMs) {
        if (downloaderUiState.isStatusUnlocked) {
            val remainingMs = (DownloaderViewModel.STATUS_SESSION_TIMEOUT_MS -
                (System.currentTimeMillis() - downloaderUiState.statusUnlockedAtMs))
                .coerceAtLeast(0L)
            kotlinx.coroutines.delay(remainingMs)
            downloaderViewModel.checkStatusSessionExpiry()
        }
    }

    val cameraPermissions = remember {
        buildList {
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()
    }

    val refreshCameraPermissions = {
        val hasCam = ContextCompat.checkSelfPermission(activity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val hasMic = ContextCompat.checkSelfPermission(activity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val hasNotif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true
        cameraViewModel.updatePermissions(hasCam, hasMic, hasNotif)
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshCameraPermissions()
    }

    val cameraDeleteLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            cameraViewModel.onSystemDeleteCompleted()
        }
    }

    val openCameraRecorderAction = {
        refreshCameraPermissions()
        cameraViewModel.openCameraScreen()
    }

    // Full-screen Camera Video Recorder Page — protected strictly by fixed owner password.
    if (cameraUiState.isScreenOpen) {
        if (!cameraUiState.isUnlocked) {
            OwnerLockScreen(
                activity = activity,
                ownerState = cameraOwnerState,
                biometricCaps = com.example.security.BiometricCapabilityStatus(),
                fingerprintPrefEnabled = false,
                facePrefEnabled = false,
                isVerifying = cameraUiState.isVerifyingPassword,
                onVerifyPassword = { password -> cameraViewModel.verifyRecordingPassword(password) },
                onBiometricAuthenticated = { false },
                onBackPressed = { cameraViewModel.closeCameraScreen() }
            )
            return
        }
        LaunchedEffect(Unit) {
            refreshCameraPermissions()
        }
        CameraRecorderScreen(
            uiState = cameraUiState,
            recordings = cameraRecordings,
            onClose = { cameraViewModel.closeCameraScreen() },
            onRequestPermissions = { cameraPermissionLauncher.launch(cameraPermissions) },
            onAttachPreview = { owner, view -> cameraViewModel.attachPreview(owner, view) },
            onPreviewStreamStateChanged = { isStreaming -> cameraViewModel.onPreviewStreamStateChanged(isStreaming) },
            onPreviewStopped = { cameraViewModel.onPreviewStopped() },
            onStartRecording = { cameraViewModel.startRecording() },
            onPauseOrResume = { cameraViewModel.pauseOrResumeRecording() },
            onStopRecording = { cameraViewModel.stopRecording() },
            onCapturePhoto = { cameraViewModel.capturePhoto() },
            onSwitchCamera = { cameraViewModel.switchCamera() },
            onToggleTorch = { cameraViewModel.toggleTorch() },
            onToggleMic = { cameraViewModel.toggleMic() },
            onSetZoom = { cameraViewModel.setZoom(it) },
            onSetResolution = { cameraViewModel.setResolution(it) },
            onSetFps = { cameraViewModel.setFps(it) },
            onSetQualityLevel = { cameraViewModel.setQualityLevel(it) },
            onSetSaveLocation = { cameraViewModel.setSaveLocation(it) },
            onShowRecordings = { cameraViewModel.setShowRecordings(it) },
            onRefreshRecordings = { cameraViewModel.refreshRecordings() },
            onPlayRecording = { item ->
                cameraViewModel.closeCameraScreen()
                viewModel.playExternalUri(item.uri, item.mimeType)
            },
            onShareRecording = { item ->
                runCatching {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = item.mimeType.ifBlank { "video/mp4" }
                        putExtra(Intent.EXTRA_STREAM, item.uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    activity.startActivity(Intent.createChooser(intent, "Share ${item.displayName}"))
                }.onFailure {
                    viewModel.showToast("Unable to share recording")
                }
            },
            onToggleFavorite = { cameraViewModel.toggleFavorite(it) },
            onRenameRecording = { item, newName -> cameraViewModel.renameRecording(item, newName) },
            onDeleteRecording = { item ->
                cameraViewModel.deleteRecording(item) { uri, _ ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        runCatching {
                            val pi = MediaStore.createDeleteRequest(activity.contentResolver, listOf(uri))
                            cameraDeleteLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                        }.onFailure {
                            viewModel.showToast("Android denied deleting this recording")
                        }
                    }
                }
            },
            onClearMessages = { cameraViewModel.clearMessages() }
        )
        return
    }

    // Media Downloader > Status Page — protected strictly by the exact same permanent owner password.
    // Other pages and Downloader tabs (Home, Browser, Queue) remain freely accessible.
    if (uiState.destination == MainDestination.DOWNLOADER &&
        downloaderUiState.activeTab == com.example.downloader.DownloaderTab.STATUS &&
        !downloaderUiState.isStatusUnlocked
    ) {
        OwnerLockScreen(
            activity = activity,
            ownerState = downloaderUiState.statusAuthState,
            biometricCaps = com.example.security.BiometricCapabilityStatus(),
            fingerprintPrefEnabled = false,
            facePrefEnabled = false,
            isVerifying = downloaderUiState.isVerifyingStatusPassword,
            title = "WhatsApp Status Saver",
            subtitle = "WAQAS POS SOFTWARE · Status Access Protected",
            onVerifyPassword = { password -> downloaderViewModel.verifyStatusPassword(password) },
            onBiometricAuthenticated = { false },
            onBackPressed = {
                downloaderViewModel.lockStatusAccess()
                downloaderViewModel.selectTab(com.example.downloader.DownloaderTab.HOME)
            }
        )
        return
    }

    // Full-screen video player overlay
    if (playerState.isPlayerScreenOpen && playerState.currentItem != null) {
        VideoPlayerScreen(
            activity = activity,
            controller = viewModel.playbackController,
            playerState = playerState,
            settings = settings,
            isInPipMode = isInPipMode,
            onClose = { viewModel.playbackController.closePlayerUi(settings.backgroundPlaybackEnabled) },
            onEnterPip = onEnterPip,
            onMinimizeFloating = { viewModel.playbackController.minimizeToFloating() },
            onBackgroundAudio = {
                viewModel.playbackController.switchToBackgroundAudio()
                viewModel.setDestination(MainDestination.AUDIO)
            },
            onPickSubtitleFile = {
                openSubtitleLauncher.launch(arrayOf("*/*"))
            },
            onUpdateSubtitleStyle = { viewModel.setSubtitleStyle(it) }
        )
        return
    }

    // Full-screen Music Player overlay
    if (playerState.isFullMusicPlayerOpen && playerState.currentItem != null) {
        val currentTrack = playerState.currentItem!!
        val isTrackFavorite = audioTracks.firstOrNull { it.uriString == currentTrack.uriString }?.isFavorite
            ?: allVideos.firstOrNull { it.uriString == currentTrack.uriString }?.isFavorite
            ?: currentTrack.isFavorite
        FullMusicPlayerScreen(
            playerState = playerState,
            isFavorite = isTrackFavorite,
            onClose = { viewModel.playbackController.closeFullMusicPlayer() },
            onTogglePlayPause = { viewModel.playbackController.togglePlayPause() },
            onNext = { viewModel.playbackController.playNext() },
            onPrevious = { viewModel.playbackController.playPrevious() },
            onSeek = { viewModel.playbackController.seekTo(it) },
            onToggleShuffle = { viewModel.playbackController.toggleShuffle() },
            onCycleRepeat = { viewModel.playbackController.cycleRepeatMode() },
            onSpeedChange = { viewModel.playbackController.setPlaybackSpeed(it) },
            onSleepTimer = { viewModel.playbackController.setSleepTimerMinutes(it) },
            onToggleFavorite = { viewModel.toggleFavorite(currentTrack.copy(isFavorite = isTrackFavorite)) },
            onAddToPlaylist = { viewModel.openAddToPlaylistDialog(currentTrack) },
            onPlayQueueIndex = { viewModel.playbackController.playQueueIndex(it) },
            onRemoveQueueIndex = { viewModel.playbackController.removeFromQueue(it) },
            onStop = { viewModel.playbackController.stopPlayback() }
        )
        val dialogItemOverlay = uiState.activeItemForDialog
        if (uiState.showCreatePlaylistDialog) {
            CreatePlaylistDialog(
                onConfirm = { viewModel.createPlaylist(it) },
                onDismiss = { viewModel.dismissDialogs() }
            )
        }
        if (uiState.showAddToPlaylistDialog && dialogItemOverlay != null) {
            AddToPlaylistDialog(
                playlists = playlists,
                onSelect = { plId -> viewModel.addItemToPlaylist(plId, dialogItemOverlay) },
                onCreateNew = { viewModel.setShowCreatePlaylistDialog(true) },
                onDismiss = { viewModel.dismissDialogs() }
            )
        }
        return
    }

    val openPhotoGalleryAction = {
        val granted = photoPermissionCheck()
        photoViewModel.onPermissionChanged(granted, isPartial = photoPartialPermissionCheck())
        photoViewModel.openGallery()
    }

    val navItems = listOf(
        Triple(MainDestination.VIDEOS, R.string.nav_videos, Icons.Rounded.VideoLibrary),
        Triple(MainDestination.PHOTOS, R.string.nav_photos, Icons.Rounded.PhotoLibrary),
        Triple(MainDestination.AUDIO, R.string.nav_music, Icons.Rounded.Audiotrack),
        Triple(MainDestination.DOWNLOADER, R.string.nav_downloads, Icons.Rounded.Download),
        Triple(MainDestination.SHARE, R.string.nav_share, Icons.Rounded.SwapHoriz)
    )
    val railItems = listOf(
        Triple(MainDestination.VIDEOS, R.string.nav_videos, Icons.Rounded.VideoLibrary),
        Triple(MainDestination.PHOTOS, R.string.nav_photos, Icons.Rounded.PhotoLibrary),
        Triple(MainDestination.AUDIO, R.string.nav_music, Icons.Rounded.Audiotrack),
        Triple(MainDestination.DOWNLOADER, R.string.nav_downloads, Icons.Rounded.Download),
        Triple(MainDestination.CAMERA, R.string.nav_camera, Icons.Rounded.Videocam),
        Triple(MainDestination.EDITOR, R.string.nav_editor, Icons.Rounded.AutoFixHigh),
        Triple(MainDestination.WALLPAPERS, R.string.nav_wallpapers, Icons.Rounded.Wallpaper),
        Triple(MainDestination.FOLDERS, R.string.nav_folders, Icons.Rounded.Folder),
        Triple(MainDestination.SHARE, R.string.nav_share, Icons.Rounded.SwapHoriz),
        Triple(MainDestination.SETTINGS, R.string.nav_settings, Icons.Rounded.Settings)
    )

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isExpanded = maxWidth >= 600.dp

        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                if (!isExpanded) {
                    Column(
                        modifier = Modifier
                            .background(MaterialTheme.colorScheme.surface)
                            .windowInsetsPadding(WindowInsets.navigationBars)
                    ) {
                        if (playerState.currentItem != null && !playerState.isFloatingMiniMode && uiState.destination != MainDestination.AUDIO) {
                            PersistentMiniPlayer(
                                playerState = playerState,
                                onExpand = {
                                    if (playerState.currentItem?.isVideo == true && !playerState.isAudioOnlyMode) {
                                        viewModel.playbackController.openPlayerScreen()
                                    } else {
                                        viewModel.playbackController.openFullMusicPlayer()
                                    }
                                },
                                onTogglePlayPause = { viewModel.playbackController.togglePlayPause() },
                                onNext = { viewModel.playbackController.playNext() },
                                onStop = { viewModel.playbackController.stopPlayback() }
                            )
                        }
                        NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                            navItems.forEach { (dest, labelRes, icon) ->
                                NavigationBarItem(
                                    selected = uiState.destination == dest,
                                    onClick = {
                                        if (dest == MainDestination.PHOTOS) {
                                            openPhotoGalleryAction()
                                        } else {
                                            viewModel.setDestination(dest)
                                        }
                                    },
                                    icon = { Icon(icon, contentDescription = stringResource(labelRes)) },
                                    label = { Text(stringResource(labelRes), maxLines = 1) },
                                    modifier = Modifier.testTag("nav_${dest.name.lowercase()}")
                                )
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (isExpanded) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        railItems.forEach { (dest, labelRes, icon) ->
                            NavigationRailItem(
                                selected = uiState.destination == dest,
                                onClick = {
                                    when (dest) {
                                        MainDestination.PHOTOS -> openPhotoGalleryAction()
                                        MainDestination.CAMERA -> openCameraRecorderAction()
                                        else -> viewModel.setDestination(dest)
                                    }
                                },
                                icon = { Icon(icon, contentDescription = stringResource(labelRes)) },
                                label = { Text(stringResource(labelRes), maxLines = 1) },
                                modifier = Modifier.testTag("rail_${dest.name.lowercase()}")
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    when (uiState.destination) {
                        MainDestination.VIDEOS, MainDestination.PHOTOS, MainDestination.CAMERA -> {
                            HomeLibraryScreen(
                                uiState = uiState,
                                settings = settings,
                                allVideos = allVideos,
                                continueWatching = continueWatching,
                                recentVideos = recentVideos,
                                favoriteVideos = favoriteVideos,
                                playlists = playlists,
                                isScanning = isScanning,
                                isExpandedScreen = isExpanded,
                                onSelectTab = { viewModel.setTab(it) },
                                onSearchToggle = { viewModel.setSearchActive(it) },
                                onSearchQueryChange = { viewModel.updateSearchQuery(it) },
                                onOpenSort = { viewModel.setShowSortSheet(true) },
                                onToggleLayout = { viewModel.toggleGridLayout() },
                                onRefresh = { viewModel.refreshLibrary() },
                                onOpenFilePicker = { openMediaLauncher.launch(arrayOf("video/*", "audio/*")) },
                                onOpenPhotoGallery = openPhotoGalleryAction,
                                onOpenCameraRecorder = openCameraRecorderAction,
                                onOpenEditor = { viewModel.setDestination(MainDestination.EDITOR) },
                                onOpenWallpapers = { viewModel.setDestination(MainDestination.WALLPAPERS) },
                                isCameraRecordingActive = cameraUiState.recordingState == RecordingState.RECORDING ||
                                    cameraUiState.recordingState == RecordingState.PAUSED,
                                onOpenPrivateFolder = { viewModel.setDestination(MainDestination.PRIVATE) },
                                onOpenSettings = { viewModel.setDestination(MainDestination.SETTINGS) },
                                onOpenFolders = { viewModel.setDestination(MainDestination.FOLDERS) },
                                onRequestPermission = { permissionLauncher.launch(requiredPermissions) },
                                onPlayVideo = { item, queue -> viewModel.playVideo(item, queue) },
                                onToggleFavorite = { viewModel.toggleFavorite(it) },
                                onShare = { shareItem(it) },
                                onRename = { viewModel.openRenameDialog(it) },
                                onDelete = { viewModel.openDeleteDialog(it) },
                                onInfo = { viewModel.openInfoDialog(it) },
                                onAddPlaylist = { viewModel.openAddToPlaylistDialog(it) },
                                onAddQueue = { viewModel.playbackController.addToQueue(it) },
                                onPlayAudio = { item, queue -> viewModel.playAsAudio(item, queue) },
                                onMovePrivate = { item ->
                                    viewModel.showToast("Locking & encrypting video in Vault…")
                                    lockCenterViewModel.importMedia(listOf(item.uri), VaultMediaType.VIDEO)
                                },
                                onCreatePlaylist = { viewModel.setShowCreatePlaylistDialog(true) },
                                onOpenPlaylist = { viewModel.openPlaylist(it) },
                                onDeletePlaylist = { viewModel.deletePlaylist(it) },
                                onRemoveFromPlaylist = { plId, uri -> viewModel.removeItemFromPlaylist(plId, uri) },
                                getScrollPosition = viewModel::getScrollPosition,
                                onSaveScrollPosition = viewModel::saveScrollPosition
                            )
                        }
                        MainDestination.EDITOR -> {
                            StudioEditorRootScreen(
                                onPlayExportedVideo = { uri, mime ->
                                    viewModel.playExternalUri(uri, mime)
                                },
                                onOpenPhotosGallery = openPhotoGalleryAction,
                                onShareMedia = { uri, mime, title ->
                                    runCatching {
                                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                            type = mime.ifBlank { "*/*" }
                                            putExtra(Intent.EXTRA_STREAM, uri)
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        activity.startActivity(Intent.createChooser(shareIntent, "Share $title"))
                                    }.onFailure {
                                        viewModel.showToast("Unable to share file.")
                                    }
                                },
                                onMediaExported = { exportedMode ->
                                    when (exportedMode) {
                                        EditorMode.PHOTO -> photoViewModel.refreshPhotos()
                                        else -> viewModel.refreshLibrary()
                                    }
                                },
                                onShowMessage = { msg -> viewModel.showToast(msg) },
                                onBack = { viewModel.setDestination(MainDestination.VIDEOS) }
                            )
                        }
                        MainDestination.WALLPAPERS -> {
                            WallpaperHubScreen(
                                viewModel = wallpaperViewModel,
                                onBack = { viewModel.setDestination(MainDestination.VIDEOS) },
                                onShareFile = { file, mime ->
                                    runCatching {
                                        val uri = FileProvider.getUriForFile(
                                            activity,
                                            "${activity.packageName}.fileprovider",
                                            file
                                        )
                                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                            type = mime.ifBlank { "image/jpeg" }
                                            putExtra(Intent.EXTRA_STREAM, uri)
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        activity.startActivity(Intent.createChooser(shareIntent, "Share Wallpaper"))
                                    }.onFailure {
                                        viewModel.showToast("Unable to share wallpaper.")
                                    }
                                },
                                onSavedToGallery = { photoViewModel.refreshPhotos() },
                                onShowMessage = { msg -> viewModel.showToast(msg) }
                            )
                        }
                        MainDestination.FOLDERS -> {
                            FoldersScreen(
                                folders = folders,
                                allVideos = allVideos,
                                selectedFolder = uiState.selectedFolder,
                                onSelectFolder = { viewModel.openFolder(it) },
                                onOpenFilePicker = { openMediaLauncher.launch(arrayOf("video/*", "audio/*")) },
                                onPlayVideo = { item, queue -> viewModel.playVideo(item, queue) },
                                onToggleFavorite = { viewModel.toggleFavorite(it) },
                                onShare = { shareItem(it) },
                                onRename = { viewModel.openRenameDialog(it) },
                                onDelete = { viewModel.openDeleteDialog(it) },
                                onInfo = { viewModel.openInfoDialog(it) },
                                onAddPlaylist = { viewModel.openAddToPlaylistDialog(it) },
                                onAddQueue = { viewModel.playbackController.addToQueue(it) },
                                onPlayAudio = { item, queue -> viewModel.playAsAudio(item, queue) },
                                onMovePrivate = { item ->
                                    viewModel.showToast("Locking & encrypting video in Vault…")
                                    lockCenterViewModel.importMedia(listOf(item.uri), VaultMediaType.VIDEO)
                                },
                                getScrollPosition = viewModel::getScrollPosition,
                                onSaveScrollPosition = viewModel::saveScrollPosition,
                                onBack = { viewModel.setDestination(MainDestination.VIDEOS) }
                            )
                        }
                        MainDestination.AUDIO -> {
                            LaunchedEffect(Unit) {
                                hasAudioPermission = audioPermissionCheck()
                            }
                            AudioPlayerScreen(
                                tracks = audioTracks,
                                playlists = playlists,
                                playerState = playerState,
                                hasAudioPermission = hasAudioPermission,
                                onRequestPermission = { audioPermissionLauncher.launch(audioPermissions) },
                                onRefresh = { viewModel.refreshLibrary() },
                                onPlayTrack = { item, queue ->
                                    viewModel.playbackController.playItem(
                                        item = item,
                                        queue = queue,
                                        audioOnly = true,
                                        openPlayerScreen = false
                                    )
                                    viewModel.playbackController.openFullMusicPlayer()
                                },
                                onPlayShuffled = { queue ->
                                    viewModel.playbackController.playShuffled(queue)
                                },
                                onOpenFullPlayer = { viewModel.playbackController.openFullMusicPlayer() },
                                onToggleFavorite = { viewModel.toggleFavorite(it) },
                                onAddToQueue = { viewModel.playbackController.addToQueue(it) },
                                onAddToPlaylist = { viewModel.openAddToPlaylistDialog(it) },
                                onCreatePlaylist = { viewModel.setShowCreatePlaylistDialog(true) },
                                onDeletePlaylist = { viewModel.deletePlaylist(it) },
                                onRemoveFromPlaylist = { plId, uri -> viewModel.removeItemFromPlaylist(plId, uri) }
                            )
                        }
                        MainDestination.DOWNLOADER -> {
                            DownloaderScreen(
                                viewModel = downloaderViewModel,
                                onPlayVideo = { uri, mime ->
                                    viewModel.playExternalUri(uri, mime)
                                },
                                onOpenPhotosGallery = openPhotoGalleryAction,
                                onShareMedia = { uri, mime, title ->
                                    runCatching {
                                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                            type = mime.ifBlank { "*/*" }
                                            putExtra(Intent.EXTRA_STREAM, uri)
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        activity.startActivity(Intent.createChooser(shareIntent, "Share $title"))
                                    }.onFailure {
                                        viewModel.showToast("Unable to share file.")
                                    }
                                },
                                onBack = { viewModel.setDestination(MainDestination.VIDEOS) },
                                onShowMessage = { msg -> viewModel.showToast(msg) },
                                onMediaSavedToGallery = { kind ->
                                    if (kind == MediaKind.PHOTO) {
                                        photoViewModel.refreshPhotos()
                                    } else {
                                        viewModel.refreshLibrary()
                                    }
                                }
                            )
                        }
                        MainDestination.SHARE -> {
                            ShareRootScreen(
                                viewModel = shareViewModel,
                                onOpenSettings = { viewModel.setDestination(MainDestination.SETTINGS) }
                            )
                        }
                        MainDestination.PRIVATE -> {
                            LockCenterScreen(
                                activity = activity,
                                lockViewModel = lockCenterViewModel,
                                legacyPrivateVideos = privateVideos,
                                libraryVideos = allVideos,
                                onPlayVideo = { item, queue -> viewModel.playVideo(item, queue) },
                                onToggleLegacyFavorite = { viewModel.toggleFavorite(it) },
                                onShareLegacy = { shareItem(it) },
                                onRenameLegacy = { viewModel.openRenameDialog(it) },
                                onDeleteLegacy = { viewModel.openDeleteDialog(it) },
                                onInfoLegacy = { viewModel.openInfoDialog(it) },
                                onAddPlaylistLegacy = { viewModel.openAddToPlaylistDialog(it) },
                                onAddQueueLegacy = { viewModel.playbackController.addToQueue(it) },
                                onPlayAudioLegacy = { item, queue -> viewModel.playAsAudio(item, queue) },
                                onRestoreLegacyVideo = { viewModel.restoreFromPrivate(it) },
                                onRequestDeleteOriginalUris = requestGalleryRemovalForVault,
                                onBackToApp = { viewModel.setDestination(MainDestination.VIDEOS) }
                            )
                        }
                        MainDestination.SETTINGS -> {
                            val updateState by appUpdateViewModel.uiState.collectAsStateWithLifecycle()
                            LaunchedEffect(settings.updateRepo) {
                                appUpdateViewModel.syncConfiguredRepo(settings.updateRepo)
                            }
                            SettingsScreen(
                                settings = settings,
                                onEngineChange = { viewModel.setEngine(it) },
                                onDecoderChange = { viewModel.setDecoderMode(it) },
                                onSpeedChange = { viewModel.setDefaultSpeed(it) },
                                onGesturesChange = { viewModel.setGesturesEnabled(it) },
                                onBackgroundAudioChange = { viewModel.setBackgroundPlayback(it) },
                                onAutoPipChange = { viewModel.setAutoPip(it) },
                                onThemeChange = { viewModel.setThemeMode(it) },
                                onLanguageChange = { viewModel.setLanguage(it) },
                                onSubtitleStyleChange = { viewModel.setSubtitleStyle(it) },
                                onRefreshLibrary = { viewModel.refreshLibrary(); viewModel.showToast("Scanning media…") },
                                onClearHistory = { viewModel.clearHistory() },
                                onOpenPermissions = {
                                    runCatching {
                                        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                            data = Uri.fromParts("package", activity.packageName, null)
                                        }
                                        activity.startActivity(intent)
                                    }
                                },
                                onOpenPrivateFolder = { viewModel.setDestination(MainDestination.PRIVATE) },
                                updateState = updateState,
                                onCheckForUpdates = { appUpdateViewModel.checkForUpdates(settings.updateRepo) },
                                onDownloadUpdate = { appUpdateViewModel.downloadUpdate() },
                                onCancelUpdateDownload = { appUpdateViewModel.cancelDownload() },
                                onInstallUpdate = { appUpdateViewModel.installVerifiedUpdate() },
                                onSaveUpdateRepo = { repo ->
                                    viewModel.setUpdateRepo(repo)
                                    appUpdateViewModel.syncConfiguredRepo(repo)
                                    viewModel.showToast(
                                        if (repo.isBlank()) "Update repository cleared"
                                        else "Update source saved: $repo"
                                    )
                                },
                                onDismissUpdateDialog = { appUpdateViewModel.dismissDialog() },
                                onBack = { viewModel.setDestination(MainDestination.VIDEOS) }
                            )
                        }
                    }

                    // Draggable In-App Floating Video Window
                    if (playerState.isFloatingMiniMode && playerState.currentItem != null) {
                        var offsetX by remember { mutableFloatStateOf(24f) }
                        var offsetY by remember { mutableFloatStateOf(200f) }

                        Surface(
                            modifier = Modifier
                                .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
                                .width(220.dp)
                                .height(132.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .pointerInput(Unit) {
                                    detectDragGestures { change, dragAmount ->
                                        change.consume()
                                        offsetX += dragAmount.x
                                        offsetY += dragAmount.y
                                    }
                                },
                            color = Color.Black,
                            shadowElevation = 10.dp,
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Box(modifier = Modifier.fillMaxSize()) {
                                if (playerState.activeEngine == PlaybackEngine.MEDIA3) {
                                    val exo by viewModel.playbackController.activeExoPlayer.collectAsStateWithLifecycle()
                                    LaunchedEffect(playerState.activeEngine) {
                                        viewModel.playbackController.ensureMediaSessionConnected()
                                    }
                                    AndroidView(
                                        factory = { ctx ->
                                            PlayerView(ctx).apply {
                                                useController = false
                                                player = exo
                                                layoutParams = ViewGroup.LayoutParams(
                                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                                    ViewGroup.LayoutParams.MATCH_PARENT
                                                )
                                                viewModel.playbackController.attachExoPlayerView(this)
                                            }
                                        },
                                        update = { pv ->
                                            if (pv.player !== exo) {
                                                pv.player = exo
                                            }
                                            viewModel.playbackController.attachExoPlayerView(pv)
                                        },
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    AndroidView(
                                        factory = { ctx ->
                                            VLCVideoLayout(ctx).apply {
                                                viewModel.playbackController.attachVlcLayout(this)
                                            }
                                        },
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .background(Color.Black.copy(alpha = 0.55f)),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    IconButton(onClick = { viewModel.playbackController.openPlayerScreen() }) {
                                        Icon(Icons.Rounded.OpenInFull, contentDescription = "Expand", tint = Color.White, modifier = Modifier.size(18.dp))
                                    }
                                    IconButton(onClick = { viewModel.playbackController.stopPlayback() }) {
                                        Icon(Icons.Rounded.Close, contentDescription = "Close", tint = Color.White, modifier = Modifier.size(18.dp))
                                    }
                                }
                                IconButton(
                                    onClick = { viewModel.playbackController.togglePlayPause() },
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(topEnd = 10.dp))
                                ) {
                                    Icon(
                                        imageVector = if (playerState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                        contentDescription = "Play/Pause",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Dialogs
    if (uiState.showSortSheet) {
        SortDialog(
            currentField = settings.sortField,
            currentDirection = settings.sortDirection,
            onApply = { f, d -> viewModel.updateSort(f, d) },
            onDismiss = { viewModel.dismissDialogs() }
        )
    }

    if (uiState.showInfoDialog) {
        VideoInfoDialog(
            details = uiState.infoDialogDetails,
            onDismiss = { viewModel.dismissDialogs() }
        )
    }

    val dialogItem = uiState.activeItemForDialog
    if (uiState.showRenameDialog && dialogItem != null) {
        RenameMediaDialog(
            currentName = dialogItem.fileName,
            onConfirm = { newName -> viewModel.confirmRename(newName) },
            onDismiss = { viewModel.dismissDialogs() }
        )
    }

    if (uiState.showDeleteDialog && dialogItem != null) {
        DeleteConfirmDialog(
            itemName = dialogItem.fileName,
            onConfirm = { viewModel.confirmDelete { launchSystemDeleteApproval(it) } },
            onDismiss = { viewModel.dismissDialogs() }
        )
    }

    if (uiState.showCreatePlaylistDialog) {
        CreatePlaylistDialog(
            onConfirm = { viewModel.createPlaylist(it) },
            onDismiss = { viewModel.dismissDialogs() }
        )
    }

    if (uiState.showAddToPlaylistDialog && dialogItem != null) {
        AddToPlaylistDialog(
            playlists = playlists,
            onSelect = { plId -> viewModel.addItemToPlaylist(plId, dialogItem) },
            onCreateNew = {
                viewModel.setShowCreatePlaylistDialog(true)
            },
            onDismiss = { viewModel.dismissDialogs() }
        )
    }

    // Show encryption progress globally when locking videos from Videos / Folders tabs
    if (uiState.destination != MainDestination.PRIVATE) {
        lockUiState.importProgress?.let { progress ->
            VaultImportProgressDialog(progress = progress)
        }
    }

    // Optional Lock Center self-lock (completely separate from the Camera recording password)
    if (lockUiState.isAppSelfLocked && !isInPipMode) {
        AppSelfLockGate(
            activity = activity,
            lockViewModel = lockCenterViewModel
        )
    }
}
