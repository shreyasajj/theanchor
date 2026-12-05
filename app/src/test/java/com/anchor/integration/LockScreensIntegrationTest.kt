package com.anchor.integration

import android.app.Application
import com.anchor.data.settings.AnchorSettings
import com.anchor.domain.AnchorDate
import androidx.compose.ui.test.onNodeWithContentDescription
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.Dispatcher
import com.anchor.ui.lock.AWAY_CHECK_MILLIS
import com.anchor.ui.lock.EveningLockActivity
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasSetTextAction
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.anchor.data.settings.EnforcementMode
import com.anchor.data.settings.SettingsRepository
import com.anchor.data.usage.AppLimit
import com.anchor.data.usage.AppLimitDao
import com.anchor.data.usage.LimitOpenDao
import com.anchor.data.usage.MeditationSessionDao
import com.anchor.domain.LimitReason
import com.anchor.domain.LockKind
import com.anchor.domain.LockdownEnforcer
import com.anchor.domain.LockdownState
import com.anchor.domain.PauseLedger
import com.anchor.testing.IntegrationTest
import com.anchor.ui.lock.BedroomBlockedActivity
import com.anchor.ui.lock.ConfirmLockActivity
import com.anchor.ui.lock.EveningSitLockActivity
import com.anchor.ui.lock.LimitBlockedActivity
import com.anchor.ui.lock.MeditationActivity
import com.anchor.ui.lock.PauseActivity
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import javax.inject.Inject

/**
 * The screens that stand between the user and an app, each launched as the
 * accessibility service launches it, against the real gate, Room and settings.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
@Category(IntegrationTest::class)
class LockScreensIntegrationTest {

    private val hilt = HiltAndroidRule(this)
    private val compose = createEmptyComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(hilt).around(compose)
    private val settle = Settle(compose)

    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var limits: AppLimitDao
    @Inject lateinit var opens: LimitOpenDao
    @Inject lateinit var sessions: MeditationSessionDao
    @Inject lateinit var enforcer: LockdownEnforcer
    @Inject lateinit var anchorDate: AnchorDate

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        hilt.inject()
        LockdownState.end()
        PauseLedger.reset()
        installApp(YOUTUBE, "YouTube")
        compose.mainClock.autoAdvance = false
    }

    @After
    fun tearDown() {
        LockdownState.end()
        PauseLedger.reset()
    }

    private fun installApp(pkg: String, label: String) {
        shadowOf(app.packageManager).installPackage(
            PackageInfo().apply {
                packageName = pkg
                applicationInfo = ApplicationInfo().apply { packageName = pkg; nonLocalizedLabel = label }
            }
        )
    }

    private fun limit(vararg pkgs: String = arrayOf(YOUTUBE), build: AppLimit.() -> AppLimit = { this }): AppLimit =
        settle.read {
            val id = limits.upsert(AppLimit(packages = pkgs.toSet()).build())
            limits.findById(id)!!
        }

    private fun started(): List<Intent> = generateSequence { shadowOf(app).nextStartedActivity }.toList()

    private fun click(text: String) = compose.onNodeWithText(text).performClick()

    // --- The pause ---

    @Test
    fun `the pause counts down, then lets the app through as an open`() {
        val limit = limit { copy(preOpenDelaySeconds = 3, dailyOpens = 5) }
        val scenario = ActivityScenario.launch<PauseActivity>(
            PauseActivity.intent(app, 3, YOUTUBE, limit.subject, countsAsOpen = true)
        )
        settle.on("Opening YouTube")
        settle.on("3")
        settle.on("5 of 5 opens left today")
        assertThat(settle.read { settings.current().pausesOwed }).contains(limit.subject)

        settle.advance(3_200)
        settle.on("Go")
        click("Continue")
        settle.finishing(scenario)
        settle.until { settle.read { opens.since(limit.subject, 0) }.takeIf { it.isNotEmpty() } }
        settle.untilTrue { settle.read { settings.current().pausesOwed }.isEmpty() }
        assertThat(PauseLedger.hasUnfinishedPause(limit.subject)).isFalse()
    }

    @Test
    fun `a pause of no seconds only asks, and closing it goes home`() {
        val scenario = ActivityScenario.launch<PauseActivity>(PauseActivity.intent(app, 0, "com.unknown"))
        settle.on("Open it?")
        settle.on("Is this what you want to do right now?")
        click("Close the app")
        settle.finishing(scenario)
        assertThat(started().any { it.hasCategory(Intent.CATEGORY_HOME) }).isTrue()
        assertThat(PauseLedger.consumeAbandonment("com.unknown")).isTrue()
    }

    @Test
    fun `walking away from the pause starts it over, a rotation does not`() {
        val scenario = ActivityScenario.launch<PauseActivity>(PauseActivity.intent(app, 5, YOUTUBE))
        settle.on("5")
        settle.advance(3_000)
        settle.on("2")

        scenario.moveToState(Lifecycle.State.CREATED)
        assertThat(PauseLedger.consumeAbandonment(YOUTUBE)).isTrue()
        scenario.moveToState(Lifecycle.State.RESUMED)
        settle.on("5")

        settle.advance(2_000)
        scenario.recreate()
        settle.on("3")
    }

    @Test
    fun `a new launch replaces the pause and its countdown`() {
        val scenario = ActivityScenario.launch<PauseActivity>(PauseActivity.intent(app, 5, YOUTUBE))
        settle.advance(4_000)
        settle.on("1")
        scenario.onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, PauseActivity.intent(app, 5, YOUTUBE)) }
        settle.on("5")
    }

    @Test
    fun `back closes the pause, and breathing instead hands over to a sit`() {
        var scenario = ActivityScenario.launch<PauseActivity>(PauseActivity.intent(app, 5, YOUTUBE))
        settle.on("Close YouTube")
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        settle.finishing(scenario)
        started()

        scenario = ActivityScenario.launch(PauseActivity.intent(app, 5, YOUTUBE, countsAsOpen = true))
        click("Breathe for a minute instead")
        settle.finishing(scenario)
        val sit = started().single { it.component?.className == MeditationActivity::class.java.name }
        assertThat(sit.getStringExtra(MeditationActivity.EXTRA_BLOCKED_PACKAGE)).isEqualTo(YOUTUBE)
        assertThat(sit.getBooleanExtra(PauseActivity.EXTRA_COUNTS_AS_OPEN, false)).isTrue()
        // The sit must last as long as the wait it replaces.
        assertThat(sit.getIntExtra(MeditationActivity.EXTRA_PAUSE_SECONDS, -1)).isEqualTo(5)
    }

    @Test
    fun `breathing shorter than the pause does not open the app`() {
        val limit = limit { copy(preOpenDelaySeconds = 90) }
        PauseLedger.begin(limit.subject)
        val scenario = ActivityScenario.launch<MeditationActivity>(
            MeditationActivity.intent(app, YOUTUBE, limit.subject, countsAsOpen = true, pauseSeconds = 90)
        )
        settle.on("Breathe at least 1:30 to open YouTube after.")
        // The shortest sit that covers the pause is picked for you.
        click("Begin")
        settle.advance(30_000)
        click("That's enough")
        settle.on("The pause was 1:30. Breathe at least that long to open YouTube.")
        assertThat(compose.onAllNodes(hasText("Open YouTube anyway")).fetchSemanticsNodes()).isEmpty()

        // Again, and long enough this time.
        click("Breathe again")
        settle.on("Begin")
        click("Begin")
        settle.advance(95_000)
        click("That's enough")
        settle.on("Open YouTube anyway")
        click("Open YouTube anyway")
        settle.finishing(scenario)
        assertThat(PauseLedger.isSatisfied(limit.subject, System.currentTimeMillis())).isTrue()
    }

    @Test
    fun `the pause shows the streak as a plant, and can leave breathing out`() {
        val today = anchorDate.usageDay(AnchorSettings().dayResetMinute)
        settle.read {
            settings.update {
                it.copy(
                    enforcementMode = EnforcementMode.STREAK,
                    streakStartDay = java.time.LocalDate.parse(today).minusDays(4).toString(),
                    showBreatheInstead = false,
                )
            }
        }
        val scenario = ActivityScenario.launch<PauseActivity>(PauseActivity.intent(app, 5, YOUTUBE))
        settle.on("5-day streak")
        compose.onNodeWithContentDescription("Your streak's plant, a young plant with 5 leaves").assertExists()
        assertThat(compose.onAllNodes(hasText("Breathe for a minute instead")).fetchSemanticsNodes()).isEmpty()
        scenario.close()
    }

    // --- Breathing instead ---

    @Test
    fun `a sit instead of an app is recorded, and the app may still be opened`() {
        val limit = limit { copy(dailyOpens = 3) }
        PauseLedger.begin(limit.subject)
        val scenario = ActivityScenario.launch<MeditationActivity>(
            MeditationActivity.intent(app, YOUTUBE, limit.subject, countsAsOpen = true)
        )
        settle.on("Sit for a minute rather than opening YouTube.")
        click("Begin")
        settle.advance(60_500)
        settle.on("Open YouTube anyway")
        assertThat(settle.read { sessions.secondsSince(0) }).isEqualTo(60)

        click("Open YouTube anyway")
        settle.finishing(scenario)
        settle.until { settle.read { opens.since(limit.subject, 0) }.takeIf { it.isNotEmpty() } }
    }

    @Test
    fun `stopping a sit early keeps a long enough one, and back leaves`() {
        val scenario = ActivityScenario.launch<MeditationActivity>(MeditationActivity.intent(app))
        settle.on("Sit for a minute.")
        click("Begin")
        settle.advance(25_000)
        // Back mid-sit stops it, counting what was sat.
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        settle.on("Back to your day.")
        assertThat(settle.until { settle.read { sessions.secondsSince(0) }.takeIf { it > 0 } }).isIn(24..26)
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        settle.finishing(scenario)
        assertThat(started().any { it.hasCategory(Intent.CATEGORY_HOME) }).isTrue()
    }

    @Test
    fun `a short sit is not recorded, and not now leaves at once`() {
        var scenario = ActivityScenario.launch<MeditationActivity>(MeditationActivity.intent(app, YOUTUBE))
        click("Begin")
        settle.advance(5_000)
        click("That's enough")
        settle.on("I'm good")
        click("I'm good")
        settle.finishing(scenario)
        assertThat(settle.read { sessions.countSince(0) }).isEqualTo(0)

        scenario = ActivityScenario.launch(MeditationActivity.intent(app, YOUTUBE))
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        settle.finishing(scenario)

        scenario = ActivityScenario.launch(MeditationActivity.intent(app, YOUTUBE))
        click("Not now")
        settle.finishing(scenario)

        // Walking away mid-sit leaves the pause owed.
        scenario = ActivityScenario.launch(MeditationActivity.intent(app, YOUTUBE))
        scenario.moveToState(Lifecycle.State.CREATED)
        assertThat(PauseLedger.consumeAbandonment(YOUTUBE)).isTrue()
    }

    // --- A spent limit ---

    @Test
    fun `a spent limit says so and sends the user home or to breathe`() {
        limit { copy(name = "Video", dailyOpens = 1) }
        var scenario = ActivityScenario.launch<LimitBlockedActivity>(
            LimitBlockedActivity.intent(app, LimitReason.DAILY_OPENS, System.currentTimeMillis() + 3_600_000, YOUTUBE)
        )
        settle.on("Limit reached: Video")
        compose.onAllNodes(hasText("Open anyway", substring = true)).fetchSemanticsNodes().let { assertThat(it).isEmpty() }
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        click("Back to home")
        settle.finishing(scenario)
        assertThat(started().any { it.hasCategory(Intent.CATEGORY_HOME) }).isTrue()

        scenario = ActivityScenario.launch(LimitBlockedActivity.intent(app, LimitReason.COOLDOWN, 0))
        settle.on("Limit reached")
        click("Breathe for a minute")
        settle.finishing(scenario)
        assertThat(started().single().component?.className).isEqualTo(MeditationActivity::class.java.name)
    }

    @Test
    fun `in streak mode the limit can be walked through, at the cost of the streak`() {
        val limit = limit { copy(dailyOpens = 1) }
        settle.read { settings.update { it.copy(enforcementMode = EnforcementMode.STREAK) } }
        val scenario = ActivityScenario.launch<LimitBlockedActivity>(
            LimitBlockedActivity.intent(app, LimitReason.DAILY_OPENS, 0, YOUTUBE)
        )
        settle.on("Open anyway")
        click(compose.onAllNodes(hasText("Open anyway", substring = true)).fetchSemanticsNodes()
            .first().config[androidx.compose.ui.semantics.SemanticsProperties.Text].first().text)
        settle.finishing(scenario)
        assertThat(settle.read { settings.current().limitBypasses }.single()).startsWith(limit.subject)
    }

    // --- The evening sit ---

    @Test
    fun `the evening sit lock ends once enough has been sat`() {
        settle.read { settings.update { it.copy(eveningSitRequired = true, eveningSitMinutes = 1) } }
        enforcer.begin(LockKind.EVENING_SIT)
        val scenario = ActivityScenario.launch(EveningSitLockActivity::class.java)
        settle.on("Sit for 1 minute before the evening opens up.")

        // Back mid-sit returns to the choice, and a short stop is not kept.
        click("Begin")
        settle.advance(1_000)
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        settle.on("Begin")
        click("Begin")
        settle.advance(2_000)
        click("That's enough")
        settle.on("Begin")

        click("Begin")
        settle.advance(60_500)
        settle.finishing(scenario)
        assertThat(LockdownState.active).isFalse()
    }

    @Test
    fun `a part of the evening sit counts toward it`() {
        settle.read { settings.update { it.copy(eveningSitRequired = true, eveningSitMinutes = 2) } }
        val scenario = ActivityScenario.launch(EveningSitLockActivity::class.java)
        settle.on("Begin")
        click("Begin")
        settle.advance(30_000)
        click("That's enough")
        settle.on("2 more minutes of sitting, then the evening is yours.")
        assertThat(LockdownState.active).isFalse()
        scenario.close()
    }

    // --- Locking early, and the bedroom ---

    @Test
    fun `locking early ends the session and asks again before going back in`() {
        val limit = limit { copy(sessionMinutes = 10, preOpenDelaySeconds = 5) }
        var scenario = ActivityScenario.launch<ConfirmLockActivity>(ConfirmLockActivity.intent(app, YOUTUBE))
        settle.on("Lock YouTube now?")
        click("Lock it")
        settle.finishing(scenario)
        val next = started().single()
        assertThat(next.component?.className).isEqualTo(PauseActivity::class.java.name)
        assertThat(next.getStringExtra(PauseActivity.EXTRA_SUBJECT)).isEqualTo(limit.subject)

        scenario = ActivityScenario.launch(ConfirmLockActivity.intent(app, YOUTUBE))
        click("Not yet")
        settle.finishing(scenario)
    }

    @Test
    fun `locking an app with no limit just goes home, and a cooldown blocks`() {
        var scenario = ActivityScenario.launch<ConfirmLockActivity>(ConfirmLockActivity.intent(app, "com.nolimit"))
        settle.on("Lock com.nolimit now?")
        click("Lock it")
        settle.finishing(scenario)
        assertThat(started().single().hasCategory(Intent.CATEGORY_HOME)).isTrue()

        limit { copy(sessionMinutes = 10, cooldownMinutes = 30) }
        scenario = ActivityScenario.launch(ConfirmLockActivity.intent(app, YOUTUBE))
        click("Lock it")
        settle.finishing(scenario)
        assertThat(started().single().component?.className).isEqualTo(LimitBlockedActivity::class.java.name)

        // Started without an app, there is nothing to lock.
        scenario = ActivityScenario.launch(Intent(app, ConfirmLockActivity::class.java))
        assertThat(scenario.state).isEqualTo(Lifecycle.State.DESTROYED)
    }

    @Test
    fun `the bedroom screen only goes home`() {
        var scenario = ActivityScenario.launch<BedroomBlockedActivity>(BedroomBlockedActivity.intent(app, YOUTUBE, 7 * 60))
        settle.on("YouTube stays closed in the bedroom until 07:00.")
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        settle.finishing(scenario)
        assertThat(started().single().hasCategory(Intent.CATEGORY_HOME)).isTrue()

        scenario = ActivityScenario.launch(BedroomBlockedActivity.intent(app, YOUTUBE, 7 * 60))
        click("Go to home screen")
        settle.finishing(scenario)
        assertThat(started().single().hasCategory(Intent.CATEGORY_HOME)).isTrue()
    }

    @Test
    fun `tapping outside the lock sheet leaves it`() {
        val scenario = ActivityScenario.launch<ConfirmLockActivity>(ConfirmLockActivity.intent(app, YOUTUBE))
        settle.on("Lock YouTube now?")
        compose.onAllNodes(androidx.compose.ui.test.isRoot())[0].performTouchInput { click(androidx.compose.ui.geometry.Offset(5f, 5f)) }
        settle.finishing(scenario)
    }

    @Test
    fun `leaving the evening sit with the screen on brings it back`() {
        settle.read { settings.update { it.copy(eveningSitRequired = true, eveningSitMinutes = 1) } }
        enforcer.begin(LockKind.EVENING_SIT)
        val scenario = ActivityScenario.launch(EveningSitLockActivity::class.java)
        settle.on("Begin")
        started()
        scenario.moveToState(Lifecycle.State.STARTED)
        assertThat(started().single().component?.className).isEqualTo(EveningSitLockActivity::class.java.name)
    }

    // --- Leaving home in the evening ---

    /** Home Assistant answering "away", with how often it was asked. */
    private fun awayFromHome(): MockWebServer {
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) =
                    MockResponse().setBody("""{"entity_id":"device_tracker.phone","state":"not_home","attributes":{}}""")
            }
            start()
        }
        settle.read {
            settings.update {
                it.copy(
                    haBaseUrl = server.url("/").toString(),
                    haToken = "token",
                    haDeviceTrackerEntityId = "device_tracker.phone",
                    eveningSitRequired = true,
                    eveningSitMinutes = 5,
                )
            }
        }
        return server
    }

    @Test
    fun `leaving home lifts the evening sit, but not in the middle of a breath`() {
        val server = awayFromHome()
        enforcer.begin(LockKind.EVENING_SIT)
        val scenario = ActivityScenario.launch(EveningSitLockActivity::class.java)
        settle.on("Begin")

        // Mid-breath nothing is asked.
        click("3 min")
        click("Begin")
        settle.advance(AWAY_CHECK_MILLIS + 1_000)
        assertThat(server.requestCount).isEqualTo(0)
        assertThat(LockdownState.active).isTrue()

        // Back at the choice, the next check finds you gone.
        click("That's enough")
        settle.on("Begin")
        started()
        settle.advance(AWAY_CHECK_MILLIS + 1_000)
        settle.finishing(scenario)
        assertThat(LockdownState.active).isFalse()
        assertThat(started().any { it.hasCategory(Intent.CATEGORY_HOME) }).isTrue()
        server.shutdown()
    }

    @Test
    fun `leaving home takes the evening questions away, unless answering has begun`() {
        val server = awayFromHome()
        val scenario = ActivityScenario.launch<EveningLockActivity>(EveningLockActivity.unpromptedIntent(app))
        settle.on("Three moments from today.")
        settle.advance(AWAY_CHECK_MILLIS + 1_000)
        settle.finishing(scenario)
        assertThat(started().any { it.hasCategory(Intent.CATEGORY_HOME) }).isTrue()

        val answering = ActivityScenario.launch<EveningLockActivity>(EveningLockActivity.unpromptedIntent(app))
        // The title shows before the questions load from the database.
        settle.untilTrue { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("Chose the restaurant")
        val asked = server.requestCount
        settle.advance(AWAY_CHECK_MILLIS + 1_000)
        assertThat(server.requestCount).isEqualTo(asked)
        answering.onActivity { assertThat(it.isFinishing).isFalse() }
        answering.close()
        server.shutdown()
    }

    @Test
    fun `a limit on three named apps is called by two of them and a count`() {
        installApp("com.a", "Alpha")
        installApp("com.b", "Beta")
        installApp("com.c", "Gamma")
        limit("com.a", "com.b", "com.c") { copy(dailyOpens = 1) }
        val scenario = ActivityScenario.launch<LimitBlockedActivity>(
            LimitBlockedActivity.intent(app, LimitReason.DAILY_OPENS, 0, "com.a")
        )
        settle.on("Limit reached: Alpha, Beta +1")
        scenario.close()
    }

    private companion object {
        const val YOUTUBE = "com.google.android.youtube"
    }
}
