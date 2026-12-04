package com.anchor.ui.lock

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.anchor.domain.BreathPattern
import com.anchor.domain.BreathVibrationPlanner
import com.anchor.domain.BreathVibrations
import com.anchor.domain.VibrationPlan
import com.anchor.domain.VibrationStyle
import com.anchor.testing.ComponentTest
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Category(ComponentTest::class)
class BreathingSitComponentTest {

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private class FakeHaptics : BreathHaptics {
        override val amplitudeControl = true
        val played = mutableListOf<VibrationPlan>()
        var stops = 0
        override fun play(plan: VibrationPlan) { played += plan }
        override fun stop() { stops++ }
    }

    /** The sit animates every frame and is never idle, so time is moved by hand. */
    @org.junit.Before
    fun pauseClock() {
        rule.mainClock.autoAdvance = false
    }

    private fun advance(millis: Long) {
        var left = millis
        while (left > 0) {
            val step = minOf(left, 500L)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(step))
            rule.mainClock.advanceTimeBy(step)
            left -= step
        }
    }

    private val window get() = rule.activity.window

    @Test
    fun `each phase plays its own pattern for the whole phase`() {
        val haptics = FakeHaptics()
        val vibrations = BreathVibrations(VibrationStyle.HUM, VibrationStyle.SILENT, VibrationStyle.PULSE)
        rule.setContent {
            BreathingSit(1, {}, {}, BreathPattern(4, 0, 6, 0), vibrations, haptics)
        }
        advance(16)
        rule.onNodeWithText("Breathe in").assertExists()
        assertThat(haptics.played.first()).isEqualTo(BreathVibrationPlanner.plan(VibrationStyle.HUM, 4_000, true))

        advance(4_100)
        rule.onNodeWithText("Breathe out").assertExists()
        val out = haptics.played.last()
        assertThat(out.amplitudes.count { it > 0 }).isEqualTo(6)
    }

    /** The window as drawn now. The sit never goes idle, so this draws it directly. */
    private fun frame(): IntArray {
        val root = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        return IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `the circle is drawn, and grows as the breath comes in`() {
        rule.setContent { BreathingSit(1, {}, {}, BreathPattern(4, 0, 4, 0), haptics = FakeHaptics()) }
        advance(16)
        val start = frame()
        advance(3_000)
        val later = frame()
        assertThat(start.distinct().size).isGreaterThan(1)
        assertThat(start).isNotEqualTo(later)
    }

    @Test
    fun `the screen stays on, dimmed, and is handed back after`() {
        var sitting by mutableStateOf(true)
        rule.setContent { if (sitting) BreathingSit(1, {}, {}, haptics = FakeHaptics()) }
        advance(16)
        assertThat(window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON).isNotEqualTo(0)
        assertThat(window.attributes.screenBrightness).isEqualTo(SIT_BRIGHTNESS)

        sitting = false
        advance(16)
        assertThat(window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON).isEqualTo(0)
        assertThat(window.attributes.screenBrightness).isEqualTo(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
    }

    @Test
    fun `stopping early stops the motor and reports what was sat`() {
        val haptics = FakeHaptics()
        var stoppedAt = -1
        var sitting by mutableStateOf(true)
        rule.setContent {
            if (sitting) BreathingSit(1, {}, { stoppedAt = it; sitting = false }, haptics = haptics)
        }
        advance(3_000)
        rule.onNodeWithText("That's enough").performClick()
        advance(16)
        assertThat(stoppedAt).isEqualTo(3)
        assertThat(haptics.stops).isEqualTo(1)
    }

    @Test
    fun `finishing ends with three taps that are not cut off`() {
        val haptics = FakeHaptics()
        var finished = -1
        var sitting by mutableStateOf(true)
        rule.setContent {
            if (sitting) BreathingSit(1, { finished = it; sitting = false }, {}, haptics = haptics)
        }
        advance(60_500)
        assertThat(finished).isEqualTo(60)
        assertThat(haptics.played.last()).isEqualTo(BreathVibrationPlanner.finished())
        assertThat(haptics.stops).isEqualTo(0)
    }
}
