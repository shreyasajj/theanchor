package com.anchor.domain

import com.anchor.data.ha.FakeHaClient
import com.anchor.data.ha.HaResult
import com.anchor.data.ha.HaStateDto
import com.anchor.data.ha.Presence
import com.anchor.data.location.FakePhoneLocationSource
import com.anchor.data.settings.AnchorSettings
import com.anchor.integration.MovableClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

class EveningPresenceTest {

    private val clock = MovableClock().apply { at("2026-12-04T21:00") }
    private val rechecks = mutableListOf<Long>()

    /** Home Assistant's answer, changed as the test walks in and out. */
    private var where: HaResult = HaResult.Ok(HaStateDto("e", "home", emptyMap()))
    private val client = object : FakeHaClient(emptyMap()) {
        override suspend fun fetchState(baseUrl: String, token: String, entityId: String) = where
    }

    private val presence = EveningPresence(
        PresenceResolver(client, FakePhoneLocationSource()),
        AnchorDate(clock),
    ) { rechecks += it }

    private var settings = AnchorSettings(
        haBaseUrl = "http://ha.local:8123",
        haToken = "t",
        haDeviceTrackerEntityId = "device_tracker.pixel",
        eveningPromptOnItsOwn = true,
    )

    private fun home() { where = HaResult.Ok(HaStateDto("e", "home", emptyMap())) }
    private fun away() { where = HaResult.Ok(HaStateDto("e", "not_home", emptyMap())) }
    private fun minutes(n: Long) = clock.plusSeconds(n * 60)

    @Test
    fun `home counts only after the grace, and a check is set for when it ends`() = runTest {
        val arrived = clock.millis()
        assertThat(presence.resolve(settings)).isEqualTo(Presence.OUT_OF_SCOPE)
        assertThat(rechecks).containsExactly(arrived + 10 * 60_000L)

        minutes(9)
        assertThat(presence.resolve(settings)).isEqualTo(Presence.OUT_OF_SCOPE)
        minutes(1)
        assertThat(presence.resolve(settings)).isEqualTo(Presence.IN_SCOPE)
        // One arrival, one check.
        assertThat(rechecks).hasSize(1)
    }

    @Test
    fun `leaving starts the grace over`() = runTest {
        presence.resolve(settings)
        minutes(15)
        assertThat(presence.resolve(settings)).isEqualTo(Presence.IN_SCOPE)

        away()
        assertThat(presence.isAway(settings)).isTrue()
        home()
        minutes(1)
        assertThat(presence.isAway(settings)).isFalse()
        assertThat(presence.resolve(settings)).isEqualTo(Presence.OUT_OF_SCOPE)
        assertThat(rechecks).hasSize(2)
    }

    @Test
    fun `not knowing is neither arriving nor leaving`() = runTest {
        presence.resolve(settings)
        minutes(5)
        where = HaResult.Unavailable
        assertThat(presence.resolve(settings)).isEqualTo(Presence.UNKNOWN)
        assertThat(presence.isAway(settings)).isFalse()
        home()
        minutes(5)
        assertThat(presence.resolve(settings)).isEqualTo(Presence.IN_SCOPE)
    }

    @Test
    fun `a new night is a new arrival`() = runTest {
        presence.resolve(settings)
        minutes(24 * 60)
        assertThat(presence.resolve(settings)).isEqualTo(Presence.OUT_OF_SCOPE)
        assertThat(rechecks).hasSize(2)
    }

    @Test
    fun `no grace counts home at once, and sets no check`() = runTest {
        settings = settings.copy(eveningArrivalGraceMinutes = 0)
        assertThat(presence.resolve(settings)).isEqualTo(Presence.IN_SCOPE)
        assertThat(rechecks).isEmpty()
    }

    @Test
    fun `with nothing raised on its own there is nothing to wake for`() = runTest {
        settings = settings.copy(eveningPromptOnItsOwn = false)
        presence.resolve(settings)
        assertThat(rechecks).isEmpty()

        // The sit is raised on its own too.
        away(); presence.isAway(settings); home()
        presence.resolve(settings.copy(eveningSitRequired = true))
        assertThat(rechecks).hasSize(1)
    }
}
