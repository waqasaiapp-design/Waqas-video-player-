package com.example

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.example.data.PhotoItem
import com.example.data.PhotoRepository
import com.example.data.PhotoScanner
import com.example.data.buildPhotoAlbums
import com.example.data.db.AppDao
import com.example.data.db.PhotoFavoriteEntity
import com.example.ui.PhotoGalleryViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PhotoGalleryScannerTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun shouldIncludeMediaRow_acceptsStandardAndOemImageVariants() {
        assertTrue(PhotoScanner.shouldIncludeMediaRow("image/jpeg", "IMG_001.jpg"))
        assertTrue(PhotoScanner.shouldIncludeMediaRow("image/png", "shot.png"))
        assertTrue(PhotoScanner.shouldIncludeMediaRow("image/webp", "sticker.webp"))
        assertTrue(PhotoScanner.shouldIncludeMediaRow("image/gif", "anim.gif"))
        assertTrue(PhotoScanner.shouldIncludeMediaRow("image/heic", "iphone.heic"))
        assertTrue(PhotoScanner.shouldIncludeMediaRow("image/heif", "iphone2.heif"))
        assertTrue(PhotoScanner.shouldIncludeMediaRow("image/avif", "modern.avif"))
        assertTrue(PhotoScanner.shouldIncludeMediaRow("image/x-adobe-dng", "raw.dng"))
        assertTrue(PhotoScanner.shouldIncludeMediaRow("image/jpeg", "web.jfif"))

        // Null / blank / octet-stream MIME types with valid image extensions
        assertTrue(PhotoScanner.shouldIncludeMediaRow(null, "wa_photo.jpg"))
        assertTrue(PhotoScanner.shouldIncludeMediaRow("", "wa_photo.png"))
        assertTrue(PhotoScanner.shouldIncludeMediaRow("application/octet-stream", "camera.heic"))

        // Explicit image/* MIME with blank or unusual extension
        assertTrue(PhotoScanner.shouldIncludeMediaRow("image/jpeg", "no_extension_photo"))
        assertTrue(PhotoScanner.shouldIncludeMediaRow("image/webp", "cache.tmp"))
    }

    @Test
    fun shouldIncludeMediaRow_rejectsVideosAudioPendingAndTrashed() {
        assertFalse(PhotoScanner.shouldIncludeMediaRow("video/mp4", "clip.mp4"))
        assertFalse(PhotoScanner.shouldIncludeMediaRow("video/x-matroska", "movie.mkv"))
        assertFalse(PhotoScanner.shouldIncludeMediaRow("audio/mpeg", "song.mp3"))
        assertFalse(PhotoScanner.shouldIncludeMediaRow(null, "movie.mp4"))
        assertFalse(PhotoScanner.shouldIncludeMediaRow("application/octet-stream", "movie.mkv"))
        assertFalse(PhotoScanner.shouldIncludeMediaRow("application/octet-stream", "old.avi"))
        assertFalse(PhotoScanner.shouldIncludeMediaRow("image/jpeg", ".pending-12345-IMG.jpg"))
        assertFalse(PhotoScanner.shouldIncludeMediaRow("image/jpeg", ".trashed-12345-IMG.jpg"))
        assertFalse(PhotoScanner.shouldIncludeMediaRow(null, "document.pdf"))
    }

    @Test
    fun scanPhotos_includesZeroSizeNullMimeAndDataFallbackRowsAndExcludesVideo() = runTest {
        Robolectric.buildContentProvider(FakeMediaStoreProvider::class.java)
            .create(MediaStore.AUTHORITY)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val scanner = PhotoScanner(context)
        val photos = scanner.scanPhotos()

        assertEquals(3, photos.size)
        val names = photos.map(PhotoItem::displayName).toSet()
        assertTrue(names.contains("zero_size.jpg"))
        assertTrue(names.contains("null_mime.heic"))
        assertTrue(names.contains("from_data_path.png"))
        assertFalse(names.contains("not_a_photo.mp4"))
        assertFalse(names.contains(".pending-999-temp.jpg"))

        val albums = buildPhotoAlbums(photos)
        val albumNames = albums.map { it.name }.toSet()
        assertTrue(albumNames.contains("Camera"))
        assertTrue(albumNames.contains("WhatsApp Images"))
        assertTrue(albumNames.contains("Screenshots"))
    }

    @Test
    fun viewModel_tracksPartialAccessAndRefreshesWhenUpgradedToFull() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fakeFavFlow = MutableStateFlow<List<String>>(emptyList())
        val fakeDao = createFakeAppDao(fakeFavFlow)
        val realRepo = PhotoRepository(PhotoScanner(context), fakeDao)
        Robolectric.buildContentProvider(FakeMediaStoreProvider::class.java)
            .create(MediaStore.AUTHORITY)
        val vm = PhotoGalleryViewModel(realRepo)

        vm.onPermissionChanged(granted = true, isPartial = true)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.hasPhotoPermission)
        assertTrue(vm.uiState.value.isPartialAccess)

        // Upgrade from limited/partial to full access
        vm.onPermissionChanged(granted = true, isPartial = false)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.hasPhotoPermission)
        assertFalse(vm.uiState.value.isPartialAccess)
        val loaded = withContext(Dispatchers.Default) {
            withTimeout(5_000L) {
                realRepo.allPhotosFlow.first { it.size == 3 }
            }
        }
        assertEquals(3, loaded.size)
    }

    private fun createFakeAppDao(favFlow: MutableStateFlow<List<String>>): AppDao {
        return Proxy.newProxyInstance(
            AppDao::class.java.classLoader,
            arrayOf(AppDao::class.java)
        ) { _, method, args ->
            when (method.name) {
                "observeFavoritePhotoUris" -> favFlow
                "addPhotoFavorite" -> {
                    val entity = args?.firstOrNull() as? PhotoFavoriteEntity
                    if (entity != null) {
                        favFlow.value = (favFlow.value + entity.uriString).distinct()
                    }
                    Unit
                }
                "removePhotoFavorite" -> {
                    val uri = args?.firstOrNull() as? String
                    if (uri != null) {
                        favFlow.value = favFlow.value.filterNot { it == uri }
                    }
                    Unit
                }
                else -> Unit
            }
        } as AppDao
    }

    class FakeMediaStoreProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor {
            val cols = arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.MIME_TYPE,
                MediaStore.Images.Media.SIZE,
                MediaStore.Images.Media.WIDTH,
                MediaStore.Images.Media.HEIGHT,
                MediaStore.Images.Media.DATE_TAKEN,
                MediaStore.Images.Media.DATE_ADDED,
                MediaStore.Images.Media.DATE_MODIFIED,
                MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
                MediaStore.Images.Media.RELATIVE_PATH,
                @Suppress("DEPRECATION")
                MediaStore.Images.Media.DATA
            )
            return MatrixCursor(cols).apply {
                // 1. Valid photo reporting SIZE = 0
                addRow(
                    arrayOf<Any?>(
                        1L, "zero_size.jpg", "image/jpeg", 0L, 1080, 1920,
                        1_700_000_003_000L, 1_700_000_003L, 1_700_000_003L,
                        "Camera", "DCIM/Camera/", "/storage/emulated/0/DCIM/Camera/zero_size.jpg"
                    )
                )
                // 2. Valid HEIC photo with null MIME type
                addRow(
                    arrayOf<Any?>(
                        2L, "null_mime.heic", null, 2048L, 1200, 1600,
                        1_700_000_002_000L, 1_700_000_002L, 1_700_000_002L,
                        "WhatsApp Images", "Android/media/com.whatsapp/WhatsApp Images/",
                        "/storage/emulated/0/Android/media/com.whatsapp/WhatsApp Images/null_mime.heic"
                    )
                )
                // 3. Valid PNG photo with null DISPLAY_NAME (falls back to DATA filename)
                addRow(
                    arrayOf<Any?>(
                        3L, null, "image/png", 4096L, 720, 1280,
                        1_700_000_001_000L, 1_700_000_001L, 1_700_000_001L,
                        "Screenshots", "Pictures/Screenshots/",
                        "/storage/emulated/0/Pictures/Screenshots/from_data_path.png"
                    )
                )
                // 4. Video row — must be excluded
                addRow(
                    arrayOf<Any?>(
                        4L, "not_a_photo.mp4", "video/mp4", 999999L, 1920, 1080,
                        1_700_000_004_000L, 1_700_000_004L, 1_700_000_004L,
                        "Camera", "DCIM/Camera/", "/storage/emulated/0/DCIM/Camera/not_a_photo.mp4"
                    )
                )
                // 5. Pending photo — must be excluded
                addRow(
                    arrayOf<Any?>(
                        5L, ".pending-999-temp.jpg", "image/jpeg", 512L, 100, 100,
                        1_700_000_005_000L, 1_700_000_005L, 1_700_000_005L,
                        "Camera", "DCIM/Camera/", "/storage/emulated/0/DCIM/Camera/.pending-999-temp.jpg"
                    )
                )
            }
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }
}
