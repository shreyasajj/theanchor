package com.anchor.integration

import android.accessibilityservice.AccessibilityService
import android.app.Application
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.Dispatcher
import android.app.AlarmManager
import android.app.usage.UsageStatsManager
import android.app.usage.UsageEvents
import android.content.Intent
import android.os.Looper
import android.view.MotionEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.test.core.app.ApplicationProvider
import com.anchor.data.db.DailyLog
import com.anchor.data.db.DailyLogDao
import com.anchor.data.settings.AnchorSettings
import com.anchor.data.settings.SettingsRepository
import com.anchor.data.usage.AppLimit
import com.anchor.data.usage.AppLimitDao
import com.anchor.data.usage.LimitOpen
import com.anchor.data.usage.LimitOpenDao
import com.anchor.di.ClockModule
import com.anchor.domain.BedroomDecision
import com.anchor.domain.GateBedroomQueries
import com.anchor.domain.LimitGate
import com.anchor.domain.BedroomGate
import com.anchor.domain.AnchorDate
import com.anchor.domain.LockKind
import com.anchor.domain.LockdownState
import com.anchor.domain.PauseLedger
import com.anchor.service.AnchorAccessibilityService
import com.anchor.testing.IntegrationTest
import com.anchor.ui.lock.BedroomBlockedActivity
import com.anchor.ui.lock.ConfirmLockActivity
import com.anchor.ui.lock.EveningLockActivity
import com.anchor.ui.lock.EveningSitLockActivity
import com.anchor.ui.lock.LimitBlockedActivity
import com.anchor.ui.lock.MorningLockActivity
import com.anchor.ui.lock.PauseActivity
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
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowWindowManagerImpl
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The accessibility service deciding on real window events: the gates,
 * limits, Room and settings as the app wires them, a clock the test moves,
 * and a local server standing in for Home Assistant.
 */
@HiltAndroidTest
@UninstallModules(ClockModule::class)
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
@Category(IntegrationTest::class)
class AccessibilityServiceIntegrationTest {

    @get:Rule val hilt = HiltAndroidRule(this)

    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var limits: AppLimitDao
    @Inject lateinit var opens: LimitOpenDao
    @Inject lateinit var logs: DailyLogDao
    @Inject lateinit var anchorDate: AnchorDate
    @Inject lateinit var bedroomGate: BedroomGate
    @Inject lateinit var limitGate: LimitGate

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private lateinit var controller: ServiceController<AnchorAccessibilityService>
    private val service get() = controller.get()

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        clock.at("2026-12-04T14:00")
        hilt.inject()
        LockdownState.end()
        PauseLedger.reset()
        controller = Robolectric.buildService(AnchorAccessibilityService::class.java).create()
        // Protected on AccessibilityService; the system calls it once bound.
        AccessibilityService::class.java.getDeclaredMethod("onServiceConnected")
            .apply { isAccessible = true }.invoke(service)
        started()
    }

    @After
    fun tearDown() {
        controller.destroy()
        // Cancelling is cooperative: a decision already past its last
        // suspension still starts its screen. Let it land here, not in the
        // next test, which shares Robolectric's record of started screens.
        quiet()
        LockdownState.end()
        PauseLedger.reset()
        server.shutdown()
    }

    private fun <T> io(block: suspend () -> T): T = runBlocking { withContext(Dispatchers.Default) { block() } }

    private fun configure(change: (AnchorSettings) -> AnchorSettings) = io { settings.update(change) }

    private fun limit(build: AppLimit.() -> AppLimit): AppLimit = io {
        limits.findById(limits.upsert(AppLimit(packages = setOf(YOUTUBE)).build()))!!
    }

    private fun open(pkg: String, type: Int = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
        @Suppress("DEPRECATION")
        service.onAccessibilityEvent(AccessibilityEvent.obtain(type).apply { packageName = pkg })
    }

    private fun started(): List<Intent> = generateSequence { shadowOf(app).nextStartedActivity }.toList()

    /**
     * The next screen the service starts, waiting for its work off the main
     * thread. As long as the screen tests wait: a test's first decision opens
     * the database and the settings, which on a shared CI runner has taken
     * most of ten seconds.
     */
    private fun nextScreen(timeoutMillis: Long = 30_000): Intent {
        val until = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            shadowOf(app).nextStartedActivity?.let { return it }
            Thread.sleep(10)
        }
        error("No screen was started")
    }

    /** Gives the service time to decide, then says what, if anything, it started. */
    private fun quiet(): List<Intent> {
        Thread.sleep(400)
        shadowOf(Looper.getMainLooper()).idle()
        return started()
    }

    // --- Afternoon: limits only ---

    @Test
    fun `only window changes with a package are looked at, and a free app opens`() {
        open(YOUTUBE, AccessibilityEvent.TYPE_VIEW_CLICKED)
        @Suppress("DEPRECATION")
        service.onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED))
        service.onAccessibilityEvent(null)
        open(YOUTUBE)
        open("com.android.dialer")
        open("com.anchor")
        assertThat(quiet()).isEmpty()
        service.onInterrupt()
    }

    @Test
    fun `a limit with a pause asks first, once, and counts the open as an open`() {
        val limit = limit { copy(dailyOpens = 3, preOpenDelaySeconds = 5) }
        open(YOUTUBE)
        val pause = nextScreen()
        assertThat(pause.component?.className).isEqualTo(PauseActivity::class.java.name)
        assertThat(pause.getIntExtra(PauseActivity.EXTRA_SECONDS, -1)).isEqualTo(5)
        assertThat(pause.getStringExtra(PauseActivity.EXTRA_SUBJECT)).isEqualTo(limit.subject)

        // The same app again straight away is the same launch, not a new one.
        open(YOUTUBE)
        assertThat(quiet()).isEmpty()

        // Sat through: the app is let in.
        PauseLedger.complete(limit.subject, System.currentTimeMillis())
        open(YOUTUBE)
        assertThat(quiet()).isEmpty()

        // Walked away from instead: asked again at once, debounce or not.
        PauseLedger.reset()
        PauseLedger.abandon(limit.subject)
        open(YOUTUBE)
        assertThat(nextScreen().component?.className).isEqualTo(PauseActivity::class.java.name)
    }

    @Test
    fun `a spent limit blocks, and a just-locked app is let go`() {
        val limit = limit { copy(dailyOpens = 1) }
        io { opens.insert(LimitOpen(subject = limit.subject, packageName = YOUTUBE, atMillis = anchorDate.nowMillis())) }
        open(YOUTUBE)
        assertThat(nextScreen().component?.className).isEqualTo(LimitBlockedActivity::class.java.name)

        PauseLedger.ignoreAfterEarlyLock(limit.subject, System.currentTimeMillis())
        clock.plusSeconds(10)
        open(YOUTUBE)
        assertThat(quiet()).isEmpty()
    }

    @Test
    fun `a session limit shows the lock button, and a tap asks to lock`() {
        val limit = limit { copy(sessionMinutes = 30) }
        // Every open of a limited app is asked, even with no seconds to wait.
        open(YOUTUBE)
        assertThat(nextScreen().component?.className).isEqualTo(PauseActivity::class.java.name)

        PauseLedger.complete(limit.subject, System.currentTimeMillis())
        open(YOUTUBE)
        assertThat(quiet()).isEmpty()
        val windows = Shadow.extract<ShadowWindowManagerImpl>(service.getSystemService(WindowManager::class.java))
        val bubble = windows.views.single()
        bubble.dispatchTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 5f, 5f, 0))
        bubble.dispatchTouchEvent(MotionEvent.obtain(0, 10, MotionEvent.ACTION_UP, 5f, 5f, 0))
        assertThat(nextScreen().component?.className).isEqualTo(ConfirmLockActivity::class.java.name)
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(windows.views).isEmpty()

        // Turned off in Settings, it stays away.
        configure { it.copy(showRelockBubble = false) }
        open(YOUTUBE)
        assertThat(quiet()).isEmpty()
        assertThat(windows.views).isEmpty()
    }

    // --- Morning and evening ---

    @Test
    fun `in the morning window the lock is raised, and any app brings it back`() {
        clock.at("2026-12-04T07:00")
        configure { it.copy(enforceWithoutHomeAssistant = true) }
        open(YOUTUBE)
        assertThat(nextScreen().component?.className).isEqualTo(MorningLockActivity::class.java.name)
        assertThat(LockdownState.kind).isEqualTo(LockKind.MORNING)

        open("com.whatsapp")
        assertThat(nextScreen().component?.className).isEqualTo(MorningLockActivity::class.java.name)
        // The dialer is never blocked.
        open("com.android.dialer")
        assertThat(quiet()).isEmpty()
    }

    @Test
    fun `an answered morning is left alone`() {
        clock.at("2026-12-04T07:00")
        configure { it.copy(enforceWithoutHomeAssistant = true) }
        io { logs.upsert(DailyLog(date = anchorDate.today(), morningCompletedAt = 1)) }
        open(YOUTUBE)
        assertThat(quiet()).isEmpty()
    }

    @Test
    fun `in the evening a blocked app asks the questions`() {
        clock.at("2026-12-04T21:00")
        configure { it.copy(blockedPackages = setOf(YOUTUBE), enforceWithoutHomeAssistant = true) }
        open(YOUTUBE)
        val lock = nextScreen()
        assertThat(lock.component?.className).isEqualTo(EveningLockActivity::class.java.name)
        assertThat(lock.getStringExtra(AnchorAccessibilityService.EXTRA_BLOCKED_PACKAGE)).isEqualTo(YOUTUBE)
    }

    @Test
    fun `in the evening, with nowhere known to be, a blocked app only waits`() {
        clock.at("2026-12-04T21:00")
        configure { it.copy(blockedPackages = setOf(YOUTUBE)) }
        open(YOUTUBE)
        val pause = nextScreen()
        assertThat(pause.component?.className).isEqualTo(PauseActivity::class.java.name)
        assertThat(pause.getIntExtra(PauseActivity.EXTRA_SECONDS, -1)).isEqualTo(5)
    }

    @Test
    fun `in the evening, away from home, coming back inside a session is not made to wait again`() {
        clock.at("2026-12-04T21:00")
        configure { it.copy(blockedPackages = setOf(YOUTUBE)) }
        val limit = limit { copy(sessionMinutes = 30) }
        io { opens.insert(LimitOpen(subject = limit.subject, packageName = YOUTUBE, atMillis = clock.millis() - 60_000)) }
        open(YOUTUBE)
        assertThat(quiet()).isEmpty()

        // A fresh open still waits once, the limit's pause and the evening's together.
        io { opens.prune(Long.MAX_VALUE) }
        PauseLedger.reset()
        clock.plusSeconds(3_600)
        // Each event is decided on its own coroutine: let the hop home land first.
        open("com.android.launcher")
        quiet()
        open(YOUTUBE)
        val pause = nextScreen()
        assertThat(pause.component?.className).isEqualTo(PauseActivity::class.java.name)
        assertThat(pause.getIntExtra(PauseActivity.EXTRA_SECONDS, -1)).isEqualTo(5)
    }

    @Test
    fun `just home in the evening, a blocked app only waits until the grace is over`() {
        clock.at("2026-12-04T21:00")
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                MockResponse().setBody("""{"entity_id":"device_tracker.phone","state":"home","attributes":{}}""")
        }
        configure {
            it.copy(
                blockedPackages = setOf(YOUTUBE),
                eveningPromptOnItsOwn = true,
                haBaseUrl = server.url("/").toString(),
                haToken = "token",
                haDeviceTrackerEntityId = "device_tracker.phone",
            )
        }
        val arrived = clock.millis()
        open(YOUTUBE)
        val wait = nextScreen()
        assertThat(wait.component?.className).isEqualTo(PauseActivity::class.java.name)
        assertThat(wait.getIntExtra(PauseActivity.EXTRA_SECONDS, -1)).isEqualTo(5)
        // The questions are asked when the grace ends, phone touched or not.
        assertThat(app.getSystemService(AlarmManager::class.java).nextAlarmClock?.triggerTime)
            .isEqualTo(arrived + 10 * 60_000L)

        clock.plusSeconds(10 * 60)
        PauseLedger.reset()
        open("com.android.launcher")
        quiet()
        open(YOUTUBE)
        assertThat(nextScreen().component?.className).isEqualTo(EveningLockActivity::class.java.name)
    }

    @Test
    fun `the evening sit is raised when it is still owed`() {
        clock.at("2026-12-04T21:00")
        configure { it.copy(eveningSitRequired = true, enforceWithoutHomeAssistant = true) }
        open("com.other")
        assertThat(nextScreen().component?.className).isEqualTo(EveningSitLockActivity::class.java.name)
        assertThat(LockdownState.kind).isEqualTo(LockKind.EVENING_SIT)
    }

    @Test
    fun `the evening questions can come on their own, unasked`() {
        clock.at("2026-12-04T21:00")
        configure { it.copy(eveningPromptOnItsOwn = true, enforceWithoutHomeAssistant = true) }
        open("com.other")
        val asked = nextScreen()
        assertThat(asked.component?.className).isEqualTo(EveningLockActivity::class.java.name)
        assertThat(asked.getStringExtra(AnchorAccessibilityService.EXTRA_BLOCKED_PACKAGE)).isNull()
    }

    @Test
    fun `in the bedroom a blocked app is walled off, as Home Assistant says`() {
        clock.at("2026-12-04T23:00")
        server.enqueue(
            MockResponse().setBody(
                """{"entity_id":"device_tracker.phone","state":"home","attributes":{"friendly_name":"Bedroom"}}"""
            )
        )
        configure {
            it.copy(
                blockedPackages = setOf(YOUTUBE),
                bedroomBlockEnabled = true,
                bedroomRooms = listOf("Bedroom"),
                haBaseUrl = server.url("/").toString(),
                haToken = "token",
                haDeviceTrackerEntityId = "device_tracker.phone",
            )
        }
        open(YOUTUBE)
        assertThat(nextScreen().component?.className).isEqualTo(BedroomBlockedActivity::class.java.name)
        assertThat(server.takeRequest().path).isEqualTo("/api/states/device_tracker.phone")
    }

    @Test
    fun `the screen going off steps out of the app, and the service tidies up`() {
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        shadowOf(Looper.getMainLooper()).idle()
        controller.destroy()
        controller = Robolectric.buildService(AnchorAccessibilityService::class.java).create()
    }

    @Test
    fun `a session that runs out with the app in front ends it`() {
        val limit = limit { copy(sessionMinutes = 1) }
        val now = clock.millis()
        io { opens.insert(LimitOpen(subject = limit.subject, packageName = YOUTUBE, atMillis = now - 59_000)) }
        shadowOf(app.getSystemService(UsageStatsManager::class.java))
            .addEvent(YOUTUBE, now - 59_000, UsageEvents.Event.ACTIVITY_RESUMED)
        PauseLedger.complete(limit.subject, System.currentTimeMillis())
        open(YOUTUBE)
        quiet()
        clock.plusSeconds(2)
        assertThat(nextScreen().component?.className).isEqualTo(PauseActivity::class.java.name)
    }

    @Test
    fun `coming back inside a session goes straight in, with the lock button`() {
        val limit = limit { copy(sessionMinutes = 30) }
        io { opens.insert(LimitOpen(subject = limit.subject, packageName = YOUTUBE, atMillis = clock.millis() - 60_000)) }
        open(YOUTUBE)
        quiet()
        val windows = Shadow.extract<ShadowWindowManagerImpl>(service.getSystemService(WindowManager::class.java))
        assertThat(windows.views).hasSize(1)
    }

    @Test
    fun `the bedroom watch asks the gates the service holds`() {
        configure { it.copy(blockedPackages = setOf(YOUTUBE), bedroomBlockEnabled = true, bedroomRooms = listOf("Bedroom")) }
        val queries = GateBedroomQueries(bedroomGate, limitGate)
        assertThat(io { queries.watches(YOUTUBE) }).isTrue()
        assertThat(io { queries.isInForeground(YOUTUBE) }).isFalse()
        assertThat(io { queries.decide(YOUTUBE) }).isNotInstanceOf(BedroomDecision.Block::class.java)
    }

    @Module
    @InstallIn(SingletonComponent::class)
    object TestClockModule {
        @Provides
        @Singleton
        fun clock(): Clock = clock
    }

    companion object {
        const val YOUTUBE = "com.google.android.youtube"
        val clock = MovableClock()
        lateinit var server: MockWebServer
    }
}
