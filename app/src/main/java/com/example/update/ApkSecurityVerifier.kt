package com.example.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/**
 * Cryptographically verifies downloaded APKs before prompting installation:
 * 1. Confines APK path inside app-private updates cache directory.
 * 2. Verifies optional release SHA-256 file checksum when published.
 * 3. Verifies packageName matches the installed app (blocks spoofing).
 * 4. Verifies archive versionCode is strictly greater than installed versionCode (blocks downgrade).
 * 5. Verifies signing certificate SHA-256 matches the installed app's trusted signing certificate
 *    (and optional pinned SHA-256 certificate if configured).
 */
class ApkSecurityVerifier(private val context: Context) {

    fun getInstalledVersionInfo(): InstalledAppVersion {
        val pm = context.packageManager
        val pkgInfo = getInstalledPackageInfo(pm)
        val versionName = pkgInfo?.versionName ?: "1.0.0"
        val versionCode = pkgInfo?.let { PackageInfoCompat.getLongVersionCode(it) } ?: 1L
        val certSha = pkgInfo?.let { extractSigningCertSha256List(it).firstOrNull() }.orEmpty()
        return InstalledAppVersion(
            versionName = versionName,
            versionCode = versionCode,
            signingCertSha256 = certSha
        )
    }

    suspend fun verifyDownloadedApk(
        apkFile: File,
        expectedFileSha256: String?,
        pinnedTrustedCertSha256: String?
    ): ApkVerificationResult = withContext(Dispatchers.IO) {
        val updatesDir = File(context.cacheDir, "updates").canonicalFile
        val canonicalApk = apkFile.canonicalFile

        if (!canonicalApk.exists() || canonicalApk.length() <= 0L) {
            return@withContext ApkVerificationResult(
                isValid = false,
                failureReason = "Downloaded APK file is missing or empty."
            )
        }

        // Strict path confinement inside app-private cache/updates/
        if (!canonicalApk.path.startsWith(updatesDir.path + File.separator)) {
            return@withContext ApkVerificationResult(
                isValid = false,
                failureReason = "Security check failed: APK file path is outside the trusted update sandbox."
            )
        }

        // 1. Compute full APK SHA-256 checksum
        val actualFileSha256 = computeFileSha256(canonicalApk)
        if (!expectedFileSha256.isNullOrBlank() &&
            !actualFileSha256.equals(expectedFileSha256.trim(), ignoreCase = true)
        ) {
            canonicalApk.delete()
            return@withContext ApkVerificationResult(
                isValid = false,
                fileSha256 = actualFileSha256,
                failureReason = "APK SHA-256 checksum mismatch. The download may be corrupted or tampered with."
            )
        }

        // 2. Inspect APK archive metadata and signing certificates
        val pm = context.packageManager
        val archiveInfo = getArchivePackageInfo(pm, canonicalApk.absolutePath)
        if (archiveInfo == null) {
            canonicalApk.delete()
            return@withContext ApkVerificationResult(
                isValid = false,
                fileSha256 = actualFileSha256,
                failureReason = "Downloaded file is not a valid Android APK package."
            )
        }

        // 3. Enforce matching package name so user data & app identity stay intact
        if (archiveInfo.packageName != context.packageName) {
            canonicalApk.delete()
            return@withContext ApkVerificationResult(
                isValid = false,
                fileSha256 = actualFileSha256,
                failureReason = "Package ID mismatch (${archiveInfo.packageName}). Update rejected for security."
            )
        }

        val installed = getInstalledVersionInfo()
        val archiveCode = PackageInfoCompat.getLongVersionCode(archiveInfo)
        val archiveName = archiveInfo.versionName ?: ""

        // 4. Prevent downgrade attacks
        if (archiveCode <= installed.versionCode) {
            canonicalApk.delete()
            return@withContext ApkVerificationResult(
                isValid = false,
                fileSha256 = actualFileSha256,
                archiveVersionName = archiveName,
                archiveVersionCode = archiveCode,
                failureReason = "Downloaded APK (code $archiveCode) is not newer than installed version (code ${installed.versionCode})."
            )
        }

        // 5. Cryptographic signing certificate verification
        val installedCerts = getInstalledPackageInfo(pm)?.let { extractSigningCertSha256List(it) }.orEmpty()
        val archiveCerts = extractSigningCertSha256List(archiveInfo)
        if (archiveCerts.isEmpty() || installedCerts.isEmpty()) {
            canonicalApk.delete()
            return@withContext ApkVerificationResult(
                isValid = false,
                fileSha256 = actualFileSha256,
                failureReason = "APK has no valid signing certificate. Unsigned APKs are blocked."
            )
        }

        val normalizedPinned = normalizeCertFingerprint(pinnedTrustedCertSha256)
        val matchesInstalled = archiveCerts.any { cert -> cert in installedCerts }
        val matchesPinned = normalizedPinned.isEmpty() || archiveCerts.any { cert -> cert == normalizedPinned }

        if (!matchesInstalled || !matchesPinned) {
            canonicalApk.delete()
            return@withContext ApkVerificationResult(
                isValid = false,
                fileSha256 = actualFileSha256,
                certSha256 = archiveCerts.first(),
                failureReason = "APK signing certificate does not match this app's trusted release signature. Update blocked and deleted."
            )
        }

        ApkVerificationResult(
            isValid = true,
            fileSha256 = actualFileSha256,
            certSha256 = archiveCerts.first(),
            archiveVersionName = archiveName,
            archiveVersionCode = archiveCode
        )
    }

    @Suppress("DEPRECATION")
    private fun getInstalledPackageInfo(pm: PackageManager): PackageInfo? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            } else {
                pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
            }
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun getArchivePackageInfo(pm: PackageManager, apkPath: String): PackageInfo? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(
                    apkPath,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNING_CERTIFICATES)
            } else {
                pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNATURES)
            }
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun extractSigningCertSha256List(packageInfo: PackageInfo): List<String> {
        val signatures: Array<Signature>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = packageInfo.signingInfo
            when {
                signingInfo == null -> null
                signingInfo.hasMultipleSigners() -> signingInfo.apkContentsSigners
                else -> signingInfo.signingCertificateHistory
            }
        } else {
            packageInfo.signatures
        }

        return signatures.orEmpty().map { sig ->
            val digest = MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
            digest.joinToString(":") { b -> "%02X".format(b) }
        }
    }

    private fun normalizeCertFingerprint(raw: String?): String {
        val hexOnly = raw.orEmpty().uppercase().filter { it in '0'..'9' || it in 'A'..'F' }
        if (hexOnly.length != 64) return ""
        return hexOnly.chunked(2).joinToString(":")
    }

    private fun computeFileSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
