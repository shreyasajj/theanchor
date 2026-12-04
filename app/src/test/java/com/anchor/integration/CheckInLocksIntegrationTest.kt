package com.anchor.integration

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.PowerManager
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.anchor.data.db.DailyLog
import com.anchor.data.db.DailyLogDao
import com.anchor.domain.LockKind
import com.anchor.domain.LockdownEnforcer
import com.anchor.domain.LockdownState
import com.anchor.testing.IntegrationTest
import com.anchor.ui.lock.EveningLockActivity
import com.anchor.ui.lock.MorningLockActivity
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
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
 * The morning and evening check-ins as the app runs them: the lock activity,
 * its questions from Room, answers saved through SubmitCheckIn, and the lock
 * taken down.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
@Category(IntegrationTest::class)
class CheckInLocksIntegrationTest {

    private val hilt = HiltAndroidRule(this)
    private val compose = createEmptyComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(hilt).around(compose)

    @Inject lateinit var dailyLogDao: DailyLogDao
    @Inject lateinit var enforcer: LockdownEnforcer

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val app get() = shadowOf(ApplicationProvider.getApplicationContext<HiltTestApplication>())

    @Before fun setUp() { hilt.inject(); LockdownState.end() }
    @After fun tearDown() = LockdownState.end()

    private fun fill(vararg answers: String) {
        settle { (compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == answers.size).takeIf { it } }
        answers.forEachIndexed { i, text -> compose.onAllNodes(hasSetTextAction())[i].performTextInput(text) }
    }

    /**
     * Runs the main looper and Compose's clock until [done]. The lock saves on
     * Room's threads and resumes on the main thread, so a plain Compose wait,
     * which never lets go of the main thread long enough, is not used here.
     */
    private fun <T : Any> settle(done: () -> T?): T {
        repeat((TIMEOUT / 20).toInt()) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.mainClock.advanceTimeByFrame()
            done()?.let { return it }
            Thread.sleep(20)
        }
        error("Never settled")
    }

    /** Robolectric leaves a finished activity undestroyed; finishing is what the lock does. */
    private fun assertFinishing(scenario: ActivityScenario<*>) {
        var activity: android.app.Activity? = null
        scenario.onActivity { activity = it }
        settle { activity!!.isFinishing.takeIf { it } }
    }

    /** The newest log, once [done] holds for it. Room is read off the main thread. */
    private fun awaitLog(done: (DailyLog) -> Boolean): DailyLog = settle {
        runBlocking { withContext(Dispatchers.Default) { dailyLogDao.recent(1).firstOrNull() } }?.takeIf(done)
    }

    @Test
    fun `the morning lock saves both answers and lets the phone go`() {
        enforcer.begin(LockKind.MORNING)
        val scenario = ActivityScenario.launch(MorningLockActivity::class.java)
        compose.onNodeWithText("Before the day begins.").assertExists()
        compose.onNodeWithText("Continue").assertIsNotEnabled()
        fill("Ship the update", "The dentist")
        compose.onNodeWithText("2 of 2 answered").assertExists()
        compose.onNodeWithText("Continue").performClick()
        val log = awaitLog { it.morningCompletedAt != null }
        assertThat(log.mission).isEqualTo("Ship the update")
        assertThat(log.avoiding).isEqualTo("The dentist")
        settle { (!LockdownState.active).takeIf { it } }
        assertFinishing(scenario)
    }

    @Test
    fun `done on the keyboard submits once everything is answered`() {
        ActivityScenario.launch(MorningLockActivity::class.java)
        fill("A", "B")
        compose.onAllNodes(hasSetTextAction())[1].performImeAction()
        awaitLog { it.morningCompletedAt != null }
    }

    @Test
    fun `escaping the morning lock brings it back, but the screen going off does not`() {
        enforcer.begin(LockKind.MORNING)
        app.clearNextStartedActivities()
        val power = shadowOf(context.getSystemService(PowerManager::class.java))
        val scenario = ActivityScenario.launch(MorningLockActivity::class.java)
        app.clearNextStartedActivities()

        power.setIsInteractive(false)
        scenario.moveToState(Lifecycle.State.STARTED)
        assertThat(app.nextStartedActivity).isNull()

        scenario.moveToState(Lifecycle.State.RESUMED)
        power.setIsInteractive(true)
        scenario.moveToState(Lifecycle.State.STARTED)
        assertThat(app.nextStartedActivity?.component?.className).isEqualTo(MorningLockActivity::class.java.name)
    }

    @Test
    fun `the evening questions are saved and the app behind is let through`() {
        val scenario = ActivityScenario.launch(EveningLockActivity::class.java)
        compose.onNodeWithText("Three moments from today.").assertExists()
        fill("Chose the restaurant", "Thanked Sam", "Laughed along")
        compose.onNodeWithText("Continue").performClick()
        val log = awaitLog { it.eveningCompletedAt != null }
        assertThat(listOf(log.led, log.softened, log.faked))
            .containsExactly("Chose the restaurant", "Thanked Sam", "Laughed along").inOrder()
        assertFinishing(scenario)
    }

    @Test
    fun `asked on their own, answering goes home rather than to what was open`() {
        app.clearNextStartedActivities()
        val scenario = ActivityScenario.launch<EveningLockActivity>(EveningLockActivity.unpromptedIntent(context))
        fill("a", "b", "c")
        compose.onNodeWithText("Continue").performClick()
        assertFinishing(scenario)
        val home = generateSequence { app.nextStartedActivity }.firstOrNull { it.hasCategory(Intent.CATEGORY_HOME) }
        assertThat(home).isNotNull()
    }

    private companion object { const val TIMEOUT = 30_000L }
}
