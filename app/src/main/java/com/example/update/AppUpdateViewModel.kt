package com.example.update

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AppUpdateViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(
        AppUpdateUiState(activeRepo = BuildConfig.UPDATE_REPO)
    )
    val uiState: StateFlow<AppUpdateUiState> = _uiState.asStateFlow()

    private var downloadJob: Job? = null

    fun resolveEffectiveRepo(savedRepo: String): String {
        val parsedSaved = UpdateRepoUtils.parseGitHubRepo(savedRepo)
        if (!parsedSaved.isNullOrBlank()) return parsedSaved
        val parsedBuiltIn = UpdateRepoUtils.parseGitHubRepo(BuildConfig.UPDATE_REPO)
        return parsedBuiltIn.orEmpty()
    }

    fun syncConfiguredRepo(savedRepo: String) {
        val effective = resolveEffectiveRepo(savedRepo)
        _uiState.update { it.copy(activeRepo = effective) }
    }

    fun checkForUpdates(savedRepo: String) {
        val repo = resolveEffectiveRepo(savedRepo)
        if (repo.isBlank()) {
            _uiState.update {
                it.copy(
                    activeRepo = "",
                    checkResult = UpdateCheckResult.NotConfigured,
                    errorMessage = "Set your GitHub repository (owner/repo) first to check for official releases.",
                    statusMessage = null,
                    showUpdateDialog = true
                )
            }
            return
        }

        if (_uiState.value.isChecking || _uiState.value.isDownloading) return

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    activeRepo = repo,
                    isChecking = true,
                    errorMessage = null,
                    statusMessage = "Checking GitHub Releases…",
                    verifiedApk = null,
                    showInstallPermissionNeeded = false
                )
            }

            val result = AppUpdateManager.checkForUpdate(
                rawRepo = repo,
                installedVersionName = BuildConfig.VERSION_NAME,
                installedVersionCode = BuildConfig.VERSION_CODE
            )

            val stamp = SimpleDateFormat("HH:mm", Locale.US).format(Date())
            when (result) {
                is UpdateCheckResult.UpdateAvailable -> {
                    _uiState.update {
                        it.copy(
                            isChecking = false,
                            checkResult = result,
                            lastCheckedLabel = "Checked at $stamp",
                            statusMessage = "New update available: v${result.release.versionName}",
                            errorMessage = null,
                            showUpdateDialog = true
                        )
                    }
                }
                is UpdateCheckResult.UpToDate -> {
                    _uiState.update {
                        it.copy(
                            isChecking = false,
                            checkResult = result,
                            lastCheckedLabel = "Checked at $stamp",
                            statusMessage = "Already Up to Date (v${BuildConfig.VERSION_NAME})",
                            errorMessage = null,
                            showUpdateDialog = true
                        )
                    }
                }
                UpdateCheckResult.NotConfigured -> {
                    _uiState.update {
                        it.copy(
                            isChecking = false,
                            checkResult = result,
                            lastCheckedLabel = "",
                            statusMessage = null,
                            errorMessage = "Please configure a valid GitHub repository (owner/repo).",
                            showUpdateDialog = true
                        )
                    }
                }
                is UpdateCheckResult.Error -> {
                    _uiState.update {
                        it.copy(
                            isChecking = false,
                            checkResult = result,
                            lastCheckedLabel = "Failed at $stamp",
                            statusMessage = null,
                            errorMessage = result.message,
                            showUpdateDialog = true
                        )
                    }
                }
            }
        }
    }

    fun downloadUpdate() {
        val available = _uiState.value.checkResult as? UpdateCheckResult.UpdateAvailable ?: return
        val repo = _uiState.value.activeRepo
        if (repo.isBlank() || _uiState.value.isDownloading) return

        downloadJob?.cancel()
        downloadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isDownloading = true,
                    downloadPercent = 0,
                    downloadedBytes = 0L,
                    totalBytes = available.release.apkAsset?.sizeBytes ?: 0L,
                    errorMessage = null,
                    statusMessage = "Downloading ${UpdateRepoUtils.EXPECTED_APK_NAME}…",
                    verifiedApk = null,
                    showInstallPermissionNeeded = false
                )
            }

            try {
                val res = AppUpdateManager.downloadAndVerifyUpdate(
                    context = getApplication(),
                    release = available.release,
                    expectedRepo = repo,
                    installedVersionCode = BuildConfig.VERSION_CODE
                ) { downloaded, total, pct ->
                    _uiState.update {
                        it.copy(
                            downloadedBytes = downloaded,
                            totalBytes = total,
                            downloadPercent = pct
                        )
                    }
                }

                res.fold(
                    onSuccess = { verified ->
                        val sigNote = if (verified.signatureMatchesInstalled) {
                            "Signature verified — updates cleanly without uninstalling."
                        } else {
                            "Warning: Signing certificate differs from installed app. Android may block in-place update."
                        }
                        _uiState.update {
                            it.copy(
                                isDownloading = false,
                                downloadPercent = 100,
                                verifiedApk = verified,
                                statusMessage = "Verified ${verified.fileName} (v${verified.versionName}). $sigNote",
                                errorMessage = null
                            )
                        }
                    },
                    onFailure = { err ->
                        _uiState.update {
                            it.copy(
                                isDownloading = false,
                                statusMessage = null,
                                errorMessage = err.message ?: "Failed to download or verify update APK."
                            )
                        }
                    }
                )
            } catch (_: CancellationException) {
                _uiState.update {
                    it.copy(
                        isDownloading = false,
                        downloadPercent = 0,
                        downloadedBytes = 0L,
                        statusMessage = "Update download cancelled.",
                        errorMessage = null
                    )
                }
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
    }

    fun installVerifiedUpdate() {
        val verified = _uiState.value.verifiedApk ?: return
        val ctx = getApplication<Application>()
        if (!AppUpdateManager.canRequestPackageInstalls(ctx)) {
            _uiState.update {
                it.copy(
                    showInstallPermissionNeeded = true,
                    statusMessage = "Allow \"Install unknown apps\" for WAQAS VIDEO PLAYER, then tap Install Update again."
                )
            }
            AppUpdateManager.openUnknownAppSourcesSettings(ctx)
            return
        }
        AppUpdateManager.launchOfficialInstaller(ctx, File(verified.filePath)).onFailure { err ->
            _uiState.update {
                it.copy(errorMessage = err.message ?: "Unable to open Android Package Installer.")
            }
        }
    }

    fun dismissDialog() {
        if (!_uiState.value.isDownloading) {
            _uiState.update { it.copy(showUpdateDialog = false) }
        }
    }

    fun clearMessages() {
        _uiState.update { it.copy(errorMessage = null, statusMessage = null) }
    }

    class Factory(private val application: Application) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return AppUpdateViewModel(application) as T
        }
    }
}
