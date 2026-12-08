package com.example.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Downloads verified release APKs over HTTPS from GitHub Releases into an isolated
 * cache directory and hands off verified APKs to Android's official system package
 * installer via FileProvider (never installing silently or bypassing OS prompts).
 */
class ApkUpdateDownloader(
    private val context: Context,
    private val httpClient: OkHttpClient = GitHubReleasesClient.buildSecureGitHubHttpClient()
) {
    private val updatesDir: File
        get() = File(context.cacheDir, "updates").apply { mkdirs() }

    suspend fun downloadApk(
        release: AppReleaseInfo,
        onProgress: (bytesDownloaded: Long, totalBytes: Long, fraction: Float) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val downloadUrl = release.apkDownloadUrl
            ?: throw IOException("This GitHub Release does not contain an Android APK asset.")
        if (!GitHubReleasesClient.isTrustedGitHubUrl(downloadUrl)) {
            throw SecurityException("Blocked untrusted download URL. Only official GitHub Releases HTTPS URLs are permitted.")
        }

        // Remove older cached APKs before starting a fresh download
        cleanupOldUpdates()

        val safeVersion = release.versionName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val targetFile = File(updatesDir, "my_ai_update_$safeVersion.apk")
        val partFile = File(updatesDir, "my_ai_update_$safeVersion.apk.part")

        if (!targetFile.canonicalPath.startsWith(updatesDir.canonicalPath + File.separator)) {
            throw SecurityException("Invalid update cache path.")
        }

        val request = Request.Builder()
            .url(downloadUrl)
            .header("User-Agent", "MyAI-Android-Updater")
            .get()
            .build()

        try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("APK download failed with HTTP ${response.code}.")
                }
                val body = response.body ?: throw IOException("Empty APK response body.")
                val totalBytes = body.contentLength().takeIf { it > 0L } ?: release.apkSizeBytes

                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var downloaded = 0L
                        var lastEmitted = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            if (downloaded - lastEmitted >= 64 * 1024L || downloaded == totalBytes) {
                                lastEmitted = downloaded
                                val fraction = if (totalBytes > 0L) {
                                    (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                                } else 0f
                                onProgress(downloaded, totalBytes, fraction)
                            }
                        }
                        output.flush()
                        onProgress(downloaded, totalBytes.coerceAtLeast(downloaded), 1f)
                    }
                }
            }

            if (targetFile.exists()) targetFile.delete()
            if (!partFile.renameTo(targetFile)) {
                throw IOException("Could not finalize downloaded APK file.")
            }
            targetFile
        } catch (e: Exception) {
            partFile.delete()
            targetFile.delete()
            throw e
        }
    }

    fun canRequestPackageInstalls(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun buildInstallUnknownAppsSettingsIntent(): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Builds the standard user-prompted Android system installer Intent using a scoped FileProvider URI.
     * Never installs silently or bypasses Android's package installer confirmation dialog.
     */
    fun buildSystemInstallIntent(apkFilePath: String): Intent? {
        val apkFile = File(apkFilePath).canonicalFile
        if (!apkFile.exists()) return null
        if (!apkFile.path.startsWith(updatesDir.canonicalPath + File.separator)) return null

        val contentUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.updateprovider",
            apkFile
        )

        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun buildOpenReleaseInBrowserIntent(releaseUrl: String): Intent? {
        if (!GitHubReleasesClient.isTrustedGitHubUrl(releaseUrl)) return null
        return Intent(Intent.ACTION_VIEW, Uri.parse(releaseUrl)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun cleanupOldUpdates() {
        updatesDir.listFiles()?.forEach { file ->
            runCatching { file.delete() }
        }
    }
}
