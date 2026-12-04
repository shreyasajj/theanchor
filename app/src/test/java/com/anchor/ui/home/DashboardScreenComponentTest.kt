package com.anchor.ui.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.anchor.data.db.DailyLog
import com.anchor.data.ha.OverrideStatus
import com.anchor.data.location.SavedPlace
import com.anchor.data.settings.AnchorSettings
import com.anchor.domain.LimitStatus
import com.anchor.testing.ComponentTest
import com.anchor.ui.theme.AnchorTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@Category(ComponentTest::class)
class DashboardScreenComponentTest {

    @get:Rule val rule = createComposeRule()

    private val week = (1..7).map { day ->
        DayMark("2026-12-0$day", "MTWTFSS"[day - 1].toString(), isToday = day == 7, morningDone = day % 2 == 0, eveningDone = day == 7)
    }
    private val calls = mutableListOf<String>()
    private var state by mutableStateOf(DashboardUiState(loaded = true, week = week))

    private fun show() = rule.setContent {
        AnchorTheme {
            DashboardScreen(
                state = state,
                onOpenSettings = { calls += "settings" },
                onFixPermission = { calls += "fix:$it" },
                onAnswerMorning = { calls += "morning" },
                onAnswerEvening = { calls += "evening" },
                onMeditate = { calls += "meditate" },
            )
        }
    }

    /** Brings [text] into the list's composition and returns its node. */
    private fun scrollTo(text: String, substring: Boolean = false) =
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text, substring = substring))
            .let { rule.onNodeWithText(text, substring = substring) }

    @Test
    fun `a fresh day asks for both check-ins and a sit`() {
        show()
        rule.onNodeWithText("Monday, 7 December", substring = true).assertExists()
        rule.onNodeWithContentDescription("Settings").performClick()
        val answer = rule.onAllNodes(hasText("Answer now"))
        assertThat(answer.fetchSemanticsNodes()).hasSize(2)
        answer[0].performClick()
        answer[1].performClick()
        scrollTo("Sit now").performClick()
        assertThat(calls).containsExactly("settings", "morning", "evening", "meditate").inOrder()
    }

    @Test
    fun `setup lists what is missing, and each is granted from its row`() {
        state = state.copy(
            permissions = PermissionState(
                accessibilityEnabled = false, overlayGranted = true, usageStatsGranted = false,
                notificationsGranted = true, exportFolderChosen = true, locationNeeded = true, locationGranted = false,
            ),
        )
        show()
        rule.onNodeWithText("3 left").assertExists()
        rule.onNodeWithText("Nothing is enforced until the first two are granted.").assertExists()
        rule.onAllNodes(hasText("Grant"))[0].performClick()
        assertThat(calls).containsExactly("fix:${PermissionState.ACCESSIBILITY}")
    }

    @Test
    fun `an active override and vacation mode are announced`() {
        state = state.copy(
            overrideStatus = OverrideStatus.ACTIVE,
            settings = AnchorSettings(vacationMode = true, vacationPlace = SavedPlace(1.0, 1.0, 100), killSwitchEnabled = true),
        )
        show()
        scrollTo("Override active", substring = true)
        scrollTo("Kill switch")
    }

    @Test
    fun `a done day shows the first answers and the sit`() {
        state = state.copy(
            today = DailyLog(date = "2026-12-07", mission = "Ship it", led = null, softened = "Called mum",
                morningCompletedAt = 1, eveningCompletedAt = 2),
            meditationSecondsToday = 600, meditationCountToday = 1,
            settings = AnchorSettings(eveningSitRequired = true, eveningSitMinutes = 5),
        )
        show()
        rule.onNodeWithText("Ship it").assertExists()
        rule.onNodeWithText("Called mum").assertExists()
        scrollTo("10 min over one sit")
        scrollTo("5 min by 20:00")
    }

    @Test
    fun `a done check-in with no answers just says done, and sits add up`() {
        state = state.copy(
            today = DailyLog(date = "2026-12-07", morningCompletedAt = 1),
            meditationSecondsToday = 300, meditationCountToday = 3,
            settings = AnchorSettings(eveningSitRequired = true, eveningSitMinutes = 10),
        )
        show()
        // The preview line and the pill both say it.
        assertThat(rule.onAllNodes(hasText("Done")).fetchSemanticsNodes()).hasSize(2)
        scrollTo("5 min over 3 sits")
    }

    @Test
    fun `limits show usage, a meter and their details`() {
        val now = System.currentTimeMillis()
        state = state.copy(
            streakDays = 3,
            usage = listOf(
                UsageRow("Social", 20, 30, 2, null, status = LimitStatus.InSession(now + 90_000, inForeground = true),
                    sessionMinutes = 15, cooldownMinutes = 10,
                    members = listOf(MemberUsage("Instagram", 12, 1), MemberUsage("TikTok", 8, 2))),
                UsageRow("YouTube", 5, null, 3, 3, openUnits = 2.5, status = LimitStatus.Spent(now)),
                UsageRow("Reddit", 1, null, 1, 2, bypassed = true, status = LimitStatus.Waived),
                UsageRow("News", 0, null, 0, null, status = LimitStatus.Cooldown(now + 60_000)),
            ),
        )
        show()
        scrollTo("3-day streak")
        scrollTo("20 / 30 min")
        rule.onNodeWithText("Social").performClick()
        scrollTo("Sessions last 15 min by the clock, then you are asked again.")
        scrollTo("10 min cooldown after closing.")
        scrollTo("12 min  ·  1 open")
        scrollTo("8 min  ·  2 opens")
        scrollTo("5 min  ·  2.5 / 3 opens")
        scrollTo("Waived today")
        scrollTo("Cooling down")
    }

    @Test
    fun `the status card reflects the configuration`() {
        state = state.copy(
            overrideStatus = OverrideStatus.UNKNOWN,
            settings = AnchorSettings(haBaseUrl = "u", haToken = "t", haDeviceTrackerEntityId = "e",
                killSwitchEnabled = true, blockedPackages = setOf("a"), exportTreeUri = "content://x"),
        )
        show()
        scrollTo("Unreachable")
        scrollTo("Configured")
        scrollTo("Chosen")
        scrollTo("Top dot: morning. Bottom dot: evening.")
    }

    @Test
    fun `an armed kill switch and no streak`() {
        state = state.copy(
            settings = AnchorSettings(killSwitchEnabled = true),
            streakDays = 0,
            usage = listOf(UsageRow("A", 0, null, 0, null)),
        )
        show()
        scrollTo("Armed")
        scrollTo("No streak yet")
    }

    @Test
    fun `every status reads as a pill and a sentence`() {
        val now = 1_000_000L
        fun row(s: LimitStatus) = UsageRow("x", 0, null, 0, null, status = s)
        val cases = listOf(
            LimitStatus.Waived, LimitStatus.OffHours, LimitStatus.InSession(null, true),
            LimitStatus.InSession(now + 61_000, true), LimitStatus.InSession(now + 5_000, false),
            LimitStatus.Spent(now), LimitStatus.Cooldown(now + 1_000), LimitStatus.Available,
        )
        val pills = cases.map { statusPill(row(it)).first }
        assertThat(pills).containsExactly(
            "Waived", "Off hours", "In use", "In use", "In session", "Spent", "Cooling down", "Available",
        ).inOrder()
        val details = cases.map { statusDetail(row(it), now) }
        assertThat(details[3]).isEqualTo("1:01 left in this session.")
        assertThat(details[4]).isEqualTo("0:05 left to come back without a new open.")
        assertThat(details[6]).isEqualTo("Cooling down. Can be opened in 0:01.")
        assertThat(details.all { it.isNotEmpty() }).isTrue()
        assertThat(countdown(-5)).isEqualTo("0:00")
        assertThat(streakLabel(1)).isEqualTo("1-day streak")
    }

    @Test
    fun `with the first two granted, setup lists the rest without the warning`() {
        state = state.copy(
            permissions = PermissionState(
                accessibilityEnabled = true, overlayGranted = true, usageStatsGranted = false,
                notificationsGranted = true, exportFolderChosen = true,
            ),
        )
        show()
        rule.onNodeWithText("1 left").assertExists()
        rule.onNodeWithText("Nothing is enforced until the first two are granted.").assertDoesNotExist()
    }
}
