package com.example

import android.app.Application
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.example.wallpapers.MobileBrand
import com.example.wallpapers.WallpaperCategory
import com.example.wallpapers.WallpaperItem
import com.example.wallpapers.WallpaperRepository
import com.example.wallpapers.WallpaperSort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WallpaperRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun test01_wallhavenUrlEnforcesSfwAndBrands() {
        val carsUrl = WallpaperRepository.buildWallhavenSearchUrl(
            query = WallpaperRepository.resolveEffectiveQuery(WallpaperCategory.CARS, MobileBrand.ALL_BRANDS, ""),
            sort = WallpaperSort.FAVORITES,
            page = 2,
            portraitOnly = true
        )
        assertTrue(carsUrl.contains("purity=100"))
        assertTrue(carsUrl.contains("page=2"))
        assertTrue(carsUrl.contains("ratios=portrait"))
        assertTrue(carsUrl.contains("sports+car"))

        val samsungQuery = WallpaperRepository.resolveEffectiveQuery(
            WallpaperCategory.PHONES,
            MobileBrand.SAMSUNG,
            ""
        )
        assertTrue(samsungQuery.contains("samsung", ignoreCase = true))

        val overrideQuery = WallpaperRepository.resolveEffectiveQuery(
            WallpaperCategory.FLOWERS,
            MobileBrand.APPLE,
            "red rose"
        )
        assertEquals("red rose", overrideQuery)
    }

    @Test
    fun test02_parseWallhavenJsonExtractsItemsAndRejectsUnsafeUrls() {
        val json = """
            {
              "data": [
                {
                  "id": "abc123",
                  "dimension_x": 1440,
                  "dimension_y": 3200,
                  "resolution": "1440x3200",
                  "file_type": "image/jpeg",
                  "colors": ["#0f172a"],
                  "path": "https://w.wallhaven.cc/full/ab/wallhaven-abc123.jpg",
                  "thumbs": {
                    "large": "https://th.wallhaven.cc/lg/ab/abc123.jpg"
                  }
                },
                {
                  "id": "bad1",
                  "path": "http://insecure.example.com/bad.jpg",
                  "thumbs": {
                    "large": "http://insecure.example.com/thumb.jpg"
                  }
                }
              ],
              "meta": {
                "current_page": 1,
                "last_page": 12,
                "total": 288
              }
            }
        """.trimIndent()

        val result = WallpaperRepository.parseWallhavenJson(json, "Cars")
        assertEquals(1, result.items.size)
        val item = result.items.first()
        assertEquals("wh_abc123", item.id)
        assertEquals("1440x3200", item.resolution)
        assertTrue(item.isPortrait)
        assertEquals("Cars", item.categoryTag)
        assertEquals("#0f172a", item.accentHex)
        assertEquals(12, result.lastPage)
        assertEquals(288, result.total)
    }

    @Test
    fun test03_parseWikimediaJsonFiltersSvgsAndSmallImages() {
        val json = """
            {
              "continue": { "gsroffset": 24 },
              "query": {
                "pages": {
                  "10": {
                    "pageid": 10,
                    "imageinfo": [{
                      "url": "https://upload.wikimedia.org/car.jpg",
                      "thumburl": "https://upload.wikimedia.org/car_thumb.jpg",
                      "width": 1600,
                      "height": 2400,
                      "mime": "image/jpeg"
                    }]
                  },
                  "11": {
                    "pageid": 11,
                    "imageinfo": [{
                      "url": "https://upload.wikimedia.org/logo.svg",
                      "width": 1000,
                      "height": 1000,
                      "mime": "image/svg+xml"
                    }]
                  },
                  "12": {
                    "pageid": 12,
                    "imageinfo": [{
                      "url": "https://upload.wikimedia.org/tiny.jpg",
                      "width": 200,
                      "height": 200,
                      "mime": "image/jpeg"
                    }]
                  }
                }
              }
            }
        """.trimIndent()

        val result = WallpaperRepository.parseWikimediaJson(json, page = 1, categoryTag = "Flowers")
        assertEquals(1, result.items.size)
        assertEquals("wm_10", result.items.first().id)
        assertEquals(2, result.lastPage)
        assertEquals("Wikimedia", result.sourceUsed)
    }

    @Test
    fun test04_centerCropBitmapMatchesTargetDisplaySize() {
        val src = Bitmap.createBitmap(2000, 1000, Bitmap.Config.ARGB_8888)
        val out = WallpaperRepository.centerCropBitmap(src, 1080, 2400)
        assertEquals(1080, out.width)
        assertEquals(2400, out.height)
        src.recycle()
        out.recycle()
    }

    @Test
    fun test05_favoritesPersistenceRoundTrip() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val favFile = File(tempFolder.root, "wall_favs.json")
        val repo = WallpaperRepository(app, favFile)

        assertTrue(repo.loadFavorites().isEmpty())

        val item = WallpaperItem(
            id = "wh_test1",
            fullUrl = "https://w.wallhaven.cc/full/te/test1.jpg",
            thumbUrl = "https://th.wallhaven.cc/lg/te/test1.jpg",
            width = 1080,
            height = 2400,
            resolution = "1080x2400",
            categoryTag = "iPhone",
            source = "Wallhaven",
            accentHex = "#222233"
        )
        repo.saveFavorites(listOf(item))

        val loaded = repo.loadFavorites()
        assertEquals(1, loaded.size)
        assertEquals("wh_test1", loaded.first().id)
        assertEquals("iPhone", loaded.first().categoryTag)
        assertFalse(repo.loadFavorites().any { it.fullUrl.startsWith("http://") })
    }
}
