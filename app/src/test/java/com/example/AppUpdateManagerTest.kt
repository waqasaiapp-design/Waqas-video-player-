package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.SettingsDataStore
import com.example.update.AppUpdateManager
import com.example.update.UpdateCheckResult
import com.example.update.UpdateRepoUtils
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppUpdateManagerTest {

    @Test
    fun parseGitHubRepo_handlesShortUrlsAndRejectsInvalid() {
        assertEquals("waqaspos/waqas-player", UpdateRepoUtils.parseGitHubRepo("waqaspos/waqas-player"))
        assertEquals("waqaspos/waqas-player", UpdateRepoUtils.parseGitHubRepo("  waqaspos/waqas-player/  "))
        assertEquals(
            "waqaspos/waqas-player",
            UpdateRepoUtils.parseGitHubRepo("https://github.com/waqaspos/waqas-player")
        )
        assertEquals(
            "waqaspos/waqas-player",
            UpdateRepoUtils.parseGitHubRepo("https://github.com/waqaspos/waqas-player.git")
        )
        assertEquals(
            "waqaspos/waqas-player",
            UpdateRepoUtils.parseGitHubRepo("https://github.com/waqaspos/waqas-player/releases/latest")
        )
        assertNull(UpdateRepoUtils.parseGitHubRepo(""))
        assertNull(UpdateRepoUtils.parseGitHubRepo("not-a-repo"))
        assertNull(UpdateRepoUtils.parseGitHubRepo("https://evil.example.com/owner/repo"))
    }

    @Test
    fun parseLatestReleaseJson_extractsAssetVersionCodeAndSha256() {
        val sampleSha = "3016f99800ff870470b70b69e6d0326a94d57b461d9cad6fd5c7323aac5fa999"
        val json = """
            {
              "tag_name": "v1.4.0",
              "name": "WAQAS VIDEO PLAYER v1.4.0 (Build 8)",
              "draft": false,
              "html_url": "https://github.com/waqaspos/waqas-player/releases/tag/v1.4.0",
              "published_at": "2026-12-30T10:00:00Z",
              "body": "- **versionCode:** 8\n- **SHA-256:** `$sampleSha`\nBug fixes and speed improvements.",
              "assets": [
                {
                  "name": "checksums.txt",
                  "browser_download_url": "https://github.com/waqaspos/waqas-player/releases/download/v1.4.0/checksums.txt",
                  "size": 120
                },
                {
                  "name": "waqas-player-debug.apk",
                  "browser_download_url": "https://github.com/waqaspos/waqas-player/releases/download/v1.4.0/waqas-player-debug.apk",
                  "size": 230700000,
                  "content_type": "application/vnd.android.package-archive"
                }
              ]
            }
        """.trimIndent()

        val release = AppUpdateManager.parseLatestReleaseJson(json)
        assertNotNull(release)
        assertEquals("v1.4.0", release!!.tagName)
        assertEquals("1.4.0", release.versionName)
        assertEquals(8, release.versionCode)
        assertEquals(sampleSha, release.expectedSha256)
        assertEquals("waqas-player-debug.apk", release.apkAsset?.name)
        assertEquals(230700000L, release.apkAsset?.sizeBytes)
    }

    @Test
    fun compareReleaseWithInstalled_detectsNewVersionAndUpToDate() {
        val sampleJson = """
            {
              "tag_name": "v1.3.4",
              "name": "v1.3.4",
              "draft": false,
              "body": "versionCode: 8",
              "assets": [{
                "name": "waqas-player-debug.apk",
                "browser_download_url": "https://github.com/waqaspos/waqas-player/releases/download/v1.3.4/waqas-player-debug.apk",
                "size": 1000
              }]
            }
        """.trimIndent()
        val newerRelease = AppUpdateManager.parseLatestReleaseJson(sampleJson)!!

        val resNewer = AppUpdateManager.compareReleaseWithInstalled("1.3.3", 7, newerRelease)
        assertTrue(resNewer is UpdateCheckResult.UpdateAvailable)

        val resSame = AppUpdateManager.compareReleaseWithInstalled("1.3.4", 8, newerRelease)
        assertTrue(resSame is UpdateCheckResult.UpToDate)

        val resLocalNewer = AppUpdateManager.compareReleaseWithInstalled("1.4.0", 9, newerRelease)
        assertTrue(resLocalNewer is UpdateCheckResult.UpToDate)

        assertTrue(UpdateRepoUtils.compareSemanticVersions("1.3.9", "1.3.10") > 0)
        assertEquals(0, UpdateRepoUtils.compareSemanticVersions("v1.3.3", "1.3.3"))
        assertTrue(UpdateRepoUtils.compareSemanticVersions("1.4.0", "1.3.9") < 0)
    }

    @Test
    fun isValidUpdateApkDownloadUrl_enforcesHttpsAndGitHubHosts() {
        assertTrue(
            UpdateRepoUtils.isValidUpdateApkDownloadUrl(
                "https://github.com/waqaspos/waqas-player/releases/latest/download/waqas-player-debug.apk",
                "waqaspos/waqas-player"
            )
        )
        assertTrue(
            UpdateRepoUtils.isValidUpdateApkDownloadUrl(
                "https://objects.githubusercontent.com/github-production-release-asset/123/456",
                "waqaspos/waqas-player"
            )
        )
        assertFalse(
            UpdateRepoUtils.isValidUpdateApkDownloadUrl(
                "http://github.com/waqaspos/waqas-player/releases/latest/download/waqas-player-debug.apk",
                "waqaspos/waqas-player"
            )
        )
        assertFalse(
            UpdateRepoUtils.isValidUpdateApkDownloadUrl(
                "https://attacker.example/waqaspos/waqas-player/releases/download/v1/waqas-player-debug.apk",
                "waqaspos/waqas-player"
            )
        )
        assertFalse(
            UpdateRepoUtils.isValidUpdateApkDownloadUrl(
                "https://github.com/otheruser/otherrepo/releases/download/v1/waqas-player-debug.apk",
                "waqaspos/waqas-player"
            )
        )
    }

    @Test
    fun verifyApkArchiveZip_acceptsValidApkAndRejectsAabOrCorrupt() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val validApk = File(ctx.cacheDir, "test_valid_${System.nanoTime()}.apk")
        val aabFile = File(ctx.cacheDir, "test_aab_${System.nanoTime()}.apk")
        val corruptFile = File(ctx.cacheDir, "test_corrupt_${System.nanoTime()}.apk")
        try {
            val padding = ByteArray(2048).also { java.security.SecureRandom().nextBytes(it) }
            ZipOutputStream(FileOutputStream(validApk)).use { zos ->
                zos.putNextEntry(ZipEntry("AndroidManifest.xml")); zos.write(padding); zos.closeEntry()
                zos.putNextEntry(ZipEntry("resources.arsc")); zos.write(padding); zos.closeEntry()
                zos.putNextEntry(ZipEntry("classes.dex")); zos.write(padding); zos.closeEntry()
            }
            assertTrue(AppUpdateManager.verifyApkArchiveZip(validApk).isSuccess)

            ZipOutputStream(FileOutputStream(aabFile)).use { zos ->
                zos.putNextEntry(ZipEntry("base/manifest/AndroidManifest.xml")); zos.write(padding); zos.closeEntry()
                zos.putNextEntry(ZipEntry("base/resources.pb")); zos.write(padding); zos.closeEntry()
            }
            assertTrue(AppUpdateManager.verifyApkArchiveZip(aabFile).isFailure)

            corruptFile.writeBytes(ByteArray(4096) { 0x7F })
            assertTrue(AppUpdateManager.verifyApkArchiveZip(corruptFile).isFailure)
        } finally {
            validApk.delete()
            aabFile.delete()
            corruptFile.delete()
        }
    }

    @Test
    fun settingsDataStore_persistsUpdateRepo() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val store = SettingsDataStore(ctx)
        store.setUpdateRepo("waqaspos/waqas-player")
        assertEquals("waqaspos/waqas-player", store.settingsFlow.first().updateRepo)
        store.setUpdateRepo("")
        assertEquals("", store.settingsFlow.first().updateRepo)
    }
}
