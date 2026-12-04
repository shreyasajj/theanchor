package com.anchor.data.update

/**
 * CI releases as vX.Y.Z and builds the APK with versionCode
 * X * 1000000 + Y * 1000 + Z (see .github/workflows/ci.yml), so the code can
 * be worked out from the tag alone, before downloading anything.
 */
object ReleaseVersion {
    private val TAG = Regex("""^v?(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")

    /** The versionCode a release tag will install as, or null if it is not vX.Y.Z. */
    fun codeOf(tag: String): Long? {
        val (major, minor, patch) = TAG.matchEntire(tag.trim())?.destructured ?: return null
        return major.toLong() * 1_000_000 + minor.toLong() * 1_000 + patch.toLong()
    }

    /** The release APK, never the debug one, which is signed with another key. */
    fun releaseApk(assets: List<GitHubAsset>): GitHubAsset? =
        assets.firstOrNull { it.name.endsWith(".apk") && !it.name.endsWith("-debug.apk") }
}
