package com.anchor.ui.settings.sections

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.anchor.data.db.CustomQuestion
import com.anchor.data.db.Phase
import com.anchor.data.export.NoteFormat
import com.anchor.data.location.SavedPlace
import com.anchor.data.settings.AnchorSettings
import com.anchor.data.settings.LocationMode
import com.anchor.data.settings.LocationSource
import com.anchor.data.update.UpdateStatus
import com.anchor.domain.BreathPattern
import com.anchor.domain.BreathPreset
import com.anchor.domain.BreathVibrations
import com.anchor.domain.VibrationStyle
import com.anchor.testing.ComponentTest
import com.anchor.ui.settings.InstalledApp
import com.anchor.ui.settings.PlaceTarget
import com.anchor.ui.theme.AnchorTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Each settings section against live settings: a control is driven, and the
 * settings it writes are checked, the way the screen's ViewModel would see.
 */
@RunWith(RobolectricTestRunner::class)
@Category(ComponentTest::class)
class SettingsSectionsComponentTest {

    @get:Rule val rule = createComposeRule()

    private var settings by mutableStateOf(AnchorSettings())
    private val onChange: ((AnchorSettings) -> AnchorSettings) -> Unit = { settings = it(settings) }

    private fun show(content: @Composable () -> Unit) = rule.setContent {
        AnchorTheme { Column(Modifier.verticalScroll(rememberScrollState())) { content() } }
    }

    private fun field(label: String): SemanticsNodeInteraction =
        rule.onNode(hasText(label) and hasSetTextAction()).performScrollTo()

    private fun type(label: String, text: String) = field(label).performTextReplacement(text)

    /** The switch on [label]'s row: the first one that reaches below the label's top. */
    private fun switch(label: String) {
        rule.onNodeWithText(label).performScrollTo()
        val top = rule.onNodeWithText(label).fetchSemanticsNode().boundsInRoot.top
        val toggles = rule.onAllNodes(isToggleable())
        val index = toggles.fetchSemanticsNodes()
            .withIndex()
            .filter { it.value.boundsInRoot.bottom > top }
            .minBy { it.value.boundsInRoot.top }
            .index
        toggles[index].performClick()
    }

    /** Scrolls to it first when it is on the page; a dialog's buttons are not. */
    private fun click(text: String) {
        val node = rule.onNodeWithText(text)
        runCatching { node.performScrollTo() }
        node.performClick()
    }

    @Test
    fun `schedule times are picked from a dialog`() {
        show { ScheduleSection(settings, onChange) }
        click("Morning starts")
        click("Set")
        assertThat(settings.morningStartMinute).isEqualTo(5 * 60)
        click("Evening ends")
        click("Cancel")
        rule.onNodeWithText("Usage limits reset at").assertExists()
        rule.onNodeWithText("04:00").assertExists()
        assertThat(formatMinute(9 * 60 + 5)).isEqualTo("09:05")
        listOf("Morning ends", "Evening starts", "Evening ends", "Usage limits reset at").forEach {
            click(it)
            click("Set")
        }
        assertThat(settings).isEqualTo(AnchorSettings())
    }

    @Test
    fun `the evening prompt and sit switch and the minutes field`() {
        show { EveningSection(settings, onChange) }
        switch("Ask the evening questions on their own")
        assertThat(settings.eveningPromptOnItsOwn).isTrue()
        switch("Sit before the evening opens up")
        assertThat(settings.eveningSitRequired).isTrue()
        type("Minutes required", "12")
        assertThat(settings.eveningSitMinutes).isEqualTo(12)
        type("Minutes required", "0")
        assertThat(settings.eveningSitMinutes).isEqualTo(12)
        type("Minutes at home first", "0")
        assertThat(settings.eveningArrivalGraceMinutes).isEqualTo(0)
        type("Minutes at home first", "")
        assertThat(settings.eveningArrivalGraceMinutes).isEqualTo(0)
        type("Minutes at home first", "15")
        assertThat(settings.eveningArrivalGraceMinutes).isEqualTo(15)
    }

    @Test
    fun `home assistant connection, location modes and the kill switch`() {
        val rooms = mutableListOf<Pair<Phase, String>>()
        val modes = mutableListOf<Pair<Phase, LocationMode>>()
        val states = mutableListOf<Pair<Phase, String>>()
        show {
            HomeAssistantSection(
                settings, onChange,
                onSetRooms = { p, r -> rooms += p to r },
                onSetLocationMode = { p, m ->
                    modes += p to m
                    settings = if (p == Phase.MORNING) settings.copy(morningLocationMode = m)
                    else settings.copy(eveningLocationMode = m)
                },
                onSetHomeStates = { p, s -> states += p to s },
            )
        }
        type("Base URL", " http://ha:8123 ")
        type("Long-lived access token", "tok")
        type("Device tracker entity", "device_tracker.p")
        assertThat(settings.haBaseUrl).isEqualTo("http://ha:8123")
        assertThat(settings.haToken).isEqualTo("tok")
        assertThat(settings.haDeviceTrackerEntityId).isEqualTo("device_tracker.p")

        rule.onAllNodes(hasText("States that count (comma-separated)") and hasSetTextAction()).assertCountEquals(2)
        type2("States that count (comma-separated)", 0, "home, Office")
        type2("States that count (comma-separated)", 1, "home, Lounge")
        assertThat(states).containsExactly(Phase.MORNING to "home, Office", Phase.EVENING to "home, Lounge")

        rule.onAllNodesWithText("Specific rooms")[0].performScrollTo().performClick()
        rule.onAllNodesWithText("Specific rooms")[1].performScrollTo().performClick()
        type("Allowed rooms (comma-separated)", "Office")
        type("Restricted rooms (comma-separated)", "Bedroom")
        assertThat(rooms).containsExactly(Phase.MORNING to "Office", Phase.EVENING to "Bedroom")
        assertThat(modes.map { it.second }).containsExactly(LocationMode.SPECIFIC_ROOMS, LocationMode.SPECIFIC_ROOMS)

        switch("Enabled")
        type("Entity ID", "input_boolean.off ")
        type("State that disables blocking", "off")
        switch("Treat an outage as override")
        assertThat(settings.killSwitchEnabled).isTrue()
        assertThat(settings.killSwitchEntityId).isEqualTo("input_boolean.off")
        assertThat(settings.killSwitchOverrideState).isEqualTo("off")
        assertThat(settings.killSwitchFailOpenOnOutage).isTrue()

        // The bedroom block lives in this section too.
        switch("Bedroom block")
        type("Rooms (comma-separated)", "Bedroom, Nursery")
        assertThat(settings.bedroomRooms).containsExactly("Bedroom", "Nursery")
        assertThat(settings.bedroomBlockEnabled).isTrue()
    }

    private fun type2(label: String, index: Int, text: String) =
        rule.onAllNodes(hasText(label) and hasSetTextAction())[index].performScrollTo().performTextReplacement(text)

    @Test
    fun `the phone source hint shows when the phone decides presence`() {
        settings = AnchorSettings(locationSource = LocationSource.PHONE, vacationMode = true,
            vacationPlace = SavedPlace(1.0, 2.0, 100), bedroomBlockEnabled = true)
        show { HomeAssistantSection(settings, onChange, { _, _ -> }, { _, _ -> }, { _, _ -> }) }
        rule.onAllNodes(hasText("Not used right now: your location comes from this phone.")).fetchSemanticsNodes()
            .let { assertThat(it).hasSize(2) }
        rule.onNodeWithText("Off while vacation mode is on.").assertExists()
    }

    @Test
    fun `location source, places and vacation mode`() {
        val captured = mutableListOf<PlaceTarget>()
        val radii = mutableListOf<Pair<PlaceTarget, String>>()
        var capturing by mutableStateOf<PlaceTarget?>(null)
        show {
            LocationSection(settings, "Saved.", capturing, onChange, { captured += it }, { t, r -> radii += t to r })
        }
        click("This phone")
        assertThat(settings.locationSource).isEqualTo(LocationSource.PHONE)
        rule.onNodeWithText("Not set").assertExists()
        click("Use current location")
        assertThat(captured).containsExactly(PlaceTarget.HOME)

        settings = settings.copy(homePlace = SavedPlace(51.5, -0.12, 150))
        rule.onNodeWithText("51.50000, -0.12000").assertExists()
        type("Radius in metres (25–5000)", "300")
        assertThat(radii).containsExactly(PlaceTarget.HOME to "300")

        switch("Vacation mode")
        rule.onNodeWithText("Nothing changes until a vacation place is saved.").assertExists()
        capturing = PlaceTarget.VACATION
        rule.onNodeWithText("Locating…").assertExists()
        rule.onAllNodes(hasText("Use current location"))[0].assertIsNotEnabled()

        switch("Ask even when location is unknown")
        assertThat(settings.enforceWithoutHomeAssistant).isTrue()
        rule.onNodeWithText("Saved.").assertExists()
        click("Home Assistant")
        assertThat(settings.locationSource).isEqualTo(LocationSource.HOME_ASSISTANT)
    }

    @Test
    fun `export folder, format and joplin`() {
        var picks = 0
        show { ExportSection(settings, { picks++ }, onChange) }
        rule.onNodeWithText("Not set").assertExists()
        click("Choose folder")
        assertThat(picks).isEqualTo(1)
        settings = settings.copy(exportTreeUri = "content://tree")
        rule.onNodeWithText("Chosen").assertExists()
        click("Change folder")
        click("Obsidian")
        assertThat(settings.noteFormat).isEqualTo(NoteFormat.OBSIDIAN)
        type("API URL", "http://j:41184 ")
        type("API token", " t ")
        assertThat(settings.joplinBaseUrl).isEqualTo("http://j:41184")
        assertThat(settings.joplinToken).isEqualTo("t")
    }

    @Test
    fun `apps are chosen from a searchable picker and removed from chips`() {
        val apps = listOf(InstalledApp("com.a", "Alpha"), InstalledApp("com.b", "Beta"))
        var selected by mutableStateOf(setOf<String>())
        val toggle: (String) -> Unit = { selected = if (it in selected) selected - it else selected + it }
        show { AppsSection("Blocked", "Desc", apps, selected, toggle) }
        rule.onNodeWithText("None selected").assertExists()
        click("Choose apps")
        rule.onNode(hasText("Search apps") and hasSetTextAction()).performTextReplacement("bet")
        rule.onNodeWithText("Alpha").assertDoesNotExist()
        rule.onNodeWithText("Beta").performClick()
        rule.onNode(hasText("bet") and hasSetTextAction()).performTextReplacement("")
        rule.onNodeWithText("com.a").performClick()
        click("Done")
        assertThat(selected).containsExactly("com.a", "com.b")
        rule.onAllNodesWithContentDescription("Remove")[0].performClick()
        assertThat(selected).containsExactly("com.b")
    }

    @Test
    fun `the picker says when the app list is still loading, and can cancel`() {
        var cancelled = false
        show { AppPickerDialog("Pick", emptyList(), emptySet(), {}, {}, onCancel = { cancelled = true }, hint = "A hint") }
        rule.onNodeWithText("Loading installed apps…").assertExists()
        rule.onNodeWithText("A hint").assertExists()
        rule.onNodeWithText("Cancel").performClick()
        assertThat(cancelled).isTrue()
    }

    @Test
    fun `questions are added, edited, moved and deleted`() {
        val q1 = CustomQuestion(id = 1, phase = Phase.MORNING, slotKey = "a", prompt = "First?", sortOrder = 0)
        val q2 = CustomQuestion(id = 2, phase = Phase.MORNING, slotKey = "b", prompt = "Second?", sortOrder = 1)
        val log = mutableListOf<String>()
        show {
            QuestionsSection("Morning", "Desc", listOf(q1, q2),
                onAdd = { log += "add:$it" },
                onEdit = { q, p -> log += "edit:${q.id}:$p" },
                onDelete = { log += "delete:${it.id}" },
                onMove = { q, d -> log += "move:${q.id}:$d" },
            )
        }
        rule.onNodeWithText("First?").performTextReplacement("Changed?")
        rule.onAllNodesWithContentDescription("Move down")[0].performClick()
        rule.onAllNodesWithContentDescription("Move up")[1].performClick()
        rule.onAllNodesWithContentDescription("Delete")[1].performClick()
        type("New question", "Third?")
        click("Add")
        type("New question", "Fourth?")
        field("New question").performImeAction()
        assertThat(log).containsExactly(
            "edit:1:Changed?", "move:1:1", "move:2:-1", "delete:2", "add:Third?", "add:Fourth?",
        ).inOrder()
    }

    @Test
    fun `breathing presets, custom seconds and vibration styles`() {
        val felt = mutableListOf<VibrationStyle>()
        show { BreathingSection(settings, onChange) { felt += it } }
        switch("Offer to breathe instead")
        assertThat(settings.showBreatheInstead).isFalse()
        click("Box")
        assertThat(settings.breathPreset).isEqualTo(BreathPreset.BOX)
        rule.onNodeWithText("Shorter Breathe in").assertDoesNotExist()

        click("Custom")
        rule.onNodeWithContentDescription("Longer Breathe in").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Shorter Hold").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Longer Breathe out").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Longer Rest (hold, empty)").performScrollTo().performClick()
        assertThat(settings.customBreath).isEqualTo(BreathPattern(5, 1, 7, 1))
        rule.onNodeWithContentDescription("Shorter Rest (hold, empty)").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Shorter Breathe in").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Shorter Breathe out").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Longer Hold").performScrollTo().performClick()
        assertThat(settings.customBreath).isEqualTo(BreathPattern(4, 2, 6, 0))

        // At the floor the shorter button is off.
        settings = settings.copy(customBreath = BreathPattern(2, 0, 2, 0))
        rule.onNodeWithContentDescription("Shorter Breathe in").assertIsNotEnabled()

        rule.onAllNodes(hasText("Heartbeat"))[0].performScrollTo().performClick()
        rule.onAllNodes(hasText("Steady hum"))[1].performScrollTo().performClick()
        rule.onAllNodes(hasText("Slow pulse"))[2].performScrollTo().performClick()
        assertThat(settings.breathVibrations)
            .isEqualTo(BreathVibrations(VibrationStyle.DOUBLE_TAP, VibrationStyle.PULSE, VibrationStyle.HUM))
        rule.onAllNodes(hasText("Feel it"))[0].performScrollTo().performClick()
        assertThat(felt).containsExactly(VibrationStyle.DOUBLE_TAP)
        click("Reset vibrations")
        assertThat(settings.breathVibrations).isEqualTo(BreathVibrations())
    }

    @Test
    fun `updates switch, status, check now and the install permission`() {
        var checks = 0
        var allows = 0
        var status by mutableStateOf<UpdateStatus>(UpdateStatus.UpToDate("v1.2.0"))
        var canInstall by mutableStateOf(false)
        show {
            UpdatesSection(settings, UpdatesUi("1.1.0", status, canInstall, { checks++ }, { allows++ }), onChange)
        }
        rule.onNodeWithText("Installed: 1.1.0. Up to date (latest is v1.2.0).").assertExists()
        switch("Update automatically")
        assertThat(settings.autoUpdate).isFalse()
        click("Allow installs")
        click("Check now")
        assertThat(checks to allows).isEqualTo(1 to 1)
        canInstall = true
        status = UpdateStatus.Checking
        rule.onNodeWithText("Allow installs").assertDoesNotExist()
        rule.onNodeWithText("Check now").assertIsNotEnabled()
    }

    @Test
    fun `every update status reads as a sentence`() {
        listOf(
            UpdateStatus.Idle, UpdateStatus.Checking, UpdateStatus.UpToDate("v1"), UpdateStatus.Installing("v2"),
            UpdateStatus.Deferred("Waiting"), UpdateStatus.Failed("Nope"), UpdateStatus.DebugBuild, UpdateStatus.Off,
        ).forEach { assertThat(describe(it)).isNotEmpty() }
        assertThat(describe(UpdateStatus.Failed("Nope"))).isEqualTo("Nope. Will try again.")
    }
}
