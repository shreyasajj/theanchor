package com.anchor.domain

/**
 * A breathing pattern, in seconds per phase. The default is a gentle
 * wind-down: a longer exhale than inhale settles the nervous system, and a
 * short hold is easy for someone who has never done this before.
 *
 * @param restSeconds a hold with the lungs empty, after the out-breath, as in
 *   box breathing. Zero for most patterns.
 */
data class BreathPattern(
    val inhaleSeconds: Int = 4,
    val holdSeconds: Int = 2,
    val exhaleSeconds: Int = 6,
    val restSeconds: Int = 0,
) {
    val cycleSeconds: Int get() = inhaleSeconds + holdSeconds + exhaleSeconds + restSeconds
    val cycleMillis: Long get() = cycleSeconds * 1000L

    /** The same pattern with every phase inside the bounds a person can follow. */
    fun clamped(): BreathPattern = BreathPattern(
        inhaleSeconds = inhaleSeconds.coerceIn(MIN_BREATH_SECONDS, MAX_PHASE_SECONDS),
        holdSeconds = holdSeconds.coerceIn(0, MAX_PHASE_SECONDS),
        exhaleSeconds = exhaleSeconds.coerceIn(MIN_BREATH_SECONDS, MAX_PHASE_SECONDS),
        restSeconds = restSeconds.coerceIn(0, MAX_PHASE_SECONDS),
    )

    companion object {
        /** An in- or out-breath shorter than this is not a breath. */
        const val MIN_BREATH_SECONDS = 2
        const val MAX_PHASE_SECONDS = 15
    }
}

/**
 * The ready-made patterns offered in Settings, plus [CUSTOM], whose seconds
 * the user sets.
 */
enum class BreathPreset(val label: String, val pattern: BreathPattern, val about: String) {
    CALM(
        "Calm", BreathPattern(4, 2, 6, 0),
        "The default. A longer out-breath than in-breath slows the heart.",
    ),
    EVEN(
        "Even", BreathPattern(5, 0, 5, 0),
        "No holds, about six breaths a minute. Also called coherent or resonant breathing.",
    ),
    LONG_EXHALE(
        "Long exhale", BreathPattern(4, 0, 8, 0),
        "Out for twice as long as in. Good for winding down at night.",
    ),
    BOX(
        "Box", BreathPattern(4, 4, 4, 4),
        "Four equal sides, with a hold after the out-breath too. Steadying under stress.",
    ),
    RELAX_478(
        "4-7-8", BreathPattern(4, 7, 8, 0),
        "A long hold and a long out-breath. Slow; can be hard at first.",
    ),
    CUSTOM(
        "Custom", BreathPattern(),
        "Set each phase yourself.",
    ),
}

enum class BreathPhase { INHALE, HOLD, EXHALE, REST }

/**
 * @param phase what to do right now
 * @param secondsLeftInPhase counted down, so 4 then 3 then 2 then 1
 * @param millisLeftInPhase the same, exactly, for timing the vibration
 * @param openness 0 at an empty chest, 1 at a full one. Drives the circle.
 * @param cycle which breath this is, from 0
 */
data class BreathState(
    val phase: BreathPhase,
    val secondsLeftInPhase: Int,
    val openness: Float,
    val cycle: Int,
    val millisLeftInPhase: Long,
)

/** Pure breathing arithmetic, so the pacing is unit-testable. */
object BreathingGuide {

    val DURATION_CHOICES_MINUTES = listOf(1, 3, 5, 10)

    fun stateAt(elapsedMillis: Long, pattern: BreathPattern): BreathState {
        val elapsed = elapsedMillis.coerceAtLeast(0)
        val cycle = (elapsed / pattern.cycleMillis).toInt()
        val inCycle = elapsed % pattern.cycleMillis

        val inhaleEnd = pattern.inhaleSeconds * 1000L
        val holdEnd = inhaleEnd + pattern.holdSeconds * 1000L
        val exhaleEnd = holdEnd + pattern.exhaleSeconds * 1000L

        fun state(phase: BreathPhase, endMillis: Long, openness: Float) = BreathState(
            phase = phase,
            secondsLeftInPhase = secondsLeft(endMillis - inCycle),
            openness = openness,
            cycle = cycle,
            millisLeftInPhase = endMillis - inCycle,
        )

        return when {
            inCycle < inhaleEnd -> state(BreathPhase.INHALE, inhaleEnd, inCycle.toFloat() / inhaleEnd)
            inCycle < holdEnd -> state(BreathPhase.HOLD, holdEnd, 1f)
            inCycle < exhaleEnd ->
                state(BreathPhase.EXHALE, exhaleEnd, 1f - (inCycle - holdEnd).toFloat() / (exhaleEnd - holdEnd))
            else -> state(BreathPhase.REST, pattern.cycleMillis, 0f)
        }
    }

    /** Whole seconds still to go, rounded up, so the label never reads zero. */
    private fun secondsLeft(remainingMillis: Long): Int =
        maxOf(1, ((remainingMillis + 999) / 1000).toInt())

    fun label(phase: BreathPhase): String = when (phase) {
        BreathPhase.INHALE -> "Breathe in"
        BreathPhase.HOLD -> "Hold"
        BreathPhase.EXHALE -> "Breathe out"
        BreathPhase.REST -> "Rest"
    }

    /** "In for 4, hold for 2, out for 6." in words a person can follow. */
    fun describe(pattern: BreathPattern): String = buildList {
        add("in for ${pattern.inhaleSeconds}")
        if (pattern.holdSeconds > 0) add("hold for ${pattern.holdSeconds}")
        add("out for ${pattern.exhaleSeconds}")
        if (pattern.restSeconds > 0) add("rest for ${pattern.restSeconds}")
    }.joinToString(", ").replaceFirstChar { it.uppercase() } + "."

    /** Seconds still to sit, floored at zero. */
    fun remainingSeconds(elapsedMillis: Long, totalMinutes: Int): Int {
        val remaining = totalMinutes * 60_000L - elapsedMillis
        if (remaining <= 0) return 0
        return ((remaining + 999) / 1000).toInt()
    }

    fun formatClock(totalSeconds: Int): String =
        "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}

/**
 * Breathing in place of a pause's countdown. It serves the pause only if it
 * lasts at least as long as the countdown would have; a pause with no
 * countdown is served by any length.
 */
object BreathInstead {
    fun covers(satSeconds: Int, pauseSeconds: Int): Boolean = satSeconds >= pauseSeconds

    /** The shortest sit offered that covers the pause, or the longest one. */
    fun minutesFor(pauseSeconds: Int): Int =
        BreathingGuide.DURATION_CHOICES_MINUTES.firstOrNull { it * 60 >= pauseSeconds }
            ?: BreathingGuide.DURATION_CHOICES_MINUTES.last()

    /** "45 seconds", "2 minutes", "1:30". */
    fun describe(seconds: Int): String = when {
        seconds < 60 -> if (seconds == 1) "1 second" else "$seconds seconds"
        seconds % 60 == 0 -> if (seconds == 60) "1 minute" else "${seconds / 60} minutes"
        else -> BreathingGuide.formatClock(seconds)
    }
}
