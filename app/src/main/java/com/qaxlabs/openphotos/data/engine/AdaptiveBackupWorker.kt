package com.qaxlabs.openphotos.data.engine

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * WorkManager worker executing adaptive background backup tasks as a DataSync foreground service.
 */
@HiltWorker
class AdaptiveBackupWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val scheduler: AdaptiveUploadScheduler,
    private val notificationHelper: BackupNotificationHelper,
) : CoroutineWorker(context, params) {

    companion object {
        private const val TAG = "AdaptiveBackupWorker"
        const val WORK_NAME = "openphotos_adaptive_backup_work"
        const val KEY_BYPASS_WIFI_ONLY = "bypass_wifi_only"
    }

    override suspend fun doWork(): Result {
        val bypassWifiOnly = inputData.getBoolean(KEY_BYPASS_WIFI_ONLY, false)
        Log.i(TAG, "AdaptiveBackupWorker triggered (bypassWifiOnly=$bypassWifiOnly).")
        runCatching { setForeground(notificationHelper.createForegroundInfo()) }
            .onFailure { Log.d(TAG, "Foreground service promotion skipped: ${it.message}") }
        return try {
            val executedCount = scheduler.executePendingTasks(bypassWifiOnly = bypassWifiOnly)
            Log.i(TAG, "AdaptiveBackupWorker executed $executedCount tasks.")
            Result.success()
        } catch (e: Exception) {
            Log.e(TAG, "AdaptiveBackupWorker encountered error: ${e.message}", e)
            Result.retry()
        }
    }
}
