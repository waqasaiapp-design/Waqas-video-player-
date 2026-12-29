package com.example.update

import java.net.URI

data class UpdateAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val contentType: String = ""
)

data class GitHubReleaseInfo(
    val tagName: String,
    val versionName: String,
    val versionCode: Int?,
    val title: String,
    val notes: String,
    val htmlUrl: String,
    val publishedAt: String,
    val expectedSha256: String?,
    val apkAsset: UpdateAsset?
)

data class VerifiedUpdateApk(
    val filePath: String,
    val fileName: String,
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val sizeBytes: Long,
    val sha256Hex: String,
    val signatureMatchesInstalled: Boolean,
    val checksumVerified: Boolean?
)

sealed interface UpdateCheckResult {
    data class UpdateAvailable(
        val release: GitHubReleaseInfo,
        val reason: String
    ) : UpdateCheckResult

    data class UpToDate(
        val installedVersionName: String,
        val installedVersionCode: Int,
        val latestRelease: GitHubReleaseInfo?
    ) : UpdateCheckResult

    data object NotConfigured : UpdateCheckResult

    data class Error(val message: String) : UpdateCheckResult
}

data class AppUpdateUiState(
    val activeRepo: String = "",
    val isChecking: Boolean = false,
    val isDownloading: Boolean = false,
    val downloadPercent: Int = 0,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val lastCheckedLabel: String = "",
    val checkResult: UpdateCheckResult? = null,
    val verifiedApk: VerifiedUpdateApk? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val showUpdateDialog: Boolean = false,
    val showInstallPermissionNeeded: Boolean = false
)

object UpdateRepoUtils {
    const val EXPECTED_APK_NAME = "waqas-player-debug.apk"
    const val EXPECTED_PACKAGE_NAME = "com.aistudio.waqasplayer.wqsvdp"

    private val OWNER_REPO_REGEX = Regex("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$")
    private val VERSION_CODE_REGEX = Regex(
        """version\s*code\**\s*[:=]\s*\**\s*(\d+)""",
        setOf(RegexOption.IGNORE_CASE)
    )
    private val SHA256_REGEX = Regex(
        """sha[- ]?256\**\s*[:=]\s*\**\s*`?([0-9a-fA-F]{64})`?""",
        setOf(RegexOption.IGNORE_CASE)
    )

    /**
     * Accepts either "owner/repo" or full GitHub URLs like
     * "https://github.com/owner/repo" or "https://github.com/owner/repo/releases/latest".
     * Returns canonical "owner/repo" or null if invalid.
     */
    fun parseGitHubRepo(input: String): String? {
        val trimmed = input.trim().removeSuffix("/")
        if (trimmed.isBlank()) return null

        val candidate = if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            val host = uri.host?.lowercase().orEmpty()
            if (host != "github.com" && host != "www.github.com") return null
            val segments = uri.path.orEmpty()
                .split('/')
                .filter { it.isNotBlank() }
            if (segments.size < 2) return null
            val owner = segments[0]
            val repo = segments[1].removeSuffix(".git")
            "$owner/$repo"
        } else {
            trimmed.removePrefix("github.com/")
                .removePrefix("www.github.com/")
                .removeSuffix(".git")
                .split('/')
                .take(2)
                .takeIf { it.size == 2 }
                ?.joinToString("/")
                ?: return null
        }

        return if (OWNER_REPO_REGEX.matches(candidate)) candidate else null
    }

    fun normalizeVersionString(raw: String): String {
        val cleaned = raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .substringBefore('+')
            .trim()
        return cleaned
    }

    fun extractVersionCodeFromNotes(notes: String): Int? {
        return VERSION_CODE_REGEX.find(notes)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    fun extractSha256FromNotes(notes: String): String? {
        return SHA256_REGEX.find(notes)?.groupValues?.getOrNull(1)?.lowercase()
    }

    /**
     * Compares dotted numeric version strings (e.g. "1.3.3" vs "1.4.0" or "1.3.10").
     * Returns > 0 if remote > installed, 0 if equal, < 0 if remote < installed.
     */
    fun compareSemanticVersions(installed: String, remote: String): Int {
        val instParts = normalizeVersionString(installed)
            .split('.')
            .mapNotNull { it.toIntOrNull() }
        val remParts = normalizeVersionString(remote)
            .split('.')
            .mapNotNull { it.toIntOrNull() }
        if (instParts.isEmpty() && remParts.isEmpty()) return 0
        val maxLen = maxOf(instParts.size, remParts.size)
        for (i in 0 until maxLen) {
            val a = instParts.getOrElse(i) { 0 }
            val b = remParts.getOrElse(i) { 0 }
            if (b != a) return b.compareTo(a)
        }
        return 0
    }

    fun isValidUpdateApkDownloadUrl(url: String, expectedRepo: String? = null): Boolean {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host?.lowercase().orEmpty()
        val allowedHost = host == "github.com" ||
            host == "objects.githubusercontent.com" ||
            host == "release-assets.githubusercontent.com"
        if (!allowedHost) return false
        if (host == "github.com" && !expectedRepo.isNullOrBlank()) {
            val path = uri.path.orEmpty()
            if (!path.startsWith("/$expectedRepo/releases/", ignoreCase = true)) return false
        }
        return true
    }

    fun permanentLatestReleasePageUrl(repo: String): String =
        "https://github.com/$repo/releases/latest"

    fun permanentDirectApkUrl(repo: String): String =
        "https://github.com/$repo/releases/latest/download/$EXPECTED_APK_NAME"

    fun legacyDirectApkUrl(repo: String): String =
        "https://github.com/$repo/releases/download/latest-debug/$EXPECTED_APK_NAME"
}
