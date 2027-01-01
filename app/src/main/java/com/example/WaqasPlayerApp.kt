package com.example

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.VideoFrameDecoder
import com.example.data.MediaRepository
import com.example.data.MediaScanner
import com.example.data.SettingsDataStore
import com.example.data.db.AppDatabase
import com.example.player.PlaybackController
import com.example.security.AppLockManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AppContainer(context: Application) {
    val database: AppDatabase = AppDatabase.getInstance(context)
    val settingsDataStore: SettingsDataStore = SettingsDataStore(context)
    val mediaScanner: MediaScanner = MediaScanner(context)
    val mediaRepository: MediaRepository = MediaRepository(mediaScanner, database.appDao())
    val photoScanner: com.example.data.PhotoScanner = com.example.data.PhotoScanner(context)
    val photoRepository: com.example.data.PhotoRepository = com.example.data.PhotoRepository(photoScanner, database.appDao())
    val playbackController: PlaybackController = PlaybackController(
        context = context,
        repository = mediaRepository,
        settingsStore = settingsDataStore
    )
    val securityPreferences: com.example.security.SecurityPreferences =
        com.example.security.SecurityPreferences(context, settingsDataStore)
    val vaultRepository: com.example.security.VaultRepository =
        com.example.security.VaultRepository(context)
    val appDao = database.appDao()
    val mediaDownloadEngine: com.example.downloader.MediaDownloadEngine =
        com.example.downloader.MediaDownloadEngine(
            context = context,
            dao = appDao,
            cookieProvider = { url ->
                runCatching { android.webkit.CookieManager.getInstance().getCookie(url).orEmpty() }.getOrDefault("")
            }
        )
}

class WaqasPlayerApp : Application(), ImageLoaderFactory {
    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        appScope.launch {
            runCatching {
                val state = container.securityPreferences.currentState()
                if (AppLockManager.shouldRunService(this@WaqasPlayerApp, state)) {
                    AppLockManager.syncServiceState(this@WaqasPlayerApp, state)
                }
            }
        }
    }

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .components {
                add(VideoFrameDecoder.Factory())
            }
            .crossfade(true)
            .build()
    }
}
