package com.anchor.service

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.anchor.data.update.AppUpdater
import com.anchor.data.update.UpdateOutcome
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit

/**
 * One update check. WorkManager runs it about twice a day on an unmetered
 * network with the battery not low, so it costs next to nothing, and retries
 * with backoff when GitHub is unreachable or a lock is up.
 */
class UpdateWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Deps {
        fun appUpdater(): AppUpdater
    }

    override suspend fun doWork(): Result {
        val updater = EntryPointAccessors.fromApplication(applicationContext, Deps::class.java).appUpdater()
        val manual = inputData.getBoolean(KEY_MANUAL, false)
        return when (updater.run(manual)) {
            UpdateOutcome.DONE -> Result.success()
            // A tap on "Check now" reports once and is done; the schedule retries.
            UpdateOutcome.RETRY -> if (manual || runAttemptCount >= MAX_RETRIES) Result.success() else Result.retry()
        }
    }

    companion object {
        const val PERIODIC_NAME = "anchor-update-check"
        const val NOW_NAME = "anchor-update-check-now"
        const val KEY_MANUAL = "manual"
        const val MAX_RETRIES = 3
        const val INTERVAL_HOURS = 12L

        /** Keeps the twice-daily check in place; safe to call on every start. */
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<UpdateWorker>(INTERVAL_HOURS, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.UNMETERED)
                        .setRequiresBatteryNotLow(true)
                        .build()
                )
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(PERIODIC_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        /** "Check now": any network will do, and auto-update may be off. */
        fun checkNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<UpdateWorker>()
                .setInputData(workDataOf(KEY_MANUAL to true))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NOW_NAME, ExistingWorkPolicy.REPLACE, request)
        }
    }
}
