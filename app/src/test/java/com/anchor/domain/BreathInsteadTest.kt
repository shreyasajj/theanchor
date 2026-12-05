package com.anchor.domain

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BreathInsteadTest {

    @Test
    fun `a sit serves the pause only if it lasts as long`() {
        assertThat(BreathInstead.covers(satSeconds = 29, pauseSeconds = 30)).isFalse()
        assertThat(BreathInstead.covers(satSeconds = 30, pauseSeconds = 30)).isTrue()
    }

    @Test
    fun `with no countdown any length serves`() {
        assertThat(BreathInstead.covers(satSeconds = 0, pauseSeconds = 0)).isTrue()
    }

    @Test
    fun `the sit offered first is the shortest that covers the pause`() {
        assertThat(BreathInstead.minutesFor(0)).isEqualTo(1)
        assertThat(BreathInstead.minutesFor(60)).isEqualTo(1)
        assertThat(BreathInstead.minutesFor(61)).isEqualTo(3)
        assertThat(BreathInstead.minutesFor(600)).isEqualTo(10)
        // Longer than any sit: the longest, which then cannot open the app.
        assertThat(BreathInstead.minutesFor(900)).isEqualTo(10)
    }

    @Test
    fun `lengths are said the way a person would`() {
        assertThat(BreathInstead.describe(1)).isEqualTo("1 second")
        assertThat(BreathInstead.describe(45)).isEqualTo("45 seconds")
        assertThat(BreathInstead.describe(60)).isEqualTo("1 minute")
        assertThat(BreathInstead.describe(180)).isEqualTo("3 minutes")
        assertThat(BreathInstead.describe(90)).isEqualTo("1:30")
    }
}
