package com.anchor.domain

import com.anchor.data.settings.AnchorSettings
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BreathPatternsTest {

    private val box = BreathPattern(4, 4, 4, 4)

    private fun at(seconds: Double, pattern: BreathPattern = box) =
        BreathingGuide.stateAt((seconds * 1000).toLong(), pattern)

    @Test
    fun `box breathing rests with the lungs empty after the out-breath`() {
        assertThat(box.cycleSeconds).isEqualTo(16)
        assertThat(at(13.0).phase).isEqualTo(BreathPhase.REST)
        assertThat(at(13.0).openness).isEqualTo(0f)
        assertThat(at(13.0).secondsLeftInPhase).isEqualTo(3)
        assertThat(at(16.0).phase).isEqualTo(BreathPhase.INHALE)
        assertThat(at(16.0).cycle).isEqualTo(1)
    }

    @Test
    fun `a pattern without holds goes straight from in to out`() {
        val even = BreathPattern(5, 0, 5, 0)
        assertThat(at(4.9, even).phase).isEqualTo(BreathPhase.INHALE)
        assertThat(at(5.0, even).phase).isEqualTo(BreathPhase.EXHALE)
        assertThat(at(5.0, even).openness).isEqualTo(1f)
    }

    @Test
    fun `the exact time left in a phase times its vibration`() {
        assertThat(at(1.25).millisLeftInPhase).isEqualTo(2_750)
        assertThat(at(5.0).millisLeftInPhase).isEqualTo(3_000)
        assertThat(at(9.5).millisLeftInPhase).isEqualTo(2_500)
        assertThat(at(15.0).millisLeftInPhase).isEqualTo(1_000)
    }

    @Test
    fun `the rest is labelled apart from the hold`() {
        assertThat(BreathingGuide.label(BreathPhase.REST)).isEqualTo("Rest")
        assertThat(BreathingGuide.label(BreathPhase.HOLD)).isEqualTo("Hold")
    }

    @Test
    fun `a pattern is described in words, skipping empty phases`() {
        assertThat(BreathingGuide.describe(BreathPattern())).isEqualTo("In for 4, hold for 2, out for 6.")
        assertThat(BreathingGuide.describe(box)).isEqualTo("In for 4, hold for 4, out for 4, rest for 4.")
        assertThat(BreathingGuide.describe(BreathPattern(5, 0, 5, 0))).isEqualTo("In for 5, out for 5.")
    }

    @Test
    fun `a custom pattern is kept within what a person can follow`() {
        val wild = BreathPattern(inhaleSeconds = 0, holdSeconds = -3, exhaleSeconds = 99, restSeconds = 40)
        assertThat(wild.clamped()).isEqualTo(
            BreathPattern(BreathPattern.MIN_BREATH_SECONDS, 0, BreathPattern.MAX_PHASE_SECONDS, BreathPattern.MAX_PHASE_SECONDS)
        )
    }

    @Test
    fun `every preset is a pattern a person can follow`() {
        BreathPreset.entries.forEach { preset ->
            assertThat(preset.pattern.clamped()).isEqualTo(preset.pattern)
            assertThat(preset.label).isNotEmpty()
            assertThat(preset.about).isNotEmpty()
        }
        assertThat(BreathPreset.RELAX_478.pattern).isEqualTo(BreathPattern(4, 7, 8, 0))
    }

    @Test
    fun `settings follow the preset, or the clamped custom pattern`() {
        assertThat(AnchorSettings().breathPattern).isEqualTo(BreathPreset.CALM.pattern)
        assertThat(AnchorSettings(breathPreset = BreathPreset.BOX).breathPattern).isEqualTo(box)
        val custom = AnchorSettings(breathPreset = BreathPreset.CUSTOM, customBreath = BreathPattern(3, 0, 50, 1))
        assertThat(custom.breathPattern).isEqualTo(BreathPattern(3, 0, 15, 1))
        // The custom seconds are ignored while a preset is picked.
        assertThat(custom.copy(breathPreset = BreathPreset.EVEN).breathPattern).isEqualTo(BreathPattern(5, 0, 5, 0))
    }
}
