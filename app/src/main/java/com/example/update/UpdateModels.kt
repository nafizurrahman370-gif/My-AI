package com.example.update

data class InstalledAppVersion(
    val versionName: String,
    val versionCode: Long,
    val signingCertSha256: String
)

data class AppReleaseInfo(
    val tagName: String,
    val versionName: String,
    val versionCodeHint: Long?,
    val title: String,
    val changelog: String,
    val publishedAt: String,
    val htmlUrl: String,
    val apkDownloadUrl: String?,
    val apkFileName: String?,
    val apkSizeBytes: Long,
    val checksumDownloadUrl: String?,
    val isPrerelease: Boolean = false
)

data class ApkVerificationResult(
    val isValid: Boolean,
    val fileSha256: String = "",
    val certSha256: String = "",
    val archiveVersionName: String = "",
    val archiveVersionCode: Long = 0L,
    val failureReason: String? = null
)

sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data object Checking : UpdateUiState
    data class UpToDate(
        val installed: InstalledAppVersion,
        val lastCheckedAt: Long
    ) : UpdateUiState

    data class UpdateAvailable(
        val release: AppReleaseInfo,
        val installed: InstalledAppVersion,
        val showPromptDialog: Boolean
    ) : UpdateUiState

    data class Downloading(
        val release: AppReleaseInfo,
        val bytesDownloaded: Long,
        val totalBytes: Long,
        val progress: Float
    ) : UpdateUiState

    data class Verifying(
        val release: AppReleaseInfo
    ) : UpdateUiState

    data class ReadyToInstall(
        val release: AppReleaseInfo,
        val apkFilePath: String,
        val verifiedCertSha256: String,
        val fileSha256: String
    ) : UpdateUiState

    data class Error(
        val message: String,
        val release: AppReleaseInfo? = null,
        val canRetry: Boolean = true
    ) : UpdateUiState
}
