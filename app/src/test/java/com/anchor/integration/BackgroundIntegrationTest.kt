package com.anchor.integration

import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Looper
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.anchor.data.settings.AnchorSettings
import com.anchor.data.settings.SettingsRepository
import com.anchor.data.update.AppUpdater
import com.anchor.data.update.PackageInstallerApkInstaller
import com.anchor.data.update.UpdateStatus
import com.anchor.di.ClockModule
import com.anchor.domain.LockKind
import com.anchor.domain.LockdownState
import com.anchor.service.AnchorForegroundService
import com.anchor.service.BootReceiver
import com.anchor.service.InstallResultReceiver
import com.anchor.service.MorningAlarmReceiver
import com.anchor.testing.IntegrationTest
import com.anchor.ui.lock.EveningLockActivity
import com.google.common.truth.Truth.assertThat
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.UninstallModules
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What runs with no screen of ours up: the status service, the alarms, boot,
 * and the system installer's answer, each as Android delivers it.
 */
@HiltAndroidTest
@UninstallModules(ClockModule::class)
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
@Category(IntegrationTest::class)
class BackgroundIntegrationTest {

    @get:Rule val hilt = HiltAndroidRule(this)

    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var updater: AppUpdater
    @Inject lateinit var installer: PackageInstallerApkInstaller

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val notifications get() = shadowOf(app.getSystemService(NotificationManager::class.java))

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        clock.at("2026-12-04T14:00")
        hilt.inject()
        LockdownState.end()
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
    }

    @After
    fun tearDown() {
        LockdownState.end()
        server.shutdown()
    }

    private fun configure(change: (AnchorSettings) -> AnchorSettings) =
        runBlocking { withContext(Dispatchers.Default) { settings.update(change) } }

    private fun waitFor(what: String, done: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return
            Thread.sleep(10)
        }
        error("Never happened: $what")
    }

    private fun statusText(): String? =
        notifications.allNotifications.lastOrNull()?.extras?.getCharSequence("android.text")?.toString()

    // --- The status notification ---

    @Test
    fun `the status notification says when Home Assistant has switched blocking off`() {
        server.enqueue(MockResponse().setBody("""{"entity_id":"input_boolean.anchor_override","state":"on","attributes":{}}"""))
        configure {
            it.copy(
                killSwitchEnabled = true,
                killSwitchEntityId = "input_boolean.anchor_override",
                haBaseUrl = server.url("/").toString(),
                haToken = "token",
            )
        }
        val controller = Robolectric.buildService(AnchorForegroundService::class.java).create()
        assertThat(shadowOf(controller.get()).lastForegroundNotification).isNotNull()
        controller.startCommand(0, 1)
        assertThat(controller.get().onBind(Intent())).isNull()
        waitFor("the override to show") { statusText() == "Override active: blocking is disabled" }

        // Screen off: nothing is asked until it comes back on.
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(300)
        assertThat(server.requestCount).isEqualTo(1)
        server.enqueue(MockResponse().setResponseCode(500))
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
        waitFor("an unreachable Home Assistant to show") {
            statusText() == "Protocol active (Home Assistant unreachable)"
        }
        controller.destroy()
    }

    @Test
    fun `the service starts asleep, and is started and stopped by name`() {
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(false)
        val controller = Robolectric.buildService(AnchorForegroundService::class.java).create()
        controller.destroy()

        AnchorForegroundService.start(app)
        assertThat(shadowOf(app).nextStartedService.component?.className).isEqualTo(AnchorForegroundService::class.java.name)
        AnchorForegroundService.stop(app)
        assertThat(shadowOf(app).nextStoppedService.component?.className).isEqualTo(AnchorForegroundService::class.java.name)
    }

    // --- Alarms and boot ---

    private fun alarm(kind: String) = app.sendBroadcast(
        Intent(app, MorningAlarmReceiver::class.java).putExtra(MorningAlarmReceiver.EXTRA_KIND, kind)
    )

    @Test
    fun `the morning alarm raises the lock in its window`() {
        clock.at("2026-12-04T07:00")
        configure { it.copy(enforceWithoutHomeAssistant = true) }
        app.sendBroadcast(Intent(app, MorningAlarmReceiver::class.java))
        waitFor("the morning lock") { LockdownState.kind == LockKind.MORNING }

        // Already up, a second alarm leaves it be.
        alarm(MorningAlarmReceiver.KIND_EVENING)
        Thread.sleep(300)
        assertThat(LockdownState.kind).isEqualTo(LockKind.MORNING)
    }

    @Test
    fun `the evening alarm raises the sit, or asks the questions`() {
        clock.at("2026-12-04T21:00")
        configure { it.copy(eveningSitRequired = true, enforceWithoutHomeAssistant = true) }
        alarm(MorningAlarmReceiver.KIND_EVENING)
        waitFor("the evening sit") { LockdownState.kind == LockKind.EVENING_SIT }

        LockdownState.end()
        configure { it.copy(eveningSitRequired = false, eveningPromptOnItsOwn = true) }
        alarm(MorningAlarmReceiver.KIND_EVENING)
        waitFor("the evening questions") {
            shadowOf(app).peekNextStartedActivity()?.component?.className == EveningLockActivity::class.java.name
        }

        // Outside the window an alarm does nothing but re-arm.
        clock.at("2026-12-04T14:00")
        shadowOf(app).clearNextStartedActivities()
        alarm(MorningAlarmReceiver.KIND_EVENING)
        alarm(MorningAlarmReceiver.KIND_MORNING)
        Thread.sleep(300)
        assertThat(shadowOf(app).nextStartedActivity).isNull()
        assertThat(LockdownState.active).isFalse()
    }

    @Test
    fun `boot and an update re-arm the alarms and start the service`() {
        app.sendBroadcast(Intent(app, BootReceiver::class.java).setAction(Intent.ACTION_MY_PACKAGE_REPLACED))
        waitFor("the service to start") { shadowOf(app).peekNextStartedService() != null }

        // Anything else sent its way is ignored.
        shadowOf(app).clearStartedServices()
        app.sendBroadcast(Intent(app, BootReceiver::class.java).setAction(Intent.ACTION_TIME_CHANGED))
        Thread.sleep(300)
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(shadowOf(app).peekNextStartedService()).isNull()
    }

    // --- Installing an update ---

    private fun installResult(status: Int, extras: Intent.() -> Unit = {}) {
        app.sendBroadcast(
            Intent(app, InstallResultReceiver::class.java).putExtra(PackageInstaller.EXTRA_STATUS, status).apply(extras)
        )
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `the first update asks once, by notification, and a failure is reported`() {
        installResult(PackageInstaller.STATUS_SUCCESS)
        assertThat(notifications.allNotifications).isEmpty()

        // Without the system's confirm intent there is nothing to offer.
        installResult(PackageInstaller.STATUS_PENDING_USER_ACTION)
        assertThat(notifications.allNotifications).isEmpty()

        installResult(PackageInstaller.STATUS_PENDING_USER_ACTION) {
            putExtra(Intent.EXTRA_INTENT, Intent("android.content.pm.action.CONFIRM_INSTALL"))
        }
        val ask = notifications.getNotification(InstallResultReceiver.NOTIFICATION_ID)
        assertThat(ask.extras.getCharSequence("android.title")).isEqualTo("Update ready")

        installResult(PackageInstaller.STATUS_FAILURE_CONFLICT) {
            putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, "INSTALL_FAILED_UPDATE_INCOMPATIBLE")
        }
        assertThat(updater.status.value).isEqualTo(UpdateStatus.Failed("INSTALL_FAILED_UPDATE_INCOMPATIBLE"))
        installResult(PackageInstaller.STATUS_FAILURE)
        assertThat(updater.status.value).isEqualTo(UpdateStatus.Failed("The install failed"))
    }

    @Test
    fun `a downloaded update is written into an install session for this app`() {
        val apk = File(app.cacheDir, "anchor.apk").apply { writeBytes(ByteArray(4_096) { it.toByte() }) }
        installer.install(apk)
        val sessions = app.packageManager.packageInstaller.allSessions
        val session = sessions.single()
        assertThat(session.appPackageName).isEqualTo(app.packageName)
    }

    @Module
    @InstallIn(SingletonComponent::class)
    object TestClockModule {
        @Provides
        @Singleton
        fun clock(): Clock = clock
    }

    companion object {
        val clock = MovableClock()
        lateinit var server: MockWebServer
    }
}
