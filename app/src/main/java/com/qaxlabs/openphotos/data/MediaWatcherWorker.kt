package com.qaxlabs.openphotos.data

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.qaxlabs.openphotos.data.engine.AdaptiveUploadScheduler
import com.qaxlabs.openphotos.data.engine.ContinuousBackupEngine
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * WorkManager [CoroutineWorker] that runs periodic media discovery and
 * feeds new camera roll photos/videos into [ContinuousBackupEngine] and
 * [AdaptiveUploadScheduler].
 */
@HiltWorker
class MediaWatcherWorker @AssistedInject constructor(
    @Assisted private val context: Context,
    @Assisted workerParams: WorkerParameters,
    private val backupPreferences: BackupPreferences,
    private val authRepository: TelegramAuthRepository,
    private val continuousBackupEngine: ContinuousBackupEngine,
    private val adaptiveUploadScheduler: AdaptiveUploadScheduler,
) : CoroutineWorker(context, workerParams) {

    companion object {
        const val WORK_NAME = "MediaWatcherPeriodicWork"
        private const val TAG = "MediaWatcherWorker"
    }

    override suspend fun doWork(): Result {
        if (!backupPreferences.isAutoBackupEnabled()) {
            Log.d(TAG, "Auto-backup is disabled; skipping scan.")
            return Result.success()
        }

        val currentAuth = authRepository.authState.value
        if (currentAuth !is AuthState.Authenticated) {
            Log.d(TAG, "Not authenticated (state=$currentAuth); skipping scan.")
            return Result.success()
        }

        Log.d(TAG, "Running periodic continuous backup check…")
        continuousBackupEngine.processContinuousMediaChanges()
        adaptiveUploadScheduler.executePendingTasks()
        return Result.success()
    }
}
