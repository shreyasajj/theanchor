package com.anchor.ui.lock

import android.content.Context
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class LockRelaunchTest {

    @Test
    fun `a lock escaped with the screen on comes straight back`() {
        assertThat(LockRelaunch.shouldReassert(lockActive = true, finishing = false, screenOn = true)).isTrue()
    }

    @Test
    fun `the screen going off is let be, so it can sleep`() {
        assertThat(LockRelaunch.shouldReassert(lockActive = true, finishing = false, screenOn = false)).isFalse()
    }

    @Test
    fun `an answered or ended lock is never brought back`() {
        assertThat(LockRelaunch.shouldReassert(lockActive = false, finishing = false, screenOn = true)).isFalse()
        assertThat(LockRelaunch.shouldReassert(lockActive = true, finishing = true, screenOn = true)).isFalse()
    }

    @Test
    fun `the screen state comes from the power manager`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val power = shadowOf(context.getSystemService(PowerManager::class.java))
        power.setIsInteractive(true)
        assertThat(LockRelaunch.screenOn(context)).isTrue()
        power.setIsInteractive(false)
        assertThat(LockRelaunch.screenOn(context)).isFalse()
    }
}
