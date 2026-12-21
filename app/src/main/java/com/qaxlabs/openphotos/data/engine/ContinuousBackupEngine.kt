package com.qaxlabs.openphotos.data.engine

import android.net.Uri
import android.util.Log
import com.qaxlabs.openphotos.data.BackupPreferences
import com.qaxlabs.openphotos.data.BackupStatus
import com.qaxlabs.openphotos.data.MediaItem
import com.qaxlabs.openphotos.data.MediaRepository
import com.qaxlabs.openphotos.data.MediaType
import com.qaxlabs.openphotos.data.db.BackupSessionEntity
import com.qaxlabs.openphotos.data.db.BackupTaskDao
import com.qaxlabs.openphotos.data.db.BackupTaskEntity
import com.qaxlabs.openphotos.data.db.UnifiedMediaDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

private const val MAX_TELEGRAM_SIZE_BYTES = 2L * 1024L * 1024L * 1024L

@Singleton
class ContinuousBackupEngine @Inject constructor(
    private val mediaRepository: MediaRepository,
    private val backupPreferences: BackupPreferences,
    private val backupTaskDao: BackupTaskDao,
    private val unifiedMediaDao: UnifiedMediaDao,
    private val priorityManager: PriorityTaskQueueManager,
    private val constraintChecker: DeviceConstraintChecker,
    private val scheduler: AdaptiveUploadScheduler,
) {
    companion object {
        private const val TAG = "ContinuousBackupEngine"
    }

    /**
     * Scans device MediaStore (unless [runScan] is false), finds unbacked-up local
     * photos/videos matching user preferences, queues prioritized tasks in a single
     * batched Room transaction, and executes pending uploads.
     */
    suspend fun processContinuousMediaChanges(runScan: Boolean = true): Int = withContext(Dispatchers.IO) {
        if (!backupPreferences.isAutoBackupEnabled()) {
            Log.d(TAG, "Continuous backup is disabled in settings.")
            return@withContext 0
        }
        if (!mediaRepository.hasMediaPermissions()) {
            Log.d(TAG, "Media permissions not granted; skipping continuous backup.")
            return@withContext 0
        }

        if (runScan) {
            mediaRepository.startFullScan(forceShowProgress = false)
        }

        // Check device constraints before turning local items into PENDING_BACKUP
        if (!constraintChecker.canExecuteBackup()) {
            Log.d(TAG, "Network/battery constraints not satisfied for auto-backup right now.")
            scheduler.executePendingTasks(bypassWifiOnly = false)
            return@withContext 0
        }

        val photosEnabled = backupPreferences.isPhotosBackupEnabled()
        val videosEnabled = backupPreferences.isVideosBackupEnabled()

        val allSnapshot = unifiedMediaDao.getAllMediaSnapshot()
        val unbackedLocal = allSnapshot.filter { rel ->
            val hasLocal = rel.localMetadata != null
            val hasRemote = rel.remoteMetadata != null && rel.remoteMetadata.telegramMessageId != 0L
            val isVideo = rel.media.mediaType == MediaType.VIDEO.name || rel.media.mimeType.startsWith("video/")
            val isAllowedType = (!isVideo && photosEnabled) || (isVideo && videosEnabled)
            val statusEligible = rel.media.backupStatus == BackupStatus.LOCAL_ONLY.name ||
                rel.media.backupStatus == BackupStatus.PENDING_BACKUP.name
            val sizeValid = rel.media.sizeBytes in 1L until MAX_TELEGRAM_SIZE_BYTES
            hasLocal && !hasRemote && isAllowedType && statusEligible && sizeValid
        }

        if (unbackedLocal.isEmpty()) {
            Log.d(TAG, "No unbacked-up local media found.")
            scheduler.executePendingTasks(bypassWifiOnly = false)
            return@withContext 0
        }

        val now = System.currentTimeMillis()
        var activeSession = backupTaskDao.getActiveSession()
        if (activeSession == null) {
            val sessionId = UUID.randomUUID().toString()
            activeSession = BackupSessionEntity(
                sessionId = sessionId,
                sessionType = "CONTINUOUS",
                createdAt = now,
                status = "ACTIVE",
                totalItems = 0,
                totalBytes = 0L,
            )
            backupTaskDao.insertSession(activeSession)
        }

        val existingTasks = backupTaskDao.getTasksForMediaIdsChunked(unbackedLocal.map { it.media.id })
            .associateBy { it.mediaId }

        val newTasks = mutableListOf<BackupTaskEntity>()
        val idsToMarkPending = mutableListOf<String>()

        for (rel in unbackedLocal) {
            val existing = existingTasks[rel.media.id]
            if (existing != null && existing.state in listOf("QUEUED", "UPLOADING", "FLOOD_WAIT", "COMPLETED")) {
                continue
            }

            val mediaItem = MediaItem(
                id = rel.media.id.removePrefix("local_").toLongOrNull() ?: rel.media.id.hashCode().toLong(),
                uri = rel.localMetadata?.localUri?.let { Uri.parse(it) },
                displayName = rel.media.filename,
                sizeBytes = rel.media.sizeBytes,
                mimeType = rel.media.mimeType,
                dateAdded = rel.media.createdAt / 1_000L,
                absolutePath = rel.localMetadata?.devicePath,
            )
            val priority = priorityManager.calculatePriority(mediaItem, isUserSelected = false, now = now)
            if (rel.media.backupStatus != BackupStatus.PENDING_BACKUP.name) {
                idsToMarkPending.add(rel.media.id)
            }

            newTasks.add(
                BackupTaskEntity(
                    taskId = existing?.taskId ?: "task_${rel.media.id}",
                    mediaId = rel.media.id,
                    sessionId = activeSession.sessionId,
                    priority = priority,
                    state = "QUEUED",
                    totalBytes = rel.media.sizeBytes,
                    createdAt = now,
                    updatedAt = now,
                )
            )
        }

        if (idsToMarkPending.isNotEmpty()) {
            unifiedMediaDao.updateBackupStatusBatch(idsToMarkPending, BackupStatus.PENDING_BACKUP.name, now)
        }

        if (newTasks.isNotEmpty()) {
            backupTaskDao.insertTasks(newTasks)
            val allSessionTasks = backupTaskDao.getTasksForSession(activeSession.sessionId)
            backupTaskDao.updateSessionTotals(
                activeSession.sessionId,
                allSessionTasks.size,
                allSessionTasks.sumOf { it.totalBytes },
            )
            Log.i(TAG, "Queued ${newTasks.size} continuous backup tasks.")
        }

        if (activeSession.status == "ACTIVE") {
            scheduler.executePendingTasks(bypassWifiOnly = false)
        }

        newTasks.size
    }
}
