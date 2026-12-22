package com.qaxlabs.openphotos.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import java.util.UUID

/**
 * Data Access Object for adaptive backup tasks and persistent backup sessions.
 */
@Dao
interface BackupTaskDao {

    @Query("SELECT s.* FROM backup_sessions s WHERE s.status IN ('ACTIVE', 'PAUSED') AND EXISTS (SELECT 1 FROM backup_tasks t WHERE t.sessionId = s.sessionId AND t.state IN ('QUEUED', 'UPLOADING', 'FLOOD_WAIT')) ORDER BY s.createdAt DESC LIMIT 1")
    fun observeActiveSession(): Flow<BackupSessionEntity?>

    @Query("SELECT * FROM backup_sessions ORDER BY createdAt DESC LIMIT 1")
    fun observeLatestSession(): Flow<BackupSessionEntity?>

    @Query("SELECT * FROM backup_sessions WHERE status IN ('ACTIVE', 'PAUSED') ORDER BY createdAt DESC LIMIT 1")
    suspend fun getActiveSession(): BackupSessionEntity?

    @Query("SELECT * FROM backup_sessions WHERE status IN ('ACTIVE', 'PAUSED') ORDER BY createdAt DESC")
    suspend fun getActiveOrPausedSessions(): List<BackupSessionEntity>

    @Query("SELECT * FROM backup_sessions WHERE sessionId = :sessionId LIMIT 1")
    suspend fun getSession(sessionId: String): BackupSessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSession(session: BackupSessionEntity)

    @Query("UPDATE backup_sessions SET status = :status WHERE sessionId = :sessionId")
    suspend fun updateSessionStatus(sessionId: String, status: String)

    @Query("UPDATE backup_sessions SET totalItems = :totalItems, totalBytes = :totalBytes WHERE sessionId = :sessionId")
    suspend fun updateSessionTotals(sessionId: String, totalItems: Int, totalBytes: Long)

    @Query("UPDATE backup_sessions SET completedItems = :completedItems, failedItems = :failedItems, uploadedBytes = :uploadedBytes WHERE sessionId = :sessionId")
    suspend fun updateSessionProgress(sessionId: String, completedItems: Int, failedItems: Int, uploadedBytes: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTask(task: BackupTaskEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTasks(tasks: List<BackupTaskEntity>)

    @Query("UPDATE backup_tasks SET state = 'QUEUED' WHERE state = 'UPLOADING'")
    suspend fun resetStuckUploadingTasks()

    @Query("SELECT * FROM backup_tasks WHERE state IN ('QUEUED', 'FLOOD_WAIT') AND nextAttemptTimestamp <= :currentTime ORDER BY priority ASC, createdAt ASC LIMIT :limit")
    suspend fun getPendingTasks(currentTime: Long, limit: Int = 20): List<BackupTaskEntity>

    @Query("SELECT MIN(priority) FROM backup_tasks WHERE state IN ('QUEUED', 'FLOOD_WAIT')")
    suspend fun getMinPendingPriority(): Int?

    @Query("""
        SELECT * FROM backup_tasks
        WHERE sessionId = :sessionId
        ORDER BY CASE state
            WHEN 'UPLOADING' THEN 0
            WHEN 'FLOOD_WAIT' THEN 1
            WHEN 'FAILED' THEN 2
            WHEN 'ACCOUNT_RESTRICTED' THEN 3
            WHEN 'QUEUED' THEN 4
            ELSE 5
        END ASC, priority ASC, createdAt ASC
        LIMIT 250
    """)
    fun observeTasksForSession(sessionId: String): Flow<List<BackupTaskEntity>>

    @Query("SELECT * FROM backup_tasks WHERE sessionId = :sessionId ORDER BY priority ASC, createdAt ASC")
    suspend fun getTasksForSession(sessionId: String): List<BackupTaskEntity>

    @Query("""
        SELECT
            COUNT(*) AS totalCount,
            COALESCE(SUM(CASE WHEN state = 'COMPLETED' THEN 1 ELSE 0 END), 0) AS completedCount,
            COALESCE(SUM(CASE WHEN state IN ('FAILED', 'ACCOUNT_RESTRICTED') THEN 1 ELSE 0 END), 0) AS failedCount,
            COALESCE(SUM(CASE WHEN state IN ('QUEUED', 'UPLOADING', 'FLOOD_WAIT') THEN 1 ELSE 0 END), 0) AS pendingCount,
            COALESCE(SUM(totalBytes), 0) AS totalBytes,
            COALESCE(SUM(CASE WHEN state = 'COMPLETED' THEN totalBytes ELSE 0 END), 0) AS uploadedBytes
        FROM backup_tasks
        WHERE sessionId = :sessionId
    """)
    suspend fun getSessionProgressSummary(sessionId: String): SessionProgressSummary

    @Query("SELECT * FROM backup_tasks WHERE mediaId IN (:mediaIds)")
    suspend fun getTasksForMediaIds(mediaIds: List<String>): List<BackupTaskEntity>

    @Transaction
    suspend fun getTasksForMediaIdsChunked(mediaIds: List<String>): List<BackupTaskEntity> {
        if (mediaIds.isEmpty()) return emptyList()
        if (mediaIds.size <= 500) return getTasksForMediaIds(mediaIds)
        val result = ArrayList<BackupTaskEntity>(mediaIds.size)
        mediaIds.chunked(500).forEach { chunk ->
            result.addAll(getTasksForMediaIds(chunk))
        }
        return result
    }

    @Query("UPDATE backup_tasks SET sessionId = :targetSessionId WHERE sessionId = :sourceSessionId")
    suspend fun reassignSessionTasks(sourceSessionId: String, targetSessionId: String)

    @Query("SELECT * FROM backup_tasks WHERE taskId = :taskId LIMIT 1")
    suspend fun getTaskById(taskId: String): BackupTaskEntity?

    @Query("SELECT * FROM backup_tasks WHERE mediaId = :mediaId AND state = 'COMPLETED' LIMIT 1")
    suspend fun getCompletedTaskForMedia(mediaId: String): BackupTaskEntity?

    @Query("UPDATE backup_tasks SET state = :state, lastError = :lastError, nextAttemptTimestamp = :nextAttemptTimestamp, retryCount = :retryCount, updatedAt = :updatedAt WHERE taskId = :taskId")
    suspend fun updateTaskState(
        taskId: String,
        state: String,
        lastError: String? = null,
        nextAttemptTimestamp: Long = 0L,
        retryCount: Int = 0,
        updatedAt: Long = System.currentTimeMillis(),
    )

    @Query("UPDATE backup_tasks SET sessionId = :sessionId, state = 'QUEUED', priority = :priority, lastError = NULL, nextAttemptTimestamp = 0, retryCount = 0, createdAt = :createdAt, updatedAt = :updatedAt WHERE taskId = :taskId")
    suspend fun resetTaskForSession(
        taskId: String,
        sessionId: String,
        priority: Int,
        createdAt: Long = System.currentTimeMillis(),
        updatedAt: Long = System.currentTimeMillis(),
    )

    @Query("UPDATE backup_tasks SET bytesUploaded = :bytesUploaded, updatedAt = :updatedAt WHERE taskId = :taskId")
    suspend fun updateTaskProgress(
        taskId: String,
        bytesUploaded: Long,
        updatedAt: Long = System.currentTimeMillis(),
    )

    @Query("UPDATE backup_tasks SET priority = :newPriority, updatedAt = :updatedAt WHERE taskId = :taskId")
    suspend fun updateTaskPriority(
        taskId: String,
        newPriority: Int,
        updatedAt: Long = System.currentTimeMillis(),
    )

    @Query("DELETE FROM backup_tasks WHERE sessionId = :sessionId")
    suspend fun deleteTasksForSession(sessionId: String)

    @Query("DELETE FROM backup_sessions WHERE sessionId = :sessionId")
    suspend fun deleteSession(sessionId: String)

    /**
     * Cleans up active/paused sessions that have no remaining QUEUED, UPLOADING, or FLOOD_WAIT tasks.
     */
    @Transaction
    suspend fun cleanStaleActiveSessions() {
        val activeSessions = getActiveOrPausedSessions()
        for (session in activeSessions) {
            val summary = getSessionProgressSummary(session.sessionId)
            if (summary.pendingCount == 0) {
                updateSessionStatus(session.sessionId, "COMPLETED")
            }
        }
    }

    /**
     * Atomically reconciles sessions and appends deduplicated user backup tasks.
     * When [prioritizeToTop] is true, any existing non-uploading tasks for [candidateMediaList]
     * are promoted ahead of all currently queued tasks so they upload immediately next.
     */
    @Transaction
    suspend fun createOrAppendUserSessionTransaction(
        candidateMediaList: List<CandidateMedia>,
        priority: Int,
        prioritizeToTop: Boolean = false,
        now: Long = System.currentTimeMillis(),
    ): BackupSessionEntity {
        // 1. Reconcile active/paused sessions (ensure exactly one primary session)
        val activeOrPaused = getActiveOrPausedSessions()
        val primarySession = if (activeOrPaused.isNotEmpty()) {
            val primary = activeOrPaused.first()
            if (primary.status == "PAUSED") {
                updateSessionStatus(primary.sessionId, "ACTIVE")
            }
            for (i in 1 until activeOrPaused.size) {
                val secondary = activeOrPaused[i]
                reassignSessionTasks(secondary.sessionId, primary.sessionId)
                updateSessionStatus(secondary.sessionId, "COMPLETED")
            }
            primary
        } else {
            val newSession = BackupSessionEntity(
                sessionId = UUID.randomUUID().toString(),
                sessionType = "USER_SELECTED",
                createdAt = now,
                status = "ACTIVE",
                totalItems = 0,
                totalBytes = 0L,
            )
            insertSession(newSession)
            newSession
        }

        val effectivePriority = if (prioritizeToTop) {
            val currentMin = getMinPendingPriority() ?: 0
            minOf(-1, currentMin - 1)
        } else {
            priority
        }

        // 2. Query existing tasks in chunks for deduplication & priority promotion
        val candidateMediaIds = candidateMediaList.map { it.mediaId }
        val existingTasks = getTasksForMediaIdsChunked(candidateMediaIds).associateBy { it.mediaId }

        val tasksToInsert = mutableListOf<BackupTaskEntity>()

        for ((index, candidate) in candidateMediaList.withIndex()) {
            val itemOrderTs = now + index
            val existing = existingTasks[candidate.mediaId]
            if (existing != null) {
                if (existing.state == "UPLOADING") {
                    continue
                }
                if (prioritizeToTop) {
                    resetTaskForSession(
                        taskId = existing.taskId,
                        sessionId = primarySession.sessionId,
                        priority = effectivePriority,
                        createdAt = itemOrderTs,
                        updatedAt = now,
                    )
                } else {
                    when (existing.state) {
                        "COMPLETED", "QUEUED", "FLOOD_WAIT", "PAUSED", "ACCOUNT_RESTRICTED" -> {
                            continue
                        }
                        "FAILED", "CANCELLED" -> {
                            resetTaskForSession(
                                taskId = existing.taskId,
                                sessionId = primarySession.sessionId,
                                priority = effectivePriority,
                                createdAt = itemOrderTs,
                                updatedAt = now,
                            )
                        }
                    }
                }
            } else {
                tasksToInsert.add(
                    BackupTaskEntity(
                        taskId = UUID.randomUUID().toString(),
                        mediaId = candidate.mediaId,
                        sessionId = primarySession.sessionId,
                        priority = effectivePriority,
                        state = "QUEUED",
                        totalBytes = candidate.sizeBytes,
                        createdAt = itemOrderTs,
                        updatedAt = now,
                    )
                )
            }
        }

        if (tasksToInsert.isNotEmpty()) {
            tasksToInsert.chunked(500).forEach { insertTasks(it) }
        }

        // 3. Recalculate session totals via SQL aggregation (low RAM)
        val summary = getSessionProgressSummary(primarySession.sessionId)
        updateSessionTotals(primarySession.sessionId, summary.totalCount, summary.totalBytes)

        return getSession(primarySession.sessionId) ?: primarySession
    }

    data class SessionProgressSummary(
        val totalCount: Int,
        val completedCount: Int,
        val failedCount: Int,
        val pendingCount: Int,
        val totalBytes: Long,
        val uploadedBytes: Long,
    )

    data class CandidateMedia(
        val mediaId: String,
        val sizeBytes: Long,
    )
}
