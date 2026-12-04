package com.anchor.domain

import app.cash.turbine.test
import com.anchor.data.ha.OverrideStatus
import com.anchor.data.settings.AnchorSettings
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

class OverridePollerTest {

    private val on = AnchorSettings(killSwitchEnabled = true, killSwitchEntityId = "input_boolean.x")

    @Test
    fun `a disabled kill switch is never asked`() = runTest {
        var calls = 0
        OverridePoller.statuses(MutableStateFlow(AnchorSettings()), MutableStateFlow(true), { calls++; OverrideStatus.ACTIVE })
            .test {
                assertThat(awaitItem()).isEqualTo(OverrideStatus.INACTIVE)
                advanceTimeBy(60 * 60_000L)
                expectNoEvents()
            }
        assertThat(calls).isEqualTo(0)
    }

    @Test
    fun `it asks every interval while the screen is on, and emits only changes`() = runTest {
        var calls = 0
        var answer = OverrideStatus.INACTIVE
        OverridePoller.statuses(MutableStateFlow(on), MutableStateFlow(true), { calls++; answer }, intervalMillis = 1_000)
            .test {
                assertThat(awaitItem()).isEqualTo(OverrideStatus.INACTIVE)
                advanceTimeBy(1_001)
                assertThat(calls).isEqualTo(2)
                expectNoEvents()
                answer = OverrideStatus.ACTIVE
                advanceTimeBy(1_000)
                assertThat(awaitItem()).isEqualTo(OverrideStatus.ACTIVE)
            }
    }

    @Test
    fun `nothing is asked with the screen off, and once as it comes on`() = runTest {
        var calls = 0
        val screen = MutableStateFlow(false)
        OverridePoller.statuses(MutableStateFlow(on), screen, { calls++; OverrideStatus.UNKNOWN }, intervalMillis = 1_000)
            .test {
                advanceTimeBy(10_000)
                expectNoEvents()
                assertThat(calls).isEqualTo(0)
                screen.value = true
                assertThat(awaitItem()).isEqualTo(OverrideStatus.UNKNOWN)
                assertThat(calls).isEqualTo(1)
                screen.value = false
                runCurrent()
                advanceTimeBy(10_000)
                assertThat(calls).isEqualTo(1)
            }
    }

    @Test
    fun `an unrelated settings edit does not ask again, a kill switch edit does`() = runTest {
        var calls = 0
        val settings = MutableStateFlow(on)
        OverridePoller.statuses(settings, MutableStateFlow(true), { calls++; OverrideStatus.INACTIVE })
            .test {
                awaitItem()
                settings.value = on.copy(joplinToken = "t")
                runCurrent()
                assertThat(calls).isEqualTo(1)
                settings.value = on.copy(killSwitchOverrideState = "off")
                runCurrent()
                assertThat(calls).isEqualTo(2)
                expectNoEvents()
            }
    }
}
