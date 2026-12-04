package com.anchor.integration

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import com.anchor.data.settings.SettingsRepository
import com.anchor.data.update.ApkInstaller
import com.anchor.data.update.AppUpdater
import com.anchor.data.update.InstalledBuild
import com.anchor.data.update.UpdateChecker
import com.anchor.data.update.UpdateStatus
import com.anchor.di.UpdateModule
import com.anchor.domain.LockKind
import com.anchor.domain.LockdownState
import com.anchor.service.UpdateWorker
import com.anchor.testing.IntegrationTest
import com.google.common.truth.Truth.assertThat
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.UninstallModules
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * The whole update path as the app wires it: the worker, through Hilt, to
 * the real checker, downloader and settings, against a local server playing
 * GitHub. Only the system installer is replaced, by a recorder.
 */
@HiltAndroidTest
@UninstallModules(UpdateModule::class)
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
@Category(IntegrationTest::class)
class SelfUpdateIntegrationTest {

    @get:Rule val hilt = HiltAndroidRule(this)

    @Inject lateinit var updater: AppUpdater
    @Inject lateinit var settings: SettingsRepository

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val apkBytes = "pretend this is a signed release".repeat(1_000).toByteArray()

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        hilt.inject()
        LockdownState.end()
        installed.clear()
    }

    @After
    fun tearDown() {
        LockdownState.end()
        server.shutdown()
    }

    private fun publish(tag: String, digest: String = sha256(apkBytes)) {
        server.enqueue(
            MockResponse().setBody(
                """{"tag_name":"$tag","assets":[
                  {"name":"anchor-${tag.drop(1)}-debug.apk","browser_download_url":"${server.url("/debug.apk")}"},
                  {"name":"anchor-${tag.drop(1)}.apk","browser_download_url":"${server.url("/release.apk")}",
                   "digest":"sha256:$digest"}]}"""
            )
        )
        server.enqueue(MockResponse().setBody(okio.Buffer().write(apkBytes)))
    }

    private fun runWorker(manual: Boolean = false): ListenableWorker.Result = runBlocking {
        TestListenableWorkerBuilder<UpdateWorker>(context)
            .setInputData(workDataOf(UpdateWorker.KEY_MANUAL to manual))
            .build()
            .doWork()
    }

    @Test
    fun `a newer release is fetched from GitHub, verified and handed to the installer`() {
        publish("v1.2.0")
        assertThat(runWorker()).isEqualTo(ListenableWorker.Result.success())

        assertThat(installed.single().readBytes()).isEqualTo(apkBytes)
        assertThat(installed.single().name).isEqualTo("anchor-1.2.0.apk")
        assertThat(updater.status.value).isEqualTo(UpdateStatus.Installing("v1.2.0"))
        assertThat(server.takeRequest().path).isEqualTo("/repos/latest")
        assertThat(server.takeRequest().path).isEqualTo("/release.apk")
    }

    @Test
    fun `a corrupted download is never installed, and the check is retried`() {
        publish("v1.2.0", digest = "0".repeat(64))
        assertThat(runWorker()).isEqualTo(ListenableWorker.Result.retry())
        assertThat(installed).isEmpty()
    }

    @Test
    fun `nothing installs during a lockdown`() {
        LockdownState.begin(LockKind.MORNING)
        publish("v1.2.0")
        assertThat(runWorker()).isEqualTo(ListenableWorker.Result.retry())
        assertThat(installed).isEmpty()
        assertThat(updater.status.value).isInstanceOf(UpdateStatus.Deferred::class.java)
    }

    @Test
    fun `turned off in Settings, the schedule leaves GitHub alone, but Check now still works`() {
        runBlocking { settings.update { it.copy(autoUpdate = false) } }
        assertThat(runWorker()).isEqualTo(ListenableWorker.Result.success())
        assertThat(server.requestCount).isEqualTo(0)

        publish("v1.2.0")
        assertThat(runWorker(manual = true)).isEqualTo(ListenableWorker.Result.success())
        assertThat(installed).hasSize(1)
    }

    @Test
    fun `an unreachable GitHub is retried on schedule but reported once on a tap`() {
        server.enqueue(MockResponse().setResponseCode(503))
        assertThat(runWorker()).isEqualTo(ListenableWorker.Result.retry())
        server.enqueue(MockResponse().setResponseCode(503))
        assertThat(runWorker(manual = true)).isEqualTo(ListenableWorker.Result.success())
        assertThat(updater.status.value).isEqualTo(UpdateStatus.Failed("Couldn't reach GitHub"))
    }

    @Test
    fun `the latest release already installed changes nothing`() {
        server.enqueue(MockResponse().setBody("""{"tag_name":"v1.0.0","assets":[]}"""))
        assertThat(runWorker()).isEqualTo(ListenableWorker.Result.success())
        assertThat(updater.status.value).isEqualTo(UpdateStatus.UpToDate("v1.0.0"))
        assertThat(installed).isEmpty()
    }

    @Module
    @InstallIn(SingletonComponent::class)
    object FakeUpdateModule {
        @Provides
        @Named(UpdateChecker.RELEASES_URL)
        fun url(): String = server.url("/repos/latest").toString()

        @Provides
        @Singleton
        fun installer(): ApkInstaller = ApkInstaller { installed += it }

        @Provides
        fun build(): InstalledBuild = object : InstalledBuild {
            override val versionCode = 1_000_000L
            override val versionName = "1.0.0"
            override val isDebuggable = false
            override val downloadDir: File
                get() = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "updates")
        }
    }

    companion object {
        // Static: the Hilt module above reads them, and outlives each test instance.
        lateinit var server: MockWebServer
        val installed = mutableListOf<File>()

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
