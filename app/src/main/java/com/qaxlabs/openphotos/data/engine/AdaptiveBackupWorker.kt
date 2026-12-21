package com.qaxlabs.openphotos.data.engine

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * WorkManager worker executing adaptive background backup tasks.
 */
@HiltWorker
class AdaptiveBackupWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val scheduler: AdaptiveUploadScheduler,
) : CoroutineWorker(context, params) {

    companion object {
        private const val TAG = "AdaptiveBackupWorker"
        const val WORK_NAME = "openphotos_adaptive_backup_work"
        const val KEY_BYPASS_WIFI_ONLY = "bypass_wifi_only"
        private const val CHANNEL_ID = "openphotos_backup_channel"
        private const val NOTIFICATION_ID = 4102
    }

    override suspend fun doWork(): Result {
        val bypassWifiOnly = inputData.getBoolean(KEY_BYPASS_WIFI_ONLY, false)
        Log.i(TAG, "AdaptiveBackupWorker triggered (bypassWifiOnly=$bypassWifiOnly).")
        runCatching { setForeground(createForegroundInfo()) }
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

    private fun createForegroundInfo(): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager != null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Telegram Vault Backup",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Shows progress while backing up photos and videos"
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }

        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setContentTitle("Backing up to Telegram Vault")
            .setContentText("Uploading photos and videos safely…")
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setOngoing(true)
            .setSilent(true)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }
}
