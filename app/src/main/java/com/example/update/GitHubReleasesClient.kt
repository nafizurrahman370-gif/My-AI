package com.example.update

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

private const val TAG = "GitHubReleasesClient"

/**
 * Queries official public GitHub Releases API without requiring or embedding
 * any GitHub tokens or private credentials inside the APK.
 */
class GitHubReleasesClient(
    private val httpClient: OkHttpClient = buildSecureGitHubHttpClient()
) {
    companion object {
        private val REPO_SLUG_REGEX = Regex("""^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$""")

        val ALLOWED_GITHUB_HOSTS = setOf(
            "api.github.com",
            "github.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com",
            "github-releases.githubusercontent.com"
        )

        fun isValidRepoSlug(repoSlug: String): Boolean {
            return REPO_SLUG_REGEX.matches(repoSlug.trim())
        }

        fun isTrustedGitHubUrl(rawUrl: String): Boolean {
            val url = rawUrl.toHttpUrlOrNull() ?: return false
            if (!url.isHttps) return false
            val host = url.host.lowercase()
            return host in ALLOWED_GITHUB_HOSTS
        }

        fun buildSecureGitHubHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .addNetworkInterceptor { chain ->
                val req = chain.request()
                val url = req.url
                if (!url.isHttps || url.host.lowercase() !in ALLOWED_GITHUB_HOSTS) {
                    throw IOException("Blocked untrusted redirect or non-HTTPS host: ${url.host}")
                }
                chain.proceed(req)
            }
            .build()
    }

    suspend fun fetchLatestRelease(repoSlug: String): Result<AppReleaseInfo> =
        withContext(Dispatchers.IO) {
            val cleaned = repoSlug.trim()
            if (!isValidRepoSlug(cleaned)) {
                return@withContext Result.failure(
                    IllegalArgumentException("Configure a valid GitHub repository (owner/repo) in Settings.")
                )
            }

            val url = "https://api.github.com/repos/$cleaned/releases/latest"
            try {
                val request = Request.Builder()
                    .url(url)
                    .header("Accept", "application/vnd.github+json")
                    .header("X-GitHub-Api-Version", "2022-11-28")
                    .header("User-Agent", "MyAI-Android-Updater")
                    .get()
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    when {
                        response.code == 404 -> {
                            return@withContext Result.failure(
                                IllegalStateException("No published GitHub Releases found for $cleaned.")
                            )
                        }
                        response.code == 403 -> {
                            return@withContext Result.failure(
                                IllegalStateException("GitHub API rate limit reached. Please try again shortly.")
                            )
                        }
                        !response.isSuccessful -> {
                            return@withContext Result.failure(
                                IllegalStateException("GitHub Releases returned HTTP ${response.code}.")
                            )
                        }
                    }
                    val body = response.body?.string().orEmpty()
                    val json = JSONObject(body)
                    Result.success(parseReleaseJson(json))
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to fetch latest GitHub Release for $cleaned", e)
                Result.failure(e)
            }
        }

    suspend fun fetchReleaseHistory(repoSlug: String, limit: Int = 10): Result<List<AppReleaseInfo>> =
        withContext(Dispatchers.IO) {
            val cleaned = repoSlug.trim()
            if (!isValidRepoSlug(cleaned)) {
                return@withContext Result.failure(
                    IllegalArgumentException("Configure a valid GitHub repository (owner/repo) in Settings.")
                )
            }

            val url = "https://api.github.com/repos/$cleaned/releases?per_page=$limit"
            try {
                val request = Request.Builder()
                    .url(url)
                    .header("Accept", "application/vnd.github+json")
                    .header("X-GitHub-Api-Version", "2022-11-28")
                    .header("User-Agent", "MyAI-Android-Updater")
                    .get()
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        return@withContext Result.failure(
                            IllegalStateException("Could not load release history (HTTP ${response.code}).")
                        )
                    }
                    val body = response.body?.string().orEmpty()
                    val array = JSONArray(body)
                    val list = mutableListOf<AppReleaseInfo>()
                    for (i in 0 until array.length()) {
                        val obj = array.optJSONObject(i) ?: continue
                        if (obj.optBoolean("draft", false)) continue
                        list += parseReleaseJson(obj)
                    }
                    Result.success(list)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to fetch GitHub release history", e)
                Result.failure(e)
            }
        }

    suspend fun fetchExpectedSha256(checksumUrl: String): String? = withContext(Dispatchers.IO) {
        if (!isTrustedGitHubUrl(checksumUrl)) return@withContext null
        try {
            val request = Request.Builder()
                .url(checksumUrl)
                .header("User-Agent", "MyAI-Android-Updater")
                .get()
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val raw = response.body?.string().orEmpty().trim()
                val match = Regex("""\b([A-Fa-f0-9]{64})\b""").find(raw)
                match?.groupValues?.getOrNull(1)?.lowercase()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to download optional SHA-256 checksum asset", e)
            null
        }
    }

    private fun parseReleaseJson(obj: JSONObject): AppReleaseInfo {
        val tagName = obj.optString("tag_name", "").trim()
        val title = obj.optString("name", "").trim().ifBlank { tagName }
        val body = obj.optString("body", "").trim()
        val publishedAt = obj.optString("published_at", "")
        val htmlUrl = obj.optString("html_url", "")
        val isPrerelease = obj.optBoolean("prerelease", false)

        val assets = obj.optJSONArray("assets")
        var apkUrl: String? = null
        var apkName: String? = null
        var apkSize = 0L
        var checksumUrl: String? = null

        if (assets != null) {
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name", "")
                val downloadUrl = asset.optString("browser_download_url", "")
                if (!isTrustedGitHubUrl(downloadUrl)) continue

                if (name.endsWith(".apk", ignoreCase = true) && apkUrl == null) {
                    apkUrl = downloadUrl
                    apkName = name
                    apkSize = asset.optLong("size", 0L)
                } else if ((name.endsWith(".sha256", ignoreCase = true) ||
                        name.endsWith(".sha256.txt", ignoreCase = true)) && checksumUrl == null
                ) {
                    checksumUrl = downloadUrl
                }
            }
        }

        val normalizedVersion = VersionComparator.normalizeVersionName(tagName)
        val codeHint = VersionComparator.extractVersionCodeHint("$title\n$body\n${apkName.orEmpty()}")

        return AppReleaseInfo(
            tagName = tagName,
            versionName = normalizedVersion,
            versionCodeHint = codeHint,
            title = title,
            changelog = body.ifBlank { "Bug fixes, model updates, and performance improvements." },
            publishedAt = publishedAt,
            htmlUrl = if (isTrustedGitHubUrl(htmlUrl)) htmlUrl else "",
            apkDownloadUrl = apkUrl,
            apkFileName = apkName,
            apkSizeBytes = apkSize,
            checksumDownloadUrl = checksumUrl,
            isPrerelease = isPrerelease
        )
    }
}
