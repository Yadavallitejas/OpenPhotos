package com.qaxlabs.openphotos.data.engine

import com.qaxlabs.openphotos.data.BackupStatus
import com.qaxlabs.openphotos.data.MediaItem
import com.qaxlabs.openphotos.data.WorkScheduler
import com.qaxlabs.openphotos.data.db.BackupSessionEntity
import com.qaxlabs.openphotos.data.db.BackupTaskDao
import com.qaxlabs.openphotos.data.db.BackupTaskEntity
import com.qaxlabs.openphotos.data.db.LocalMediaMetadataEntity
import com.qaxlabs.openphotos.data.db.MediaEntity
import com.qaxlabs.openphotos.data.db.UnifiedMediaDao
import com.qaxlabs.openphotos.data.di.ApplicationScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class BackupSessionManager @Inject constructor(
    private val backupTaskDao: BackupTaskDao,
    private val unifiedMediaDao: UnifiedMediaDao,
    private val priorityManager: PriorityTaskQueueManager,
    private val workScheduler: WorkScheduler,
    private val adaptiveUploadScheduler: AdaptiveUploadScheduler,
    @ApplicationScope private val appScope: CoroutineScope,
) {
    fun observeActiveSession(): Flow<BackupSessionEntity?> = backupTaskDao.observeActiveSession()

    private fun triggerExecution(bypassWifiOnly: Boolean) {
        if (bypassWifiOnly) {
            appScope.launch {
                adaptiveUploadScheduler.executePendingTasks(bypassWifiOnly = true)
            }
        }
        runCatching { workScheduler.scheduleImmediate(bypassWifiOnly = bypassWifiOnly) }
    }

    /**
     * Starts or appends user-selected [MediaItem]s to an active backup session in batched transactions.
     */
    suspend fun startUserBackupSession(mediaList: List<MediaItem>): BackupSessionEntity = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val snapshotById = unifiedMediaDao.getAllMediaSnapshot().associateBy { it.media.id }

        val mediaToInsert = mutableListOf<MediaEntity>()
        val localMetaToInsert = mutableListOf<LocalMediaMetadataEntity>()
        val idsToMarkPending = mutableListOf<String>()
        val candidates = mutableListOf<BackupTaskDao.CandidateMedia>()

        for (media in mediaList) {
            val mediaId = "local_${media.id}"
            val existing = snapshotById[mediaId]
            if (existing == null) {
                mediaToInsert.add(
                    MediaEntity(
                        id = mediaId,
                        filename = media.displayName,
                        mimeType = media.mimeType,
                        mediaType = if (media.isVideo) "VIDEO" else "IMAGE",
                        sizeBytes = media.sizeBytes,
                        createdAt = media.dateAdded * 1_000L,
                        modifiedAt = now,
                        sha256 = "sha256:local_${media.id}_${media.sizeBytes}_${media.dateAdded}",
                        backupStatus = BackupStatus.PENDING_BACKUP.name,
                    )
                )
                media.uri?.let {
                    localMetaToInsert.add(
                        LocalMediaMetadataEntity(
                            mediaId = mediaId,
                            localUri = it.toString(),
                            devicePath = media.absolutePath,
                            dateAdded = media.dateAdded * 1_000L,
                        )
                    )
                }
            } else if (existing.remoteMetadata == null && existing.media.backupStatus != BackupStatus.PENDING_BACKUP.name) {
                idsToMarkPending.add(mediaId)
            }
            candidates.add(BackupTaskDao.CandidateMedia(mediaId = mediaId, sizeBytes = media.sizeBytes))
        }

        if (mediaToInsert.isNotEmpty()) {
            unifiedMediaDao.upsertUnifiedMediaBatch(mediaToInsert, localMetaToInsert)
        }
        if (idsToMarkPending.isNotEmpty()) {
            unifiedMediaDao.updateBackupStatusBatch(idsToMarkPending, BackupStatus.PENDING_BACKUP.name, now)
        }

        val session = backupTaskDao.createOrAppendUserSessionTransaction(
            candidateMediaList = candidates,
            priority = BackupPriority.P0_USER_SELECTED,
            prioritizeToTop = true,
        )

        triggerExecution(bypassWifiOnly = true)
        session
    }

    /**
     * Starts or prioritizes a backup session directly from unified gallery [mediaIds].
     * When [prioritizeToTop] is true, selected or re-tapped items jump to the front of the queue
     * ahead of bulk Backup All items while leaving the rest of the queue intact.
     */
    suspend fun startBackupForMediaIds(
        mediaIds: List<String>,
        prioritizeToTop: Boolean = true,
        priority: Int = BackupPriority.P0_USER_SELECTED,
    ): BackupSessionEntity? = withContext(Dispatchers.IO) {
        val idSet = mediaIds.toHashSet()
        val snapshotById = unifiedMediaDao.getAllMediaSnapshot().associateBy { it.media.id }
        val candidates = mutableListOf<BackupTaskDao.CandidateMedia>()
        val idsToMarkPending = mutableListOf<String>()

        for (mediaId in mediaIds) {
            if (!idSet.contains(mediaId)) continue
            val rel = snapshotById[mediaId] ?: continue
            if (rel.remoteMetadata != null && rel.remoteMetadata.telegramMessageId != 0L) continue
            if (rel.localMetadata == null) continue
            if (rel.media.backupStatus != BackupStatus.PENDING_BACKUP.name &&
                rel.media.backupStatus != BackupStatus.UPLOADING.name
            ) {
                idsToMarkPending.add(rel.media.id)
            }
            candidates.add(BackupTaskDao.CandidateMedia(mediaId = rel.media.id, sizeBytes = rel.media.sizeBytes))
        }
        if (candidates.isEmpty()) return@withContext null

        if (idsToMarkPending.isNotEmpty()) {
            unifiedMediaDao.updateBackupStatusBatch(idsToMarkPending, BackupStatus.PENDING_BACKUP.name)
        }

        val session = backupTaskDao.createOrAppendUserSessionTransaction(
            candidateMediaList = candidates,
            priority = priority,
            prioritizeToTop = prioritizeToTop,
        )
        triggerExecution(bypassWifiOnly = true)
        session
    }

    /**
     * Backs up all unbacked-up local items (Google Photos "Back up all" / "Back up now" action).
     * Scheduled at lower bulk priority so individual photos tapped later jump to the top.
     */
    suspend fun backupAllLocalPending(): BackupSessionEntity? = withContext(Dispatchers.IO) {
        val all = unifiedMediaDao.getAllMediaSnapshot()
        val unbackedIds = all.filter {
            it.localMetadata != null &&
                (it.remoteMetadata == null || it.remoteMetadata.telegramMessageId == 0L) &&
                it.media.backupStatus != BackupStatus.OVERSIZED.name
        }.map { it.media.id }

        if (unbackedIds.isEmpty()) return@withContext null
        startBackupForMediaIds(
            mediaIds = unbackedIds,
            prioritizeToTop = false,
            priority = BackupPriority.P2_RECENT_MEDIA,
        )
    }

    suspend fun retryTask(taskId: String) = withContext(Dispatchers.IO) {
        backupTaskDao.updateTaskState(
            taskId = taskId,
            state = "QUEUED",
            lastError = null,
            nextAttemptTimestamp = 0L,
            retryCount = 0,
        )
        backupTaskDao.getTaskById(taskId)?.let { task ->
            backupTaskDao.updateSessionStatus(task.sessionId, "ACTIVE")
        }
        triggerExecution(bypassWifiOnly = true)
    }

    suspend fun createInitialBackupSession(mediaList: List<MediaItem>): BackupSessionEntity = withContext(Dispatchers.IO) {
        val activeSession = backupTaskDao.getActiveSession()
        if (activeSession != null) return@withContext activeSession

        val sessionId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val totalBytes = mediaList.sumOf { it.sizeBytes }

        val session = BackupSessionEntity(
            sessionId = sessionId,
            sessionType = "INITIAL",
            createdAt = now,
            status = "ACTIVE",
            totalItems = mediaList.size,
            totalBytes = totalBytes,
        )

        val tasks = mediaList.map { media ->
            val priority = priorityManager.calculatePriority(media, isUserSelected = false, now = now)
            BackupTaskEntity(
                taskId = UUID.randomUUID().toString(),
                mediaId = "local_${media.id}",
                sessionId = sessionId,
                priority = priority,
                state = "QUEUED",
                totalBytes = media.sizeBytes,
                createdAt = now,
                updatedAt = now,
            )
        }

        backupTaskDao.insertSession(session)
        backupTaskDao.insertTasks(tasks)
        triggerExecution(bypassWifiOnly = false)
        session
    }

    suspend fun pauseActiveSession() = withContext(Dispatchers.IO) {
        val activeSession = backupTaskDao.getActiveSession() ?: return@withContext
        backupTaskDao.updateSessionStatus(activeSession.sessionId, "PAUSED")
    }

    suspend fun resumeActiveSession() = withContext(Dispatchers.IO) {
        val activeSession = backupTaskDao.getActiveSession()
        if (activeSession != null && activeSession.status == "PAUSED") {
            backupTaskDao.updateSessionStatus(activeSession.sessionId, "ACTIVE")
            triggerExecution(bypassWifiOnly = true)
        }
    }

    suspend fun cancelActiveSession() = withContext(Dispatchers.IO) {
        val activeSession = backupTaskDao.getActiveSession() ?: return@withContext
        val tasks = backupTaskDao.getTasksForSession(activeSession.sessionId)
        val resetIds = tasks.filter { it.state != "COMPLETED" }.map { it.mediaId }
        if (resetIds.isNotEmpty()) {
            unifiedMediaDao.updateBackupStatusBatch(resetIds, BackupStatus.LOCAL_ONLY.name)
        }
        backupTaskDao.updateSessionStatus(activeSession.sessionId, "CANCELLED")
        backupTaskDao.deleteTasksForSession(activeSession.sessionId)
    }
}
