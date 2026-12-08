package com.example.update

import android.content.Context
import android.content.Intent
import com.example.data.local.UserPreferencesRepository
import kotlinx.coroutines.flow.first
import java.io.File

/**
 * Coordinates startup/manual update checks, release history loading, secure APK
 * downloads, cryptographic signature verification, and OS installer handoff.
 */
class AppUpdateManager(
    private val context: Context,
    private val preferencesRepository: UserPreferencesRepository,
    private val releasesClient: GitHubReleasesClient = GitHubReleasesClient(),
    private val verifier: ApkSecurityVerifier = ApkSecurityVerifier(context),
    private val downloader: ApkUpdateDownloader = ApkUpdateDownloader(context)
) {
    fun getInstalledVersion(): InstalledAppVersion = verifier.getInstalledVersionInfo()

    fun syncPeriodicChecks(enabled: Boolean) {
        UpdateCheckWorker.syncPeriodicSchedule(context, enabled)
    }

    suspend fun checkForUpdates(
        userInitiated: Boolean,
        isOnline: Boolean
    ): UpdateUiState {
        val prefs = preferencesRepository.preferencesFlow.first()
        val installed = verifier.getInstalledVersionInfo()

        if (!userInitiated && (!prefs.autoUpdateEnabled || prefs.offlineOnlyMode)) {
            return UpdateUiState.Idle
        }

        if (!GitHubReleasesClient.isValidRepoSlug(prefs.githubReleasesRepo)) {
            return if (userInitiated) {
                UpdateUiState.Error(
                    message = "Configure your official GitHub repository (owner/repo) in Settings → App Updates first.",
                    canRetry = false
                )
            } else {
                UpdateUiState.Idle
            }
        }

        if (!isOnline) {
            return if (userInitiated) {
                UpdateUiState.Error(
                    message = "No internet connection. Connect to the internet to check GitHub Releases for updates.",
                    canRetry = true
                )
            } else {
                UpdateUiState.Idle
            }
        }

        val result = releasesClient.fetchLatestRelease(prefs.githubReleasesRepo)
        val now = System.currentTimeMillis()
        preferencesRepository.recordUpdateCheck(now)

        return result.fold(
            onSuccess = { latest ->
                val isNewer = VersionComparator.isUpdateAvailable(installed, latest)
                if (!isNewer) {
                    UpdateNotificationHelper.cancelUpdateNotification(context)
                    UpdateUiState.UpToDate(installed = installed, lastCheckedAt = now)
                } else {
                    val isSnoozed = !userInitiated &&
                        prefs.remindLaterVersionTag == latest.tagName &&
                        now < prefs.remindLaterUntilMs
                    if (!isSnoozed) {
                        UpdateNotificationHelper.showUpdateAvailableNotification(context, latest)
                    }
                    UpdateUiState.UpdateAvailable(
                        release = latest,
                        installed = installed,
                        showPromptDialog = !isSnoozed
                    )
                }
            },
            onFailure = { error ->
                if (userInitiated) {
                    UpdateUiState.Error(
                        message = error.localizedMessage ?: "Failed to check GitHub Releases for updates.",
                        canRetry = true
                    )
                } else {
                    UpdateUiState.Idle
                }
            }
        )
    }

    suspend fun fetchReleaseHistory(): Result<List<AppReleaseInfo>> {
        val prefs = preferencesRepository.preferencesFlow.first()
        return releasesClient.fetchReleaseHistory(prefs.githubReleasesRepo)
    }

    suspend fun downloadAndVerifyUpdate(
        release: AppReleaseInfo,
        onProgress: (bytesDownloaded: Long, totalBytes: Long, fraction: Float) -> Unit,
        onVerifying: () -> Unit
    ): UpdateUiState {
        val prefs = preferencesRepository.preferencesFlow.first()
        var downloadedFile: File? = null
        return try {
            val file = downloader.downloadApk(release, onProgress)
            downloadedFile = file
            onVerifying()

            val expectedSha256 = release.checksumDownloadUrl?.let {
                releasesClient.fetchExpectedSha256(it)
            }
            val verification = verifier.verifyDownloadedApk(
                apkFile = file,
                expectedFileSha256 = expectedSha256,
                pinnedTrustedCertSha256 = prefs.trustedSigningCertSha256
            )
            if (!verification.isValid) {
                file.delete()
                UpdateUiState.Error(
                    message = verification.failureReason ?: "APK signature verification failed.",
                    release = release,
                    canRetry = true
                )
            } else {
                UpdateUiState.ReadyToInstall(
                    release = release,
                    apkFilePath = file.absolutePath,
                    verifiedCertSha256 = verification.certSha256,
                    fileSha256 = verification.fileSha256
                )
            }
        } catch (e: Exception) {
            downloadedFile?.delete()
            if (e is kotlinx.coroutines.CancellationException) throw e
            UpdateUiState.Error(
                message = e.localizedMessage ?: "Download failed due to a network error.",
                release = release,
                canRetry = true
            )
        }
    }

    suspend fun remindMeLater(versionTag: String) {
        preferencesRepository.setRemindMeLater(versionTag)
        UpdateNotificationHelper.cancelUpdateNotification(context)
    }

    fun canRequestPackageInstalls(): Boolean = downloader.canRequestPackageInstalls()

    fun buildUnknownSourcesSettingsIntent(): Intent = downloader.buildInstallUnknownAppsSettingsIntent()

    fun buildInstallIntent(apkFilePath: String): Intent? = downloader.buildSystemInstallIntent(apkFilePath)

    fun buildBrowserReleaseIntent(releaseUrl: String): Intent? =
        downloader.buildOpenReleaseInBrowserIntent(releaseUrl)
}
