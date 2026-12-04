package com.anchor.domain

import com.anchor.data.ha.OverrideStatus
import com.anchor.data.settings.AnchorSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow

/**
 * The override status for the status notification, polled only when it can
 * matter. Blocking decisions never read this: they ask the kill switch at
 * the moment of blocking.
 *
 * It used to ask Home Assistant every minute around the clock and re-post the
 * notification each time, kill switch on or off, screen on or off. Now:
 * nothing at all while the kill switch is off; nothing while the screen is
 * off (no one can read the notification); one check as the screen comes on;
 * then one every [intervalMillis]. Only a change is emitted.
 */
object OverridePoller {
    const val INTERVAL_MILLIS = 5 * 60_000L

    fun statuses(
        settings: Flow<AnchorSettings>,
        screenOn: Flow<Boolean>,
        check: suspend (AnchorSettings) -> OverrideStatus,
        intervalMillis: Long = INTERVAL_MILLIS,
    ): Flow<OverrideStatus> {
        // Only what the check depends on; any other settings edit is no reason to ask again.
        val killSwitch = settings.distinctUntilChangedBy(::killSwitchKey)
        return combine(killSwitch, screenOn.distinctUntilChanged()) { config, on -> config to on }
            .flatMapLatest { (config, on) ->
                when {
                    !config.killSwitchEnabled -> flow { emit(OverrideStatus.INACTIVE) }
                    !on -> flow { }
                    else -> flow {
                        while (true) {
                            emit(check(config))
                            delay(intervalMillis)
                        }
                    }
                }
            }
            .distinctUntilChanged()
    }

    /** The parts the kill switch reads: equal keys need no new check. */
    private fun killSwitchKey(settings: AnchorSettings) = listOf(
        settings.killSwitchEnabled, settings.killSwitchEntityId, settings.killSwitchOverrideState,
        settings.killSwitchFailOpenOnOutage, settings.haBaseUrl, settings.haToken,
    )
}
