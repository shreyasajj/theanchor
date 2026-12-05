package com.anchor.integration

import android.app.Activity
import android.os.Looper
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ActivityScenario
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * Waiting for an activity under Robolectric. Its work hops between Room's
 * and DataStore's threads and the main thread, and a plain Compose wait
 * never lets go of the main thread long enough for it to finish. These
 * run the main looper and Compose's clock by hand instead.
 */
class Settle(private val compose: ComposeTestRule) {

    /** Runs the main looper and a frame until [done] gives a value. */
    fun <T : Any> until(timeoutMillis: Long = 30_000, done: () -> T?): T {
        repeat((timeoutMillis / 20).toInt()) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.mainClock.advanceTimeByFrame()
            done()?.let { return it }
            Thread.sleep(20)
        }
        error("Never settled")
    }

    fun untilTrue(done: () -> Boolean) = until { done().takeIf { it } }

    /** Waits for [text] to show, scrolling a list to it if there is one. */
    fun on(text: String) = until {
        runCatching { compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text, substring = true, ignoreCase = true)) }
        compose.onAllNodes(hasText(text, substring = true, ignoreCase = true)).fetchSemanticsNodes().takeIf { it.isNotEmpty() }
    }

    /** Moves both clocks on: the system's, for delays and SystemClock, and Compose's, for frames. */
    fun advance(millis: Long) {
        var left = millis
        while (left > 0) {
            val step = minOf(left, 500L)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(step))
            compose.mainClock.advanceTimeBy(step)
            left -= step
        }
    }

    /** Reads storage off the main thread, which the code under test needs free. */
    fun <T> read(block: suspend CoroutineScope.() -> T): T = runBlocking { withContext(Dispatchers.Default, block) }

    /**
     * Waits for the activity to finish itself, then closes it: Robolectric
     * would leave it, and its screen, up beside the next one.
     */
    fun finishing(scenario: ActivityScenario<*>) {
        var activity: Activity? = null
        scenario.onActivity { activity = it }
        untilTrue { activity!!.isFinishing }
        scenario.close()
    }
}
