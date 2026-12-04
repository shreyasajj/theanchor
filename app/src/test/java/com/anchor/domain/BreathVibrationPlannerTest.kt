package com.anchor.domain

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BreathVibrationPlannerTest {

    private fun plan(style: VibrationStyle, millis: Long, amplitude: Boolean = true) =
        BreathVibrationPlanner.plan(style, millis, amplitude)

    @Test
    fun `every style lasts exactly the phase, so the next starts on a still motor`() {
        for (style in VibrationStyle.entries - VibrationStyle.SILENT) {
            for (millis in listOf(150L, 999L, 4_000L, 6_250L)) {
                for (amplitude in listOf(true, false)) {
                    val p = plan(style, millis, amplitude)
                    assertThat(p.totalMillis).isEqualTo(millis)
                    assertThat(p.timings.size).isEqualTo(p.amplitudes.size)
                    assertThat(p.isSilent).isFalse()
                    assertThat(p.amplitudes.all { it in 0..255 }).isTrue()
                }
            }
        }
    }

    @Test
    fun `silent and too-short phases play nothing`() {
        assertThat(plan(VibrationStyle.SILENT, 4_000)).isEqualTo(VibrationPlan.NONE)
        assertThat(plan(VibrationStyle.PULSE, BreathVibrationPlanner.MIN_PHASE_MILLIS - 1)).isEqualTo(VibrationPlan.NONE)
        assertThat(VibrationPlan.NONE.isSilent).isTrue()
    }

    @Test
    fun `a rising swell grows and a fading one shrinks`() {
        val up = plan(VibrationStyle.SWELL_UP, 4_000).amplitudes
        val down = plan(VibrationStyle.SWELL_DOWN, 4_000).amplitudes
        assertThat(up.first()).isLessThan(up.last())
        assertThat(down.first()).isGreaterThan(down.last())
        assertThat(up.toList()).isInOrder()
        assertThat(down.toList().reversed()).isInOrder()
    }

    @Test
    fun `without amplitude control the swell is drawn with tap length`() {
        val up = plan(VibrationStyle.SWELL_UP, 4_000, amplitude = false)
        val onTimes = up.timings.filterIndexed { i, _ -> up.amplitudes[i] > 0 }
        assertThat(onTimes.first()).isLessThan(onTimes.last())
        val down = plan(VibrationStyle.SWELL_DOWN, 4_000, amplitude = false)
        val downOn = down.timings.filterIndexed { i, _ -> down.amplitudes[i] > 0 }
        assertThat(downOn.first()).isGreaterThan(downOn.last())
    }

    @Test
    fun `a single-step swell still buzzes`() {
        assertThat(plan(VibrationStyle.SWELL_UP, 150).isSilent).isFalse()
        assertThat(plan(VibrationStyle.SWELL_DOWN, 400, amplitude = false).isSilent).isFalse()
    }

    @Test
    fun `pulse taps once a second and the heartbeat twice`() {
        fun taps(p: VibrationPlan) = p.amplitudes.count { it > 0 }
        assertThat(taps(plan(VibrationStyle.PULSE, 6_000))).isEqualTo(6)
        assertThat(taps(plan(VibrationStyle.DOUBLE_TAP, 6_000))).isEqualTo(12)
    }

    @Test
    fun `the hum is one even buzz, full strength without amplitude control`() {
        assertThat(plan(VibrationStyle.HUM, 3_000).amplitudes.toList()).containsExactly(70)
        assertThat(plan(VibrationStyle.HUM, 3_000, amplitude = false).amplitudes.toList()).containsExactly(200)
    }

    @Test
    fun `the finish is three taps`() {
        val done = BreathVibrationPlanner.finished()
        assertThat(done.amplitudes.count { it > 0 }).isEqualTo(3)
    }

    @Test
    fun `each phase gets its own style, and the holds share one`() {
        val v = BreathVibrations(VibrationStyle.HUM, VibrationStyle.PULSE, VibrationStyle.DOUBLE_TAP)
        assertThat(v.forPhase(BreathPhase.INHALE)).isEqualTo(VibrationStyle.HUM)
        assertThat(v.forPhase(BreathPhase.EXHALE)).isEqualTo(VibrationStyle.DOUBLE_TAP)
        assertThat(v.forPhase(BreathPhase.HOLD)).isEqualTo(VibrationStyle.PULSE)
        assertThat(v.forPhase(BreathPhase.REST)).isEqualTo(VibrationStyle.PULSE)
    }

    @Test
    fun `the default feels different breathing in and breathing out`() {
        val d = BreathVibrations()
        assertThat(d.inhale).isNotEqualTo(d.exhale)
        assertThat(d.inhale).isNotEqualTo(VibrationStyle.SILENT)
        assertThat(d.exhale).isNotEqualTo(VibrationStyle.SILENT)
    }

    @Test
    fun `plans compare by content`() {
        val a = plan(VibrationStyle.PULSE, 2_000)
        val b = plan(VibrationStyle.PULSE, 2_000)
        assertThat(a).isEqualTo(b)
        assertThat(a.hashCode()).isEqualTo(b.hashCode())
        assertThat(a).isNotEqualTo(plan(VibrationStyle.PULSE, 3_000))
        assertThat(a.equals("pulse")).isFalse()
        VibrationStyle.entries.forEach { assertThat(it.about).isNotEmpty() }
    }
}
