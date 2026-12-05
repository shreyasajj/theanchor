package com.anchor.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import com.anchor.testing.ComponentTest
import com.anchor.ui.theme.AnchorAmber
import com.anchor.ui.theme.AnchorSage
import com.anchor.ui.theme.AnchorTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** The plant as drawn: sage while it grows, amber once it buds and flowers. */
@RunWith(RobolectricTestRunner::class)
@Category(ComponentTest::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StreakPlantComponentTest {

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private var days by mutableIntStateOf(0)

    /** How many of the plant's pixels are [color], label left out. */
    private fun pixels(color: Int): Int {
        rule.waitForIdle()
        val view = rule.activity.window.decorView
        val frame = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(frame))
        val box = rule.onNodeWithContentDescription("streak's plant", substring = true).fetchSemanticsNode().boundsInWindow
        var count = 0
        for (x in box.left.toInt() until box.right.toInt()) {
            for (y in box.top.toInt() until box.bottom.toInt()) {
                if (frame.getPixel(x, y) == color) count++
            }
        }
        return count
    }

    @Test
    fun `the plant grows, then buds and flowers`() {
        rule.setContent {
            AnchorTheme { StreakPlant(days, "$days days", Modifier.background(MaterialTheme.colorScheme.background)) }
        }
        val sage = AnchorSage.toArgb()
        val amber = AnchorAmber.toArgb()

        val seed = pixels(sage)
        assertThat(seed).isGreaterThan(0)
        assertThat(pixels(amber)).isEqualTo(0)

        days = 7
        rule.onNodeWithText("7 days").assertExists()
        assertThat(pixels(sage)).isGreaterThan(seed)
        assertThat(pixels(amber)).isEqualTo(0)

        days = 14
        rule.onNodeWithContentDescription("Your streak's plant, in bud").assertExists()
        assertThat(pixels(amber)).isGreaterThan(0)

        days = 30
        rule.onNodeWithContentDescription("Your streak's plant, in flower").assertExists()
        assertThat(pixels(amber)).isGreaterThan(50)
    }
}
