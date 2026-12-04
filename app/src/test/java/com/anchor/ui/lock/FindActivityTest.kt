package com.anchor.ui.lock

import android.app.Application
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

/** The sit's dimming needs the window, found through any wrappers around it. */
@RunWith(RobolectricTestRunner::class)
class FindActivityTest {

    @Test
    fun `the activity is found through wrappers, and there is none behind the application`() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        assertThat(ContextWrapper(ContextWrapper(activity)).findActivity()).isSameInstanceAs(activity)
        assertThat(ApplicationProvider.getApplicationContext<Application>().findActivity()).isNull()
    }
}
