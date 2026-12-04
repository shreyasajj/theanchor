package com.anchor.ui.settings.sections

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.anchor.data.settings.AnchorSettings
import com.anchor.data.settings.EnforcementMode
import com.anchor.data.usage.AppLimit
import com.anchor.data.usage.LimitMode
import com.anchor.testing.ComponentTest
import com.anchor.ui.settings.InstalledApp
import com.anchor.ui.theme.AnchorTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The limits list and editor, against a list the test keeps as the DAO would. */
@RunWith(RobolectricTestRunner::class)
@Category(ComponentTest::class)
class LimitsSectionComponentTest {

    @get:Rule val rule = createComposeRule()

    private val apps = listOf(
        InstalledApp("com.yt", "YouTube"),
        InstalledApp("com.ig", "Instagram"),
        InstalledApp("com.tt", "TikTok"),
    )
    private var settings by mutableStateOf(AnchorSettings())
    private var limits by mutableStateOf(listOf<AppLimit>())
    private val created = mutableListOf<Set<String>>()
    private val members = mutableListOf<Pair<Long, Set<String>>>()
    private val deleted = mutableListOf<Long>()

    @Before
    fun show() {
        limits = listOf(AppLimit(id = 1, packages = setOf("com.yt"), dailyOpens = 3, preOpenDelaySeconds = 10))
        rule.setContent {
            AnchorTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    LimitsSection(
                        apps = apps,
                        limits = limits,
                        settings = settings,
                        onChange = { settings = it(settings) },
                        onUpdateLimit = { id, t -> limits = limits.map { if (it.id == id) t(it) else it } },
                        onCreateLimit = { created += it },
                        onSetLimitPackages = { id, p -> members += id to p },
                        onDeleteLimit = { deleted += it },
                    )
                }
            }
        }
    }

    private val limit get() = limits.single()

    private fun click(text: String) {
        val node = rule.onNodeWithText(text)
        runCatching { node.performScrollTo() }
        node.performClick()
    }

    private fun type(label: String, text: String) =
        rule.onNode(hasText(label) and hasSetTextAction()).performScrollTo().performTextReplacement(text)

    /** The switch on [label]'s row: the first one that reaches below the label's top. */
    private fun switch(label: String) {
        rule.onNodeWithText(label).performScrollTo()
        val top = rule.onNodeWithText(label).fetchSemanticsNode().boundsInRoot.top
        val toggles = rule.onAllNodes(isToggleable())
        val index = toggles.fetchSemanticsNodes().withIndex()
            .filter { it.value.boundsInRoot.bottom > top }
            .minBy { it.value.boundsInRoot.top }.index
        toggles[index].performClick()
    }

    @Test
    fun `a limit row summarises it and opens its editor`() {
        rule.onNodeWithText("YouTube").assertExists()
        rule.onNodeWithText("3 opens · 10s pause").assertExists()
        click("YouTube")
        type("Name (optional)", "Video")
        assertThat(limit.name).isEqualTo("Video")
        assertThat(rule.onAllNodes(hasText("Video")).fetchSemanticsNodes()).isNotEmpty()
    }

    @Test
    fun `every number is edited, and emptied means no limit`() {
        click("YouTube")
        type("Opens / day", "5x")
        type("Session, min", "15")
        type("Cooldown, min", "30")
        type("Pause, seconds", "")
        assertThat(limit.dailyOpens).isEqualTo(5)
        assertThat(limit.sessionMinutes).isEqualTo(15)
        assertThat(limit.cooldownMinutes).isEqualTo(30)
        assertThat(limit.preOpenDelaySeconds).isEqualTo(0)

        click("Minutes per day")
        assertThat(limit.limitMode).isEqualTo(LimitMode.TIME)
        type("Minutes / day", "45")
        assertThat(limit.dailyMinutes).isEqualTo(45)
    }

    @Test
    fun `hours are switched on with a default window, edited and switched off`() {
        click("YouTube")
        rule.onNodeWithText("All day.").assertExists()
        switch("Only at certain hours")
        assertThat(limit.windowStartMinute to limit.windowEndMinute).isEqualTo(14 * 60 to 17 * 60)
        rule.onNodeWithText("In force 14:00–17:00. Outside those hours this limit does nothing.").assertExists()
        click("From")
        click("Set")
        click("Until")
        click("Set")
        switch("Only at certain hours")
        assertThat(limit.windowStartMinute).isNull()
    }

    @Test
    fun `apps in a limit are changed through the picker, or the change cancelled`() {
        click("YouTube")
        click("Change")
        rule.onNodeWithText("Apps in another limit are hidden.").assertExists()
        click("TikTok")
        click("Done")
        assertThat(members).containsExactly(1L to setOf("com.yt", "com.tt"))

        click("Change")
        click("Instagram")
        click("Cancel")
        assertThat(members).hasSize(1)
    }

    @Test
    fun `a windowed limit hides only apps limited at an overlapping time`() {
        limits = listOf(AppLimit(id = 1, packages = setOf("com.yt"), windowStartMinute = 60, windowEndMinute = 120))
        click("YouTube")
        click("Change")
        rule.onNodeWithText("Apps limited at an overlapping time are hidden.").assertExists()
    }

    @Test
    fun `a new limit is made from apps not already limited`() {
        click("Add a limit")
        rule.onNodeWithText("com.yt").assertDoesNotExist()
        click("Instagram")
        click("Done")
        assertThat(created).containsExactly(setOf("com.ig"))

        // Choosing nothing makes nothing.
        click("Add a limit")
        click("Done")
        click("Add a limit")
        click("Cancel")
        assertThat(created).hasSize(1)
    }

    @Test
    fun `a limit is removed, and the editor closes with it`() {
        click("YouTube")
        click("Remove this limit")
        assertThat(deleted).containsExactly(1L)
        rule.onNodeWithText("Remove this limit").assertDoesNotExist()
        // A second tap on the row closes an open editor.
        rule.onAllNodes(hasText("YouTube"))[0].performClick()
        rule.onAllNodes(hasText("YouTube"))[0].performClick()
    }

    @Test
    fun `the lock button and what a spent limit does`() {
        switch("Floating lock button")
        assertThat(settings.showRelockBubble).isFalse()
        click("Let me through, but end my streak")
        assertThat(settings.enforcementMode).isEqualTo(EnforcementMode.STREAK)
    }

    @Test
    fun `rows are divided, and many apps are summarised`() {
        limits = listOf(
            AppLimit(id = 1, packages = setOf("com.yt")),
            AppLimit(id = 2, packages = setOf("com.ig", "com.tt", "com.x"), windowStartMinute = 0, windowEndMinute = 60),
        )
        rule.onNodeWithText("com.x, Instagram +1", substring = true).assertExists()
        rule.onNodeWithText("No limits set").assertExists()
        rule.onNodeWithText("00:00–01:00 · No limits set").assertExists()
    }
}
