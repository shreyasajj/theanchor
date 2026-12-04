package com.anchor.integration

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.app.AppOpsManager
import android.os.Looper
import android.os.Process
import android.provider.Settings
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.anchor.data.settings.EnforcementMode
import com.anchor.data.settings.LocationSource
import com.anchor.data.usage.AppLimit
import com.anchor.data.usage.AppLimitDao
import com.anchor.data.usage.LimitMode
import com.anchor.data.usage.MeditationSession
import com.anchor.data.usage.MeditationSessionDao
import com.anchor.data.settings.SettingsRepository
import com.anchor.domain.LockdownState
import com.anchor.testing.IntegrationTest
import com.anchor.ui.MainActivity
import com.anchor.ui.home.PermissionState
import com.anchor.ui.lock.EveningLockActivity
import com.anchor.ui.lock.MeditationActivity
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
import java.time.Duration
import javax.inject.Inject

/**
 * The app's front door as it runs: the dashboard built from Room and the
 * settings, the setup rows each opening their page, and the way to Settings
 * and back.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
@Category(IntegrationTest::class)
class MainActivityIntegrationTest {

    private val hilt = HiltAndroidRule(this)
    private val compose = createEmptyComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(hilt).around(compose)

    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var limits: AppLimitDao
    @Inject lateinit var sessions: MeditationSessionDao

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private lateinit var activity: MainActivity

    @Before
    fun setUp() {
        hilt.inject()
        LockdownState.end()
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        // Robolectric allows every app-op; a fresh install has no usage access.
        shadowOf(app.getSystemService(AppOpsManager::class.java))
            .setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), app.packageName, AppOpsManager.MODE_IGNORED)
    }
    @After fun tearDown() = LockdownState.end()

    private fun launch(): ActivityScenario<MainActivity> =
        ActivityScenario.launch(MainActivity::class.java).also { s -> s.onActivity { activity = it } }

    /** Runs the main looper and Compose's clock until [done] gives a value. */
    private fun <T : Any> settle(done: () -> T?): T {
        repeat(1_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.mainClock.advanceTimeByFrame()
            done()?.let { return it }
            Thread.sleep(20)
        }
        error("Never settled")
    }

    /** Waits for [text], scrolling the list to it once there is one to scroll. */
    private fun settleOn(text: String, substring: Boolean = false) = settle {
        val matcher = hasText(text, substring = substring, ignoreCase = true)
        runCatching { compose.onNode(hasScrollToNodeAction()).performScrollToNode(matcher) }
        compose.onAllNodes(matcher).fetchSemanticsNodes().takeIf { it.isNotEmpty() }
    }

    private fun update(change: (com.anchor.data.settings.AnchorSettings) -> com.anchor.data.settings.AnchorSettings) =
        runBlocking { withContext(Dispatchers.Default) { settings.update(change) } }

    private fun nextStarted(): Intent? = shadowOf(activity).nextStartedActivity

    private fun scrollTo(text: String) = settleOn(text).let { compose.onNodeWithText(text) }

    /** The "Grant" button on [item]'s row: the first one at or below its title. */
    private fun grant(item: String) {
        settleOn(item)
        val top = compose.onNodeWithText(item).fetchSemanticsNode().boundsInRoot.top
        val grants = compose.onAllNodes(hasText("Grant"))
        val index = grants.fetchSemanticsNodes().withIndex()
            .filter { it.value.boundsInRoot.bottom > top }
            .minBy { it.value.boundsInRoot.top }.index
        grants[index].performClick()
    }

    /** Answers the last permission request as Android would. */
    private fun answerPermissions(vararg grants: Pair<String, Boolean>) {
        val asked = shadowOf(activity).lastRequestedPermission
        for ((permission, ok) in grants) {
            if (ok) shadowOf(app).grantPermissions(permission) else shadowOf(app).denyPermissions(permission)
        }
        activity.onRequestPermissionsResult(
            asked.requestCode,
            grants.map { it.first }.toTypedArray(),
            grants.map { if (it.second) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED }.toIntArray(),
        )
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `the dashboard starts the service and the day's actions open their screens`() {
        launch()
        // The setup card arrives once permissions are read, and moves the day down.
        settleOn("Setup")
        settleOn("Answer now")
        assertThat(shadowOf(app).nextStartedService?.component?.className)
            .isEqualTo("com.anchor.service.AnchorForegroundService")

        compose.onAllNodes(hasText("Answer now"))[0].performClick()
        assertThat(LockdownState.active).isTrue()
        while (nextStarted() != null) Unit

        settleOn("Answer now")
        compose.onAllNodes(hasText("Answer now"))[1].performClick()
        assertThat(nextStarted()?.component?.className).isEqualTo(EveningLockActivity::class.java.name)

        scrollTo("Sit now").performClick()
        assertThat(nextStarted()?.component?.className).isEqualTo(MeditationActivity::class.java.name)
    }

    @Test
    fun `limits are listed by name or by their apps, and the day keeps itself current`() {
        update { it.copy(enforcementMode = EnforcementMode.STREAK) }
        runBlocking {
            withContext(Dispatchers.Default) {
                limits.upsert(AppLimit(name = "Video", packages = setOf("com.yt"), dailyOpens = 3,
                    windowStartMinute = 14 * 60, windowEndMinute = 17 * 60))
                limits.upsert(AppLimit(packages = setOf("com.a", "com.b", "com.c"), dailyOpens = 3))
                limits.upsert(AppLimit(packages = setOf("com.x", "com.y"), dailyMinutes = 30, limitMode = LimitMode.TIME))
            }
        }
        launch()
        settleOn("Video, 14:00–17:00")
        settleOn("com.a, com.b +1")
        settleOn("com.x & com.y")
        settleOn("streak", substring = true)

        // A sit recorded elsewhere shows on the next tick, with no refresh.
        runBlocking { withContext(Dispatchers.Default) { sessions.insert(MeditationSession(startedAtMillis = System.currentTimeMillis(), seconds = 120)) } }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
        settleOn("2 min over one sit")
    }

    @Test
    fun `each missing grant opens the page where it is given`() {
        launch()
        grant(PermissionState.ACCESSIBILITY)
        assertThat(nextStarted()?.action).isEqualTo(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        grant(PermissionState.OVERLAY)
        assertThat(nextStarted()?.action).isEqualTo(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
        grant(PermissionState.USAGE)
        assertThat(nextStarted()?.action).isEqualTo(Settings.ACTION_USAGE_ACCESS_SETTINGS)

        grant(PermissionState.NOTIFICATIONS)
        assertThat(shadowOf(activity).lastRequestedPermission.requestedPermissions)
            .asList().containsExactly(Manifest.permission.POST_NOTIFICATIONS)
        answerPermissions(Manifest.permission.POST_NOTIFICATIONS to true)
        settle { compose.onAllNodes(hasText(PermissionState.NOTIFICATIONS)).fetchSemanticsNodes().isEmpty().takeIf { it } }
    }

    @Test
    fun `the export folder is chosen and kept`() {
        launch()
        grant(PermissionState.EXPORT_FOLDER)
        val picker = shadowOf(activity).nextStartedActivityForResult
        assertThat(picker.intent.action).isEqualTo(Intent.ACTION_OPEN_DOCUMENT_TREE)

        val tree = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ANotes")
        shadowOf(activity).receiveResult(picker.intent, Activity.RESULT_OK, Intent().setData(tree))
        settle { runBlocking { withContext(Dispatchers.Default) { settings.current().exportTreeUri } } }
        assertThat(app.contentResolver.persistedUriPermissions.map { it.uri }).contains(tree)

        // Backing out of the picker changes nothing.
        settleOn("Answer now")
    }

    @Test
    fun `location is asked precise first, then all the time`() {
        update { it.copy(locationSource = LocationSource.PHONE) }
        launch()
        grant(PermissionState.LOCATION)
        assertThat(shadowOf(activity).lastRequestedPermission.requestedPermissions).asList()
            .containsExactly(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        answerPermissions(Manifest.permission.ACCESS_FINE_LOCATION to true, Manifest.permission.ACCESS_COARSE_LOCATION to true)
        assertThat(shadowOf(activity).lastRequestedPermission.requestedPermissions).asList()
            .containsExactly(Manifest.permission.ACCESS_BACKGROUND_LOCATION)

        // Refused for good: only the app's own settings page can give it now.
        answerPermissions(Manifest.permission.ACCESS_BACKGROUND_LOCATION to false)
        assertThat(nextStarted()?.action).isEqualTo(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)

        // Asked again from the row, it goes straight to "all the time".
        grant(PermissionState.LOCATION)
        assertThat(shadowOf(activity).lastRequestedPermission.requestedPermissions).asList()
            .containsExactly(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        answerPermissions(Manifest.permission.ACCESS_BACKGROUND_LOCATION to true)
        settle { compose.onAllNodes(hasText(PermissionState.LOCATION)).fetchSemanticsNodes().isEmpty().takeIf { it } }
    }

    @Test
    fun `refusing precise location sends nobody on to all the time`() {
        update { it.copy(locationSource = LocationSource.PHONE) }
        launch()
        grant(PermissionState.LOCATION)
        answerPermissions(Manifest.permission.ACCESS_FINE_LOCATION to false, Manifest.permission.ACCESS_COARSE_LOCATION to true)
        assertThat(nextStarted()?.action).isEqualTo(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }

    @Test
    fun `settings opens, its update and place buttons act, and back returns`() {
        update { it.copy(locationSource = LocationSource.PHONE) }
        launch()
        settleOn("Answer now")
        settleOn("The Anchor")
        compose.onNodeWithContentDescription("Settings").performClick()
        settleOn("Rhythm")

        scrollTo("Allow installs").performClick()
        assertThat(nextStarted()?.action).isEqualTo(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
        scrollTo("Check now").performClick()

        settleOn("Feel it")
        compose.onAllNodes(hasText("Feel it"))[0].performClick()

        scrollTo("Choose folder").performClick()
        assertThat(shadowOf(activity).nextStartedActivityForResult.intent.action)
            .isEqualTo(Intent.ACTION_OPEN_DOCUMENT_TREE)

        // No location yet: the place button asks for it first.
        scrollTo("Use current location").performClick()
        answerPermissions(Manifest.permission.ACCESS_FINE_LOCATION to false, Manifest.permission.ACCESS_COARSE_LOCATION to false)
        scrollTo("Use current location").performClick()
        answerPermissions(Manifest.permission.ACCESS_FINE_LOCATION to false, Manifest.permission.ACCESS_COARSE_LOCATION to true)
        scrollTo("Use current location").performClick()
        answerPermissions(Manifest.permission.ACCESS_FINE_LOCATION to true, Manifest.permission.ACCESS_COARSE_LOCATION to true)
        // With precise granted, the button reads the location straight away.
        scrollTo("Use current location").performClick()

        compose.onNodeWithContentDescription("Back").performClick()
        settleOn("Answer now")
    }

    @Test
    fun `a place saved with precise location goes on to ask for all the time`() {
        update { it.copy(locationSource = LocationSource.PHONE) }
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        val gps = shadowOf(app.getSystemService(LocationManager::class.java))
        gps.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        launch()
        settleOn("The Anchor")
        compose.onNodeWithContentDescription("Settings").performClick()
        scrollTo("Use current location").performClick()

        settle {
            gps.simulateLocation(Location(LocationManager.GPS_PROVIDER).apply {
                latitude = 51.5; longitude = -0.12; accuracy = 10f; time = System.currentTimeMillis()
            })
            runCatching { shadowOf(activity).lastRequestedPermission?.requestedPermissions?.toList() }.getOrNull()
                ?.takeIf { it == listOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION) }
        }
        assertThat(runBlocking { withContext(Dispatchers.Default) { settings.current().homePlace } }).isNotNull()
    }

    @Test
    fun `a location row granted meanwhile is just refreshed away`() {
        update { it.copy(locationSource = LocationSource.PHONE) }
        launch()
        settleOn(PermissionState.LOCATION)
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_BACKGROUND_LOCATION,
        )
        grant(PermissionState.LOCATION)
        settle { compose.onAllNodes(hasText(PermissionState.LOCATION)).fetchSemanticsNodes().isEmpty().takeIf { it } }
    }
}
