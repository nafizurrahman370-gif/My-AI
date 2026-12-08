package com.example

import com.example.update.AppReleaseInfo
import com.example.update.GitHubReleasesClient
import com.example.update.InstalledAppVersion
import com.example.update.VersionComparator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionComparatorTest {

    @Test
    fun semVerComparison_handlesMajorMinorPatchAndPrerelease() {
        assertTrue(VersionComparator.compareSemVer("1.2.0", "1.1.9") > 0)
        assertTrue(VersionComparator.compareSemVer("2.0.0", "1.9.9") > 0)
        assertTrue(VersionComparator.compareSemVer("1.2.0", "1.2.0-beta.1") > 0)
        assertEquals(0, VersionComparator.compareSemVer("v1.0.0", "1.0.0"))
        assertTrue(VersionComparator.compareSemVer("1.0.0", "1.0.1") < 0)
    }

    @Test
    fun isUpdateAvailable_respectsVersionCodeAndSemVer() {
        val installed = InstalledAppVersion(
            versionName = "1.0.0",
            versionCode = 1L,
            signingCertSha256 = "AA:BB"
        )
        val newerRelease = AppReleaseInfo(
            tagName = "v1.0.5",
            versionName = "1.0.5",
            versionCodeHint = 1005L,
            title = "My AI v1.0.5",
            changelog = "Improvements",
            publishedAt = "2026-12-07T00:00:00Z",
            htmlUrl = "https://github.com/owner/my-ai/releases/tag/v1.0.5",
            apkDownloadUrl = "https://github.com/owner/my-ai/releases/download/v1.0.5/my-ai.apk",
            apkFileName = "my-ai.apk",
            apkSizeBytes = 12_000_000L,
            checksumDownloadUrl = null
        )
        assertTrue(VersionComparator.isUpdateAvailable(installed, newerRelease))

        val sameRelease = newerRelease.copy(tagName = "v1.0.0", versionName = "1.0.0", versionCodeHint = 1L)
        assertFalse(VersionComparator.isUpdateAvailable(installed, sameRelease))
    }

    @Test
    fun githubUrlAndSlugValidation_blocksUntrustedHosts() {
        assertTrue(GitHubReleasesClient.isValidRepoSlug("nafiz/my-ai-android"))
        assertFalse(GitHubReleasesClient.isValidRepoSlug("https://evil.com/repo"))
        assertFalse(GitHubReleasesClient.isValidRepoSlug("../etc/passwd"))

        assertTrue(GitHubReleasesClient.isTrustedGitHubUrl("https://github.com/user/repo/releases/download/v1.0.1/app.apk"))
        assertTrue(GitHubReleasesClient.isTrustedGitHubUrl("https://objects.githubusercontent.com/some-asset"))
        assertFalse(GitHubReleasesClient.isTrustedGitHubUrl("http://github.com/user/repo/app.apk"))
        assertFalse(GitHubReleasesClient.isTrustedGitHubUrl("https://evil-mirror.example.com/app.apk"))
    }
}
