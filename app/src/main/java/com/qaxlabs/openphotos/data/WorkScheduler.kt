package com.qaxlabs.openphotos.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.qaxlabs.openphotos.data.engine.AdaptiveBackupWorker
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class WorkScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val workManager get() = WorkManager.getInstance(context)

    fun scheduleImmediate(bypassWifiOnly: Boolean = false) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = OneTimeWorkRequestBuilder<AdaptiveBackupWorker>()
            .setConstraints(constraints)
            .setInputData(workDataOf(AdaptiveBackupWorker.KEY_BYPASS_WIFI_ONLY to bypassWifiOnly))
            .build()

        workManager.enqueueUniqueWork(
            AdaptiveBackupWorker.WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    /**
     * Schedules a delayed retry (e.g. after a Telegram FLOOD_WAIT cooldown expires)
     * so large queues automatically resume without manual intervention.
     */
    fun scheduleDelayed(delaySeconds: Long, bypassWifiOnly: Boolean = false) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = OneTimeWorkRequestBuilder<AdaptiveBackupWorker>()
            .setConstraints(constraints)
            .setInitialDelay(delaySeconds.coerceAtLeast(5L), TimeUnit.SECONDS)
            .setInputData(workDataOf(AdaptiveBackupWorker.KEY_BYPASS_WIFI_ONLY to bypassWifiOnly))
            .build()

        workManager.enqueueUniqueWork(
            AdaptiveBackupWorker.WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    fun schedule() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = PeriodicWorkRequestBuilder<MediaWatcherWorker>(
            repeatInterval = 15,
            repeatIntervalTimeUnit = TimeUnit.MINUTES,
        )
            .setConstraints(constraints)
            .build()

        workManager.enqueueUniquePeriodicWork(
            MediaWatcherWorker.WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    fun cancel() {
        workManager.cancelUniqueWork(MediaWatcherWorker.WORK_NAME)
        workManager.cancelUniqueWork(AdaptiveBackupWorker.WORK_NAME)
    }
}
