package com.anchor.service

import android.app.Application
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import com.anchor.testing.ComponentTest
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowWindowManagerImpl
import java.time.Duration

/** The floating lock button as a real view in Robolectric's window manager. */
@RunWith(RobolectricTestRunner::class)
@Category(ComponentTest::class)
class RelockBubbleComponentTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val windows: ShadowWindowManagerImpl = Shadow.extract(app.getSystemService(WindowManager::class.java))
    private val taps = mutableListOf<String>()
    private val bubble = RelockBubble(app) { taps += it }

    private fun idle(millis: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
    private val views: List<View> get() = windows.views
    private val params get() = views.single().layoutParams as WindowManager.LayoutParams

    private fun touch(view: View, action: Int, x: Float, y: Float, at: Long = 0) {
        val event = MotionEvent.obtain(0, at, action, x, y, 0)
        view.dispatchTouchEvent(event)
        event.recycle()
    }

    @Test
    fun `it shows once, and a tap opens the lock for the app it is shown for`() {
        bubble.show("com.a")
        idle()
        assertThat(views).hasSize(1)
        assertThat(params.type).isEqualTo(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)

        // Showing again is nothing; another app retargets the same button.
        bubble.show("com.a")
        bubble.show("com.b")
        idle()
        assertThat(views).hasSize(1)

        val view = views.single()
        touch(view, MotionEvent.ACTION_DOWN, 10f, 10f)
        touch(view, MotionEvent.ACTION_UP, 12f, 11f)
        assertThat(taps).containsExactly("com.b")

        // It fades after being left alone.
        idle(5_000)
        assertThat(view.alpha).isLessThan(1f)
    }

    @Test
    fun `a drag moves it, is not a tap, and the place is kept for next time`() {
        bubble.show("com.a")
        idle()
        val view = views.single()
        val startY = params.y
        touch(view, MotionEvent.ACTION_DOWN, 100f, 100f)
        touch(view, MotionEvent.ACTION_MOVE, 40f, 300f)
        touch(view, MotionEvent.ACTION_UP, 40f, 300f)
        assertThat(taps).isEmpty()
        assertThat(params.y).isEqualTo(startY + 200)
        val movedX = params.x
        assertThat(view.dispatchTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_CANCEL, 0f, 0f, 0))).isFalse()

        bubble.hideNow()
        idle()
        assertThat(views).isEmpty()
        bubble.show("com.a")
        idle()
        assertThat(params.x to params.y).isEqualTo(movedX to startY + 200)
    }

    @Test
    fun `a hide waits out a passing window, and a show in time keeps it up`() {
        bubble.hide()
        idle()
        bubble.show("com.a")
        idle()

        bubble.hide()
        idle(200)
        bubble.show("com.a")
        idle(2_000)
        assertThat(views).hasSize(1)

        bubble.hide()
        idle(1_000)
        assertThat(views).isEmpty()
        bubble.hideNow()
        idle()
    }
}
