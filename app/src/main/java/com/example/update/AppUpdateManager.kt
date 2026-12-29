package com.example.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlin.coroutines.coroutineContext

/**
 * Genuine GitHub Releases update checker, verified APK downloader, and official Android
 * package installer launcher for WAQAS VIDEO PLAYER.
 * - Never installs silently.
 * - Verifies ZIP integrity, non-AAB structure, package name, versionCode, optional SHA-256,
 *   and signing certificate compatibility before opening the system package installer.
 */
object AppUpdateManager {

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val MAX_REDIRECTS = 6
    private const val USER_AGENT = "WaqasVideoPlayer-Updater/1.3"

    suspend fun checkForUpdate(
        rawRepo: String,
        installedVersionName: String,
        installedVersionCode: Int
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        val repo = UpdateRepoUtils.parseGitHubRepo(rawRepo)
            ?: return@withContext UpdateCheckResult.NotConfigured

        try {
            val latestUrl = "https://api.github.com/repos/$repo/releases/latest"
            val latestResponse = fetchJson(latestUrl)
            val release = when (latestResponse.code) {
                200 -> parseLatestReleaseJson(latestResponse.body)
                404 -> fetchFallbackFromReleasesList(repo)
                403 -> return@withContext UpdateCheckResult.Error(
                    "GitHub API rate limit reached (HTTP 403). Please try again shortly."
                )
                else -> return@withContext UpdateCheckResult.Error(
                    "Unable to reach GitHub Releases (HTTP ${latestResponse.code})."
                )
            }

            if (release == null || release.apkAsset == null) {
                return@withContext UpdateCheckResult.Error(
                    "No published ${UpdateRepoUtils.EXPECTED_APK_NAME} release was found in $repo."
                )
            }

            if (!UpdateRepoUtils.isValidUpdateApkDownloadUrl(release.apkAsset.downloadUrl, repo)) {
                return@withContext UpdateCheckResult.Error(
                    "Release download URL failed security validation."
                )
            }

            compareReleaseWithInstalled(
                installedVersionName = installedVersionName,
                installedVersionCode = installedVersionCode,
                release = release
            )
        } catch (e: IOException) {
            UpdateCheckResult.Error("Network error while checking updates: ${e.message ?: "No connection"}")
        } catch (e: Throwable) {
            UpdateCheckResult.Error("Update check failed: ${e.message ?: "Unexpected error"}")
        }
    }

    private fun fetchFallbackFromReleasesList(repo: String): GitHubReleaseInfo? {
        val resp = fetchJson("https://api.github.com/repos/$repo/releases?per_page=10")
        if (resp.code != 200) return null
        val arr = JSONArray(resp.body)
        var best: GitHubReleaseInfo? = null
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (obj.optBoolean("draft", false)) continue
            val parsed = parseReleaseObject(obj) ?: continue
            if (parsed.apkAsset == null) continue
            if (best == null) {
                best = parsed
            } else {
                val semCmp = UpdateRepoUtils.compareSemanticVersions(best.versionName, parsed.versionName)
                val codeCmp = (parsed.versionCode ?: 0).compareTo(best.versionCode ?: 0)
                if (semCmp > 0 || (semCmp == 0 && codeCmp > 0)) {
                    best = parsed
                }
            }
        }
        return best
    }

    fun parseLatestReleaseJson(json: String): GitHubReleaseInfo? {
        val obj = runCatching { JSONObject(json) }.getOrNull() ?: return null
        if (obj.optBoolean("draft", false)) return null
        return parseReleaseObject(obj)
    }

    private fun parseReleaseObject(obj: JSONObject): GitHubReleaseInfo? {
        val tagName = obj.optString("tag_name").trim()
        val title = obj.optString("name").trim().ifBlank { tagName }
        val notes = obj.optString("body").orEmpty()
        val htmlUrl = obj.optString("html_url").orEmpty()
        val publishedAt = obj.optString("published_at").orEmpty()

        val assets = obj.optJSONArray("assets") ?: JSONArray()
        var chosenApk: UpdateAsset? = null
        var fallbackApk: UpdateAsset? = null
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            val name = a.optString("name").trim()
            val url = a.optString("browser_download_url").trim()
            val size = a.optLong("size", 0L)
            val contentType = a.optString("content_type").trim()
            if (url.isBlank()) continue
            if (name.equals(UpdateRepoUtils.EXPECTED_APK_NAME, ignoreCase = true)) {
                chosenApk = UpdateAsset(name, url, size, contentType)
                break
            } else if (fallbackApk == null && name.endsWith(".apk", ignoreCase = true)) {
                fallbackApk = UpdateAsset(name, url, size, contentType)
            }
        }

        val normalizedVersion = UpdateRepoUtils.normalizeVersionString(
            if (tagName.equals("latest-debug", ignoreCase = true)) title else tagName
        ).ifBlank { tagName }

        return GitHubReleaseInfo(
            tagName = tagName,
            versionName = normalizedVersion,
            versionCode = UpdateRepoUtils.extractVersionCodeFromNotes(notes),
            title = title,
            notes = notes.trim(),
            htmlUrl = htmlUrl,
            publishedAt = publishedAt,
            expectedSha256 = UpdateRepoUtils.extractSha256FromNotes(notes),
            apkAsset = chosenApk ?: fallbackApk
        )
    }

    fun compareReleaseWithInstalled(
        installedVersionName: String,
        installedVersionCode: Int,
        release: GitHubReleaseInfo
    ): UpdateCheckResult {
        val remoteCode = release.versionCode
        val codeNewer = remoteCode != null && remoteCode > installedVersionCode
        val semCmp = UpdateRepoUtils.compareSemanticVersions(installedVersionName, release.versionName)
        return when {
            codeNewer -> UpdateCheckResult.UpdateAvailable(
                release = release,
                reason = "New build available (Build $remoteCode vs installed Build $installedVersionCode)."
            )
            semCmp > 0 -> UpdateCheckResult.UpdateAvailable(
                release = release,
                reason = "New version v${release.versionName} available (installed v$installedVersionName)."
            )
            else -> UpdateCheckResult.UpToDate(
                installedVersionName = installedVersionName,
                installedVersionCode = installedVersionCode,
                latestRelease = release
            )
        }
    }

    suspend fun downloadAndVerifyUpdate(
        context: Context,
        release: GitHubReleaseInfo,
        expectedRepo: String,
        installedVersionCode: Int,
        onProgress: (downloadedBytes: Long, totalBytes: Long, percent: Int) -> Unit
    ): Result<VerifiedUpdateApk> = withContext(Dispatchers.IO) {
        val asset = release.apkAsset
            ?: return@withContext Result.failure(IllegalStateException("Release has no downloadable APK asset."))

        if (!UpdateRepoUtils.isValidUpdateApkDownloadUrl(asset.downloadUrl, expectedRepo)) {
            return@withContext Result.failure(SecurityException("Untrusted APK download URL rejected."))
        }

        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        val partFile = File(updatesDir, "${UpdateRepoUtils.EXPECTED_APK_NAME}.part")
        val finalFile = File(updatesDir, UpdateRepoUtils.EXPECTED_APK_NAME)
        runCatching { if (partFile.exists()) partFile.delete() }
        runCatching { if (finalFile.exists()) finalFile.delete() }

        var conn: HttpURLConnection? = null
        try {
            val (openedConn, code) = openWithRedirects(asset.downloadUrl)
            conn = openedConn
            if (code !in 200..299) {
                return@withContext Result.failure(IOException("Download failed with HTTP $code."))
            }

            val totalBytes = conn.contentLengthLong.takeIf { it > 0L } ?: asset.sizeBytes
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            var lastReportedPct = -1

            BufferedInputStream(conn.inputStream, 64 * 1024).use { input ->
                FileOutputStream(partFile).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        downloaded += read
                        val pct = if (totalBytes > 0L) {
                            ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                        } else {
                            0
                        }
                        if (pct != lastReportedPct || downloaded == totalBytes) {
                            lastReportedPct = pct
                            onProgress(downloaded, totalBytes, pct)
                        }
                    }
                    output.flush()
                }
            }

            if (downloaded <= 0L) {
                partFile.delete()
                return@withContext Result.failure(IOException("Downloaded APK file is empty."))
            }

            val sha256Hex = digest.digest().joinToString("") { "%02x".format(it) }
            val expectedSha = release.expectedSha256?.lowercase()
            val checksumVerified: Boolean? = if (expectedSha != null) {
                if (sha256Hex != expectedSha) {
                    partFile.delete()
                    return@withContext Result.failure(
                        SecurityException("SHA-256 checksum mismatch! Download may be corrupted.")
                    )
                }
                true
            } else {
                null
            }

            val zipCheck = verifyApkArchiveZip(partFile)
            if (zipCheck.isFailure) {
                partFile.delete()
                return@withContext Result.failure(zipCheck.exceptionOrNull()!!)
            }

            if (!partFile.renameTo(finalFile)) {
                partFile.copyTo(finalFile, overwrite = true)
                partFile.delete()
            }

            val archiveCheck = verifyWithPackageManager(
                context = context,
                apkFile = finalFile,
                installedVersionCode = installedVersionCode,
                sha256Hex = sha256Hex,
                checksumVerified = checksumVerified
            )
            if (archiveCheck.isFailure) {
                finalFile.delete()
            }
            archiveCheck
        } catch (e: kotlinx.coroutines.CancellationException) {
            runCatching { partFile.delete() }
            throw e
        } catch (e: Throwable) {
            runCatching { partFile.delete() }
            Result.failure(e)
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    /**
     * Pure JVM-safe APK ZIP structure & integrity verifier.
     * Ensures the file is a valid APK archive (not corrupted, truncated, HTML, or an AAB).
     */
    fun verifyApkArchiveZip(file: File): Result<Int> {
        if (!file.exists() || file.length() < 128L) {
            return Result.failure(IOException("APK file is missing or too small."))
        }
        return runCatching {
            ZipFile(file).use { zip ->
                var hasManifest = false
                var hasResources = false
                var hasDex = false
                var isAab = false
                var count = 0
                val entries = zip.entries()
                val buf = ByteArray(16 * 1024)
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val name = entry.name
                    count++
                    if (name == "AndroidManifest.xml") hasManifest = true
                    if (name == "resources.arsc") hasResources = true
                    if (name.endsWith(".dex")) hasDex = true
                    if (name.startsWith("base/manifest/")) isAab = true
                    // Read stream to force CRC32 integrity verification on each entry
                    zip.getInputStream(entry).use { stream ->
                        while (stream.read(buf) != -1) {
                            // draining stream verifies CRC
                        }
                    }
                }
                if (isAab) throw IOException("File is an Android App Bundle (AAB), not an installable APK.")
                if (!hasManifest) throw IOException("Invalid APK: missing AndroidManifest.xml.")
                if (!hasResources) throw IOException("Invalid APK: missing resources.arsc.")
                if (!hasDex) throw IOException("Invalid APK: missing compiled DEX bytecode.")
                count
            }
        }
    }

    private fun verifyWithPackageManager(
        context: Context,
        apkFile: File,
        installedVersionCode: Int,
        sha256Hex: String,
        checksumVerified: Boolean?
    ): Result<VerifiedUpdateApk> {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }

        val archiveInfo: PackageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
        } ?: return Result.failure(IOException("Android could not parse the downloaded APK."))

        val pkgName = archiveInfo.packageName.orEmpty()
        if (pkgName != context.packageName) {
            return Result.failure(
                SecurityException("Package name mismatch: expected ${context.packageName}, got $pkgName.")
            )
        }

        val apkVersionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            archiveInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            archiveInfo.versionCode.toLong()
        }
        if (apkVersionCode < installedVersionCode.toLong()) {
            return Result.failure(
                IllegalStateException(
                    "Downloaded APK (Build $apkVersionCode) is older than installed app (Build $installedVersionCode)."
                )
            )
        }

        val installedCerts = getSigningCertSha256Set(pm, context.packageName, null)
        val archiveCerts = getSigningCertSha256Set(pm, null, archiveInfo)
        val signatureMatches = installedCerts.isNotEmpty() &&
            archiveCerts.isNotEmpty() &&
            installedCerts.intersect(archiveCerts).isNotEmpty()

        return Result.success(
            VerifiedUpdateApk(
                filePath = apkFile.absolutePath,
                fileName = apkFile.name,
                packageName = pkgName,
                versionName = archiveInfo.versionName ?: "Unknown",
                versionCode = apkVersionCode,
                sizeBytes = apkFile.length(),
                sha256Hex = sha256Hex,
                signatureMatchesInstalled = signatureMatches,
                checksumVerified = checksumVerified
            )
        )
    }

    private fun getSigningCertSha256Set(
        pm: PackageManager,
        installedPkg: String?,
        archiveInfo: PackageInfo?
    ): Set<String> {
        return runCatching {
            val info = archiveInfo ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(
                    installedPkg!!,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(installedPkg!!, PackageManager.GET_SIGNING_CERTIFICATES)
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(installedPkg!!, PackageManager.GET_SIGNATURES)
            }

            val rawSigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val signingInfo = info.signingInfo
                if (signingInfo?.hasMultipleSigners() == true) {
                    signingInfo.apkContentsSigners
                } else {
                    signingInfo?.signingCertificateHistory
                }
            } else {
                @Suppress("DEPRECATION")
                info.signatures
            }

            rawSigs.orEmpty().map { sig ->
                val md = MessageDigest.getInstance("SHA-256")
                md.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
            }.toSet()
        }.getOrDefault(emptySet())
    }

    fun canRequestPackageInstalls(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)
        } else {
            true
        }
    }

    fun openUnknownAppSourcesSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(intent) }
        }
    }

    /**
     * Launches Android's official package installer with user approval. Never installs silently.
     */
    fun launchOfficialInstaller(context: Context, apkFile: File): Result<Unit> {
        if (!apkFile.exists() || apkFile.length() <= 0L) {
            return Result.failure(IOException("Verified APK file not found. Please download again."))
        }
        return runCatching {
            val contentUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
        }
    }

    private data class HttpResponse(val code: Int, val body: String)

    private fun fetchJson(urlString: String): HttpResponse {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", USER_AGENT)
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            HttpResponse(code, body)
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private fun openWithRedirects(startUrl: String): Pair<HttpURLConnection, Int> {
        var currentUrl = startUrl
        repeat(MAX_REDIRECTS) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/octet-stream")
                setRequestProperty("User-Agent", USER_AGENT)
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location").orEmpty()
                conn.disconnect()
                if (loc.isBlank()) throw IOException("Redirect without Location header.")
                val nextUrl = URL(URL(currentUrl), loc).toString()
                if (!UpdateRepoUtils.isValidUpdateApkDownloadUrl(nextUrl, null)) {
                    throw SecurityException("Redirect pointed to an untrusted host.")
                }
                currentUrl = nextUrl
            } else {
                return conn to code
            }
        }
        throw IOException("Too many HTTP redirects while downloading update.")
    }
}
