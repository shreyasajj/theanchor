package com.anchor.data.update

import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Named

sealed interface UpdateCheck {
    data class UpToDate(val latestTag: String) : UpdateCheck
    data class Available(val tag: String, val versionCode: Long, val apk: GitHubAsset) : UpdateCheck
    data class Failed(val reason: String) : UpdateCheck
}

/** Asks GitHub for the latest release and compares it with what is installed. */
class UpdateChecker @Inject constructor(
    private val api: GitHubReleasesApi,
    @Named(RELEASES_URL) private val latestUrl: String,
) {
    suspend fun check(installedVersionCode: Long): UpdateCheck {
        val release = try {
            api.latest(latestUrl)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            return UpdateCheck.Failed("Couldn't reach GitHub")
        }
        if (release.draft || release.prerelease) return UpdateCheck.UpToDate(release.tagName)
        val code = ReleaseVersion.codeOf(release.tagName)
            ?: return UpdateCheck.Failed("Latest release ${release.tagName} isn't a version")
        if (code <= installedVersionCode) return UpdateCheck.UpToDate(release.tagName)
        val apk = ReleaseVersion.releaseApk(release.assets)
            ?: return UpdateCheck.Failed("Release ${release.tagName} has no APK")
        return UpdateCheck.Available(release.tagName, code, apk)
    }

    companion object {
        const val RELEASES_URL = "latestReleaseUrl"
        const val REPOSITORY = "shreyasajj/theanchor"
        const val LATEST_URL = "https://api.github.com/repos/$REPOSITORY/releases/latest"
    }
}
