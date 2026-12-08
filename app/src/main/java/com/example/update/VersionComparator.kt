package com.example.update

/**
 * Android-compatible semantic version and versionCode comparator.
 * Handles tags such as "v1.2.3", "1.2.3", "v2.0.0-beta.1", and optional
 * integer versionCode metadata embedded in release notes.
 */
object VersionComparator {

    private val SEMVER_REGEX = Regex("""^[vV]?(\d+)(?:\.(\d+))?(?:\.(\d+))?(?:-([0-9A-Za-z.-]+))?""")
    private val VERSION_CODE_REGEX = Regex("""versionCode\s*[:=]\s*(\d+)""", RegexOption.IGNORE_CASE)

    fun extractVersionCodeHint(text: String): Long? {
        return VERSION_CODE_REGEX.find(text)?.groupValues?.getOrNull(1)?.toLongOrNull()
    }

    fun normalizeVersionName(rawTag: String): String {
        return rawTag.trim().removePrefix("v").removePrefix("V")
    }

    /**
     * Returns true when [latest] is strictly newer than [installed].
     */
    fun isUpdateAvailable(installed: InstalledAppVersion, latest: AppReleaseInfo): Boolean {
        if (latest.versionCodeHint != null && latest.versionCodeHint > installed.versionCode) {
            return true
        }
        return compareSemVer(latest.versionName, installed.versionName) > 0
    }

    /**
     * Compares two semantic version strings.
     * Returns > 0 if [a] > [b], < 0 if [a] < [b], or 0 if equal.
     */
    fun compareSemVer(a: String, b: String): Int {
        val parsedA = parseSemVer(a)
        val parsedB = parseSemVer(b)

        if (parsedA.major != parsedB.major) return parsedA.major.compareTo(parsedB.major)
        if (parsedA.minor != parsedB.minor) return parsedA.minor.compareTo(parsedB.minor)
        if (parsedA.patch != parsedB.patch) return parsedA.patch.compareTo(parsedB.patch)

        // Stable release (no pre-release tag) is always newer than pre-release of same version
        val preA = parsedA.preRelease
        val preB = parsedB.preRelease
        return when {
            preA == null && preB == null -> 0
            preA == null && preB != null -> 1
            preA != null && preB == null -> -1
            else -> comparePreRelease(preA!!, preB!!)
        }
    }

    private data class SemVer(
        val major: Int,
        val minor: Int,
        val patch: Int,
        val preRelease: String?
    )

    private fun parseSemVer(raw: String): SemVer {
        val match = SEMVER_REGEX.find(raw.trim())
            ?: return SemVer(0, 0, 0, null)
        return SemVer(
            major = match.groupValues[1].toIntOrNull() ?: 0,
            minor = match.groupValues[2].toIntOrNull() ?: 0,
            patch = match.groupValues[3].toIntOrNull() ?: 0,
            preRelease = match.groupValues[4].takeIf { it.isNotBlank() }
        )
    }

    private fun comparePreRelease(a: String, b: String): Int {
        val partsA = a.split(".")
        val partsB = b.split(".")
        val max = maxOf(partsA.size, partsB.size)
        for (i in 0 until max) {
            val partA = partsA.getOrNull(i) ?: return -1
            val partB = partsB.getOrNull(i) ?: return 1
            val numA = partA.toIntOrNull()
            val numB = partB.toIntOrNull()
            val cmp = when {
                numA != null && numB != null -> numA.compareTo(numB)
                else -> partA.compareTo(partB, ignoreCase = true)
            }
            if (cmp != 0) return cmp
        }
        return 0
    }
}
