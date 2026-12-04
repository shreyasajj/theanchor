package com.anchor.data.update

import com.google.common.truth.Truth.assertThat
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertThrows
import org.junit.Test
import retrofit2.Retrofit

class UpdateCheckerTest {

    private val apk = GitHubAsset("anchor-1.2.0.apk", "https://x/anchor-1.2.0.apk", digest = "sha256:ab")

    private fun checker(release: () -> GitHubRelease) = UpdateChecker(api = object : GitHubReleasesApi {
        override suspend fun latest(url: String, accept: String): GitHubRelease {
            assertThat(url).isEqualTo(UpdateChecker.LATEST_URL)
            return release()
        }
    }, latestUrl = UpdateChecker.LATEST_URL)

    @Test
    fun `a newer release is offered with its APK`() = runTest {
        val result = checker { GitHubRelease("v1.2.0", assets = listOf(apk)) }.check(1_001_000)
        assertThat(result).isEqualTo(UpdateCheck.Available("v1.2.0", 1_002_000, apk))
    }

    @Test
    fun `the same or an older release is up to date`() = runTest {
        assertThat(checker { GitHubRelease("v1.2.0", assets = listOf(apk)) }.check(1_002_000))
            .isEqualTo(UpdateCheck.UpToDate("v1.2.0"))
        assertThat(checker { GitHubRelease("v1.0.0") }.check(1_002_000))
            .isEqualTo(UpdateCheck.UpToDate("v1.0.0"))
    }

    @Test
    fun `drafts and prereleases are never installed`() = runTest {
        assertThat(checker { GitHubRelease("v9.0.0", prerelease = true, assets = listOf(apk)) }.check(1))
            .isInstanceOf(UpdateCheck.UpToDate::class.java)
        assertThat(checker { GitHubRelease("v9.0.0", draft = true, assets = listOf(apk)) }.check(1))
            .isInstanceOf(UpdateCheck.UpToDate::class.java)
    }

    @Test
    fun `an odd tag, a missing APK or no network is a failure, never a crash`() = runTest {
        assertThat(checker { GitHubRelease("nightly") }.check(1)).isInstanceOf(UpdateCheck.Failed::class.java)
        assertThat(checker { GitHubRelease("v9.0.0") }.check(1)).isInstanceOf(UpdateCheck.Failed::class.java)
        assertThat(checker { error("offline") }.check(1)).isEqualTo(UpdateCheck.Failed("Couldn't reach GitHub"))
    }

    @Test
    fun `cancellation is not swallowed`() {
        assertThrows(CancellationException::class.java) {
            kotlinx.coroutines.runBlocking { checker { throw CancellationException() }.check(1) }
        }
    }

    @Test
    fun `GitHub's JSON is read, unknown fields and all`() = runTest {
        val server = MockWebServer().apply { start() }
        server.enqueue(
            MockResponse().setBody(
                """{"tag_name":"v1.1.0","name":"x","draft":false,"prerelease":false,"assets":[
                  {"name":"anchor-1.1.0.apk","browser_download_url":"https://h/a.apk","size":12,
                   "digest":"sha256:00","uploader":{"login":"bot"}}]}"""
            )
        )
        val api = Retrofit.Builder().baseUrl(server.url("/")).client(OkHttpClient())
            .addConverterFactory(Json { ignoreUnknownKeys = true }.asConverterFactory("application/json".toMediaType()))
            .build().create(GitHubReleasesApi::class.java)
        val release = api.latest(server.url("/latest").toString())
        assertThat(release.tagName).isEqualTo("v1.1.0")
        assertThat(release.assets.single()).isEqualTo(GitHubAsset("anchor-1.1.0.apk", "https://h/a.apk", 12, "sha256:00"))
        assertThat(server.takeRequest().getHeader("Accept")).isEqualTo("application/vnd.github+json")
        server.shutdown()
    }
}
