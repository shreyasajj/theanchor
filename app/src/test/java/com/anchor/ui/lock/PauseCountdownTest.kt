package com.anchor.ui.lock

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PauseCountdownTest {

    private var now = 10_000L
    private val clock = { now }

    @Test
    fun `it counts down from when it started`() {
        val c = PauseCountdown(clock)
        assertThat(c.remaining(5)).isEqualTo(5)
        now += 3_000
        assertThat(c.remaining(5)).isEqualTo(2)
        now += 5_000
        assertThat(c.remaining(5)).isEqualTo(0)
    }

    @Test
    fun `walking away and coming back starts the whole wait over`() {
        val c = PauseCountdown(clock)
        now += 4_000
        c.left()
        now += 60_000
        assertThat(c.returned()).isTrue()
        assertThat(c.remaining(5)).isEqualTo(5)
        assertThat(c.startedAt).isEqualTo(now)
    }

    @Test
    fun `a wait that ran out while away is not served`() {
        val c = PauseCountdown(clock)
        now += 6_000
        assertThat(c.remaining(5)).isEqualTo(0)
        c.left()
        now += 1_000
        c.returned()
        assertThat(c.remaining(5)).isEqualTo(5)
    }

    @Test
    fun `starting without leaving keeps the count`() {
        val c = PauseCountdown(clock)
        now += 2_000
        assertThat(c.returned()).isFalse()
        assertThat(c.remaining(5)).isEqualTo(3)
        // Only once per walk away.
        c.left()
        assertThat(c.returned()).isTrue()
        assertThat(c.returned()).isFalse()
    }

    @Test
    fun `a recreated screen carries on from where it was`() {
        val c = PauseCountdown(clock, startedAt = now - 4_000)
        assertThat(c.remaining(5)).isEqualTo(1)
    }
}
