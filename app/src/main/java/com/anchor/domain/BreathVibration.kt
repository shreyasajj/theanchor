package com.anchor.domain

/**
 * How a phase of the breath feels in the hand. Each style lasts the whole
 * phase rather than marking only its start, so with eyes closed there is
 * always something saying "still breathing out" rather than one buzz to wait
 * for.
 */
enum class VibrationStyle(val label: String, val about: String) {
    SWELL_UP("Rising swell", "A smooth buzz that grows stronger, like filling up."),
    SWELL_DOWN("Fading swell", "A smooth buzz that grows softer, like letting go."),
    PULSE("Slow pulse", "One firm tap every second."),
    DOUBLE_TAP("Heartbeat", "Two quick taps every second."),
    HUM("Steady hum", "A soft, even buzz the whole time."),
    SILENT("Silent", "Nothing. The stillness is the cue."),
}

/** Which style goes with which phase. The two holds share one. */
data class BreathVibrations(
    val inhale: VibrationStyle = VibrationStyle.SWELL_UP,
    val hold: VibrationStyle = VibrationStyle.SILENT,
    val exhale: VibrationStyle = VibrationStyle.PULSE,
) {
    fun forPhase(phase: BreathPhase): VibrationStyle = when (phase) {
        BreathPhase.INHALE -> inhale
        BreathPhase.EXHALE -> exhale
        BreathPhase.HOLD, BreathPhase.REST -> hold
    }
}

/**
 * A one-shot waveform: [timings] in milliseconds, each with the matching
 * [amplitudes] entry, 0 for off and 1..255 for on. Shaped for
 * VibrationEffect.createWaveform(timings, amplitudes, -1).
 */
data class VibrationPlan(val timings: LongArray, val amplitudes: IntArray) {
    val totalMillis: Long get() = timings.sum()
    val isSilent: Boolean get() = amplitudes.all { it == 0 }

    override fun equals(other: Any?): Boolean =
        other is VibrationPlan && timings.contentEquals(other.timings) && amplitudes.contentEquals(other.amplitudes)

    override fun hashCode(): Int = 31 * timings.contentHashCode() + amplitudes.contentHashCode()

    companion object {
        val NONE = VibrationPlan(LongArray(0), IntArray(0))
    }
}

/**
 * Pure waveform arithmetic, so each style can be tested without a motor.
 *
 * A plan never runs past the phase it was made for: it is cut to exactly
 * [plan]'s duration, so the next phase's pattern starts on a still motor.
 * On a phone without amplitude control every non-zero amplitude is full
 * strength, so the swells are drawn with how long each tap lasts instead.
 */
object BreathVibrationPlanner {

    /** Below this a phase is too short to feel anything but a blur. */
    const val MIN_PHASE_MILLIS = 150L

    private const val STEP_MILLIS = 100L
    private const val SWELL_LOW = 30
    private const val SWELL_HIGH = 255
    private const val TAP = 200
    private const val HUM = 70

    fun plan(style: VibrationStyle, durationMillis: Long, amplitudeControl: Boolean): VibrationPlan {
        if (style == VibrationStyle.SILENT || durationMillis < MIN_PHASE_MILLIS) return VibrationPlan.NONE
        val segments: List<Pair<Long, Int>> = when (style) {
            VibrationStyle.SWELL_UP -> swell(durationMillis, rising = true, amplitudeControl)
            VibrationStyle.SWELL_DOWN -> swell(durationMillis, rising = false, amplitudeControl)
            VibrationStyle.PULSE -> repeatEverySecond(durationMillis, listOf(150L to TAP, 850L to 0))
            VibrationStyle.DOUBLE_TAP ->
                repeatEverySecond(durationMillis, listOf(70L to TAP, 110L to 0, 70L to TAP, 750L to 0))
            VibrationStyle.HUM -> listOf(durationMillis to if (amplitudeControl) HUM else TAP)
            VibrationStyle.SILENT -> emptyList()
        }
        return cut(segments, durationMillis)
    }

    /** Three short taps: the sit is over. Distinct from every phase style. */
    fun finished(): VibrationPlan = VibrationPlan(
        timings = longArrayOf(90, 120, 90, 120, 260),
        amplitudes = intArrayOf(255, 0, 255, 0, 255),
    )

    private fun swell(durationMillis: Long, rising: Boolean, amplitudeControl: Boolean): List<Pair<Long, Int>> {
        val steps = (durationMillis / STEP_MILLIS).coerceAtLeast(1)
        return if (amplitudeControl) {
            (0 until steps).map { i ->
                val f = if (steps == 1L) 1f else i.toFloat() / (steps - 1)
                val level = if (rising) f else 1f - f
                STEP_MILLIS to (SWELL_LOW + (SWELL_HIGH - SWELL_LOW) * level).toInt()
            }
        } else {
            // Half-second slots whose tap lengthens (or shortens) through the phase.
            val slots = (durationMillis / 500).coerceAtLeast(1)
            (0 until slots).flatMap { i ->
                val f = if (slots == 1L) 1f else i.toFloat() / (slots - 1)
                val on = (60 + 380 * (if (rising) f else 1f - f)).toLong()
                listOf(on to TAP, (500 - on) to 0)
            }
        }
    }

    private fun repeatEverySecond(durationMillis: Long, beat: List<Pair<Long, Int>>): List<Pair<Long, Int>> {
        val beats = (durationMillis + 999) / 1000
        return (0 until beats).flatMap { beat }
    }

    /** Trims to [durationMillis], padding with silence if short. */
    private fun cut(segments: List<Pair<Long, Int>>, durationMillis: Long): VibrationPlan {
        val timings = mutableListOf<Long>()
        val amplitudes = mutableListOf<Int>()
        var used = 0L
        for ((millis, amplitude) in segments) {
            if (used >= durationMillis) break
            val take = minOf(millis, durationMillis - used)
            timings += take
            amplitudes += amplitude
            used += take
        }
        if (used < durationMillis) {
            timings += durationMillis - used
            amplitudes += 0
        }
        return VibrationPlan(timings.toLongArray(), amplitudes.toIntArray())
    }
}
