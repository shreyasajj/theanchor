package com.anchor.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.anchor.data.settings.SettingsRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Alarms and foreground services do not survive a reboot, nor an update
 * replacing the app; re-establish both, and the update check.
 */
@AndroidEntryPoint
class BootReceiver : BroadcastReceiver() {

    @Inject lateinit var scheduler: MorningAlarmScheduler
    @Inject lateinit var settingsRepository: SettingsRepository

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in HANDLED) return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try {
                scheduler.schedule(settingsRepository.current())
                AnchorForegroundService.start(context)
                runCatching { UpdateWorker.schedule(context) }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        val HANDLED = setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)
    }
}
