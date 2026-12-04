package com.anchor.data.usage

import android.app.Application
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** Reading the system's usage log through Robolectric's UsageStatsManager. */
@RunWith(RobolectricTestRunner::class)
class AndroidUsageStatsSourceTest {

    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun `app moves are read, and every other kind of event is skipped`() {
        val usage = shadowOf(app.getSystemService(UsageStatsManager::class.java))
        usage.addEvent("com.yt", 1_000, UsageEvents.Event.ACTIVITY_RESUMED)
        usage.addEvent("com.yt", 2_000, UsageEvents.Event.CONFIGURATION_CHANGE)
        usage.addEvent("com.yt", 3_000, UsageEvents.Event.ACTIVITY_PAUSED)

        val events = runBlocking { AndroidUsageStatsSource(app).events(0, 10_000) }
        assertThat(events.map { it.packageName to it.timestampMillis }).containsExactly("com.yt" to 1_000L, "com.yt" to 3_000L).inOrder()
    }
}
