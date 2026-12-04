package com.anchor.data.update

import com.anchor.data.settings.AnchorSettings
import com.anchor.data.settings.SettingsProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AppUpdaterTest {

    @get:Rule val temp = TemporaryFolder()

    private val apk = GitHubAsset("anchor-1.2.0.apk", "https://x/a.apk")
    private var latest: () -> GitHubRelease = { GitHubRelease("v1.2.0", assets = listOf(apk)) }
    private var settings = AnchorSettings()
    private var debuggable = false
    private var downloaded: File? = null
    private var downloads = 0
    private val installed = mutableListOf<File>()
    private var installFails = false
    private var locked = false

    private fun updater(): AppUpdater {
        val checker = UpdateChecker(object : GitHubReleasesApi {
            override suspend fun latest(url: String, accept: String) = latest()
        }, "https://example/latest")
        val downloader = object : ApkDownloader(OkHttpClient()) {
            override fun download(asset: GitHubAsset, dir: File): File? {
                downloads++
                return downloaded
            }
        }
        val build = object : InstalledBuild {
            override val versionCode = 1_001_000L
            override val versionName = "1.1.0"
            override val isDebuggable get() = debuggable
            override val downloadDir: File get() = temp.root
        }
        return AppUpdater(
            checker, downloader,
            ApkInstaller { if (installFails) error("no") else installed += it },
            build, SettingsProvider { settings },
        ).also { it.lockActive = { locked } }
    }

    @Test
    fun `a newer release is downloaded and installed`() = runTest {
        downloaded = temp.newFile("a.apk")
        val u = updater()
        assertThat(u.run()).isEqualTo(UpdateOutcome.DONE)
        assertThat(installed).containsExactly(downloaded)
        assertThat(u.status.value).isEqualTo(UpdateStatus.Installing("v1.2.0"))
    }

    @Test
    fun `up to date installs nothing`() = runTest {
        latest = { GitHubRelease("v1.1.0") }
        val u = updater()
        assertThat(u.run()).isEqualTo(UpdateOutcome.DONE)
        assertThat(u.status.value).isEqualTo(UpdateStatus.UpToDate("v1.1.0"))
        assertThat(downloads).isEqualTo(0)
    }

    @Test
    fun `switched off, the schedule does nothing but a tap still checks`() = runTest {
        settings = AnchorSettings(autoUpdate = false)
        downloaded = temp.newFile("a.apk")
        val u = updater()
        assertThat(u.run()).isEqualTo(UpdateOutcome.DONE)
        assertThat(u.status.value).isEqualTo(UpdateStatus.Off)
        u.run(manual = true)
        assertThat(installed).hasSize(1)
    }

    @Test
    fun `a debug build never updates`() = runTest {
        debuggable = true
        val u = updater()
        assertThat(u.run(manual = true)).isEqualTo(UpdateOutcome.DONE)
        assertThat(u.status.value).isEqualTo(UpdateStatus.DebugBuild)
    }

    @Test
    fun `an install never takes down a lock that is up`() = runTest {
        downloaded = temp.newFile("a.apk")
        locked = true
        val u = updater()
        assertThat(u.run()).isEqualTo(UpdateOutcome.RETRY)
        assertThat(u.status.value).isInstanceOf(UpdateStatus.Deferred::class.java)
        assertThat(downloads).isEqualTo(0)
    }

    @Test
    fun `a lock that went up during the download still waits`() = runTest {
        downloaded = temp.newFile("a.apk")
        val u = updater()
        var asks = 0
        u.lockActive = { asks++ > 0 }
        assertThat(u.run()).isEqualTo(UpdateOutcome.RETRY)
        assertThat(installed).isEmpty()
    }

    @Test
    fun `failures are retried later`() = runTest {
        latest = { error("offline") }
        assertThat(updater().run()).isEqualTo(UpdateOutcome.RETRY)

        latest = { GitHubRelease("v1.2.0", assets = listOf(apk)) }
        downloaded = null
        val u = updater()
        assertThat(u.run()).isEqualTo(UpdateOutcome.RETRY)
        assertThat(u.status.value).isEqualTo(UpdateStatus.Failed("Download of v1.2.0 failed"))

        downloaded = temp.newFile("a.apk")
        installFails = true
        assertThat(u.run()).isEqualTo(UpdateOutcome.RETRY)
        assertThat(u.status.value).isEqualTo(UpdateStatus.Failed("Couldn't start the install"))
    }

    @Test
    fun `the system's install failure is shown`() {
        val u = updater()
        u.onInstallFailed("INSTALL_FAILED_UPDATE_INCOMPATIBLE")
        assertThat(u.status.value).isEqualTo(UpdateStatus.Failed("INSTALL_FAILED_UPDATE_INCOMPATIBLE"))
        u.onInstallFailed(" ")
        assertThat(u.status.value).isEqualTo(UpdateStatus.Failed("The install failed"))
    }
}
