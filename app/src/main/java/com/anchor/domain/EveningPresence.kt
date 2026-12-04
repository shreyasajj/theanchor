package com.anchor.domain

import com.anchor.data.db.Phase
import com.anchor.data.ha.Presence
import com.anchor.data.settings.AnchorSettings
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/** Asks the evening gates again at a given moment, with no app involved. */
fun interface EveningRecheck {
    fun at(atMillis: Long)
}

/**
 * Where you are, as the evening's rules see it. Walking in the door is not
 * the moment to be asked: home counts only once the evening has seen you
 * there for [AnchorSettings.eveningArrivalGraceMinutes]. Until then you are
 * treated as away, so a blocked app gets the short wait and nothing is
 * raised. A one-off check is set for the end of the grace, so the questions
 * or the sit come then even if the phone is not touched.
 *
 * The grace runs from the first time this evening finds you home, so being
 * home when the window opens also waits it out. Leaving, as far as anything
 * asks, starts it over. Unknown changes nothing: it is not an arrival, and
 * not proof of leaving either.
 *
 * Kept in memory. Losing it (the process restarting) only restarts the
 * grace, which errs on the side of not trapping you.
 */
@Singleton
class EveningPresence @Inject constructor(
    private val presence: PresenceResolver,
    private val anchorDate: AnchorDate,
    private val recheck: EveningRecheck,
) {
    private data class Arrival(val night: String, val atMillis: Long)

    private val arrival = AtomicReference<Arrival?>(null)

    /** [Presence.IN_SCOPE] only once the arrival grace has passed. */
    suspend fun resolve(settings: AnchorSettings): Presence {
        val raw = observe(settings)
        if (raw != Presence.IN_SCOPE) return raw
        val arrivedAt = arrival.get()?.atMillis ?: return raw
        val settled = anchorDate.nowMillis() - arrivedAt >= graceMillis(settings)
        return if (settled) Presence.IN_SCOPE else Presence.OUT_OF_SCOPE
    }

    /** Whether you are known to be away, ignoring the grace. */
    suspend fun isAway(settings: AnchorSettings): Boolean = observe(settings) == Presence.OUT_OF_SCOPE

    private suspend fun observe(settings: AnchorSettings): Presence {
        val raw = presence.resolve(settings, Phase.EVENING)
        when (raw) {
            Presence.IN_SCOPE -> arrived(settings)
            Presence.OUT_OF_SCOPE -> arrival.set(null)
            Presence.UNKNOWN -> Unit
        }
        return raw
    }

    private fun arrived(settings: AnchorSettings) {
        val night = anchorDate.eveningAnchorDate(settings.eveningEndMinute)
        val now = anchorDate.nowMillis()
        val fresh = Arrival(night, now)
        val before = arrival.getAndUpdate { if (it?.night == night) it else fresh }
        if (before?.night == night) return
        // Only worth waking for when something would be raised on its own.
        val grace = graceMillis(settings)
        if (grace > 0 && (settings.eveningSitRequired || settings.eveningPromptOnItsOwn)) recheck.at(now + grace)
    }

    private fun graceMillis(settings: AnchorSettings): Long =
        settings.eveningArrivalGraceMinutes.coerceAtLeast(0) * 60_000L
}
