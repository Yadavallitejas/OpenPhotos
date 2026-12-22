package com.qaxlabs.openphotos.data.engine

import android.content.Context
import android.net.Uri
import android.util.Log
import com.qaxlabs.openphotos.data.BackupStatus
import com.qaxlabs.openphotos.data.FloodWaitState
import com.qaxlabs.openphotos.data.IndexRepository
import com.qaxlabs.openphotos.data.MediaItem
import com.qaxlabs.openphotos.data.TelegramClient
import com.qaxlabs.openphotos.data.TelegramException
import com.qaxlabs.openphotos.data.VaultChannelRepository
import com.qaxlabs.openphotos.data.WorkScheduler
import com.qaxlabs.openphotos.data.db.BackupTaskDao
import com.qaxlabs.openphotos.data.db.BackupTaskEntity
import com.qaxlabs.openphotos.data.db.RemoteMediaMetadataEntity
import com.qaxlabs.openphotos.data.db.UnifiedMediaDao
import com.qaxlabs.openphotos.data.db.UploadedItemDao
import com.qaxlabs.openphotos.data.db.UploadedItemEntity
import com.qaxlabs.openphotos.data.util.ThumbnailGenerator
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.drinkless.tdlib.TdApi
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

private const val UPLOAD_TIMEOUT_MS = 30L * 60 * 1_000
private const val SIZE_LIMIT_BYTES: Long = 2L * 1_024 * 1_024 * 1_024
private const val INDEX_PUSH_INTERVAL = 25
private const val BASE_UPLOAD_PACING_MS = 1_400L
private const val PACING_JITTER_MS = 600L
private const val COOLDOWN_EVERY_N_UPLOADS = 20
private const val BATCH_COOLDOWN_MS = 10_000L
private const val DB_PROGRESS_THROTTLE_MS = 2_500L
private const val STALE_CACHE_MAX_AGE_MS = 60L * 60 * 1_000

data class ActiveUploadProgress(
    val mediaId: String,
    val filename: String,
    val bytesUploaded: Long,
    val totalBytes: Long,
) {
    val fraction: Float
        get() = if (totalBytes > 0L) (bytesUploaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

@Singleton
class AdaptiveUploadScheduler @Inject constructor(
    private val client: TelegramClient,
    private val backupTaskDao: BackupTaskDao,
    private val unifiedMediaDao: UnifiedMediaDao,
    private val uploadedItemDao: UploadedItemDao,
    private val indexRepository: IndexRepository,
    private val vaultChannelRepository: VaultChannelRepository,
    private val constraintChecker: DeviceConstraintChecker,
    private val workScheduler: WorkScheduler,
    private val notificationHelper: BackupNotificationHelper,
    @ApplicationContext private val context: Context,
) {
    companion object {
        private const val TAG = "AdaptiveUploadScheduler"
        private const val BATCH_SIZE = 20
        private const val AUTH_WAIT_TIMEOUT_MS = 15_000L

        internal fun isFloodWaitError(code: Int, message: String?): Boolean {
            if (code == 420 || code == 429) return true
            val upper = message?.uppercase().orEmpty()
            return upper.contains("FLOOD_WAIT") ||
                upper.contains("SLOWMODE_WAIT") ||
                upper.contains("TOO MANY REQUESTS")
        }

        internal fun isAccountRestrictionError(code: Int, message: String?): Boolean {
            if (code == 401 || code == 403) return true
            val upper = message?.uppercase().orEmpty()
            return upper.contains("PEER_FLOOD") ||
                upper.contains("USER_DEACTIVATED") ||
                upper.contains("CHAT_WRITE_FORBIDDEN") ||
                upper.contains("SPAM")
        }

        internal fun extractFloodWaitSeconds(msg: String): Long {
            val match = Regex("FLOOD_WAIT_(\\d+)", RegexOption.IGNORE_CASE).find(msg)
                ?: Regex("SLOWMODE_WAIT_(\\d+)", RegexOption.IGNORE_CASE).find(msg)
                ?: Regex("retry after (\\d+)", RegexOption.IGNORE_CASE).find(msg)
                ?: Regex("^(\\d+)$").find(msg.trim())
            return (match?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 60L).coerceIn(5L, 86_400L)
        }
    }

    private enum class TaskOutcome {
        SUCCESS_UPLOADED,
        SUCCESS_DEDUPLICATED,
        SKIP_AND_CONTINUE,
        GLOBAL_PAUSE,
    }

    private val executionMutex = Mutex()

    @Volatile
    private var pacingMultiplier = 1
    private var cleanUploadsSinceSlowdown = 0

    private val _floodWaitState = MutableStateFlow<FloodWaitState>(FloodWaitState.None)
    val floodWaitState: StateFlow<FloodWaitState> = _floodWaitState.asStateFlow()

    private val _activeUploadProgress = MutableStateFlow<ActiveUploadProgress?>(null)
    val activeUploadProgress: StateFlow<ActiveUploadProgress?> = _activeUploadProgress.asStateFlow()

    private val _waitingReason = MutableStateFlow<String?>(null)
    val waitingReason: StateFlow<String?> = _waitingReason.asStateFlow()

    private fun cleanupStaleTempCacheFiles() {
        runCatching {
            val cutoff = System.currentTimeMillis() - STALE_CACHE_MAX_AGE_MS
            context.cacheDir.listFiles()?.forEach { file ->
                val name = file.name
                if ((name.startsWith("upload_") || name.startsWith("thumb_gen_")) &&
                    file.isFile &&
                    file.lastModified() < cutoff
                ) {
                    file.delete()
                }
            }
        }
    }

    private suspend fun ensureTdlibAuthorized(): Boolean {
        if (client.isAuthorized.value) return true
        val state = runCatching { client.send(TdApi.GetAuthorizationState()) }.getOrNull()
        if (state is TdApi.AuthorizationStateReady) return true
        val ready = withTimeoutOrNull(AUTH_WAIT_TIMEOUT_MS) {
            client.isAuthorized.first { it }
        }
        return ready == true
    }

    /**
     * Executes queued backup tasks sequentially with adaptive anti-spam pacing.
     * Single-item errors mark that item FAILED and continue processing remaining items;
     * Telegram flood waits (420/429) pause safely and schedule an automatic delayed resume.
     */
    suspend fun executePendingTasks(bypassWifiOnly: Boolean = false): Int = executionMutex.withLock {
        withContext(Dispatchers.IO) {
            backupTaskDao.resetStuckUploadingTasks()
            cleanupStaleTempCacheFiles()

            val currentFlood = _floodWaitState.value
            if (currentFlood is FloodWaitState.Waiting && currentFlood.resumesAt <= System.currentTimeMillis()) {
                _floodWaitState.value = FloodWaitState.None
            }

            val networkOk = if (bypassWifiOnly) {
                constraintChecker.isAnyInternetConnected()
            } else {
                constraintChecker.isNetworkAllowed()
            }
            if (!networkOk) {
                _waitingReason.value = if (!bypassWifiOnly) "Waiting for Wi-Fi" else "Waiting for internet connection"
                Log.d(TAG, "Network constraint not satisfied (bypassWifiOnly=$bypassWifiOnly).")
                return@withContext 0
            }

            if (!bypassWifiOnly && !constraintChecker.isBatteryAllowed()) {
                _waitingReason.value = "Paused due to low battery / Battery Saver"
                Log.d(TAG, "Battery constraint not satisfied.")
                return@withContext 0
            }

            if (!ensureTdlibAuthorized()) {
                _waitingReason.value = "Connecting to Telegram…"
                Log.w(TAG, "TDLib not authorized yet; deferring upload batch.")
                return@withContext 0
            }

            val vaultChatId = runCatching {
                vaultChannelRepository.getOrCreateVaultChannel().also { id ->
                    runCatching { client.send(TdApi.GetChat(id)) }
                }
            }.onFailure { e ->
                Log.e(TAG, "Failed to resolve vault channel: ${e.message}", e)
            }.getOrNull()

            if (vaultChatId == null) {
                _waitingReason.value = "Telegram vault channel unavailable"
                return@withContext 0
            }

            _waitingReason.value = null
            var executedCount = 0
            var realUploadsCount = 0
            var lastSessionId: String? = null
            val pendingIndexIds = mutableListOf<String>()

            try {
                while (true) {
                    val activeSession = backupTaskDao.getActiveSession()
                    if (activeSession?.status == "PAUSED") {
                        notificationHelper.showProgress(
                            filename = null,
                            completed = activeSession.completedItems,
                            total = activeSession.totalItems,
                            waitingReason = "Backup paused",
                            force = true,
                        )
                        break
                    }

                    val canContinueNetwork = if (bypassWifiOnly) {
                        constraintChecker.isAnyInternetConnected()
                    } else {
                        constraintChecker.isNetworkAllowed()
                    }
                    if (!canContinueNetwork) {
                        _waitingReason.value = if (!bypassWifiOnly) "Waiting for Wi-Fi" else "Waiting for internet connection"
                        activeSession?.let {
                            notificationHelper.showProgress(
                                filename = null,
                                completed = it.completedItems,
                                total = it.totalItems,
                                waitingReason = _waitingReason.value,
                                force = true,
                            )
                        }
                        break
                    }
                    if (!bypassWifiOnly && !constraintChecker.isBatteryAllowed()) {
                        _waitingReason.value = "Paused due to low battery / Battery Saver"
                        activeSession?.let {
                            notificationHelper.showProgress(
                                filename = null,
                                completed = it.completedItems,
                                total = it.totalItems,
                                waitingReason = _waitingReason.value,
                                force = true,
                            )
                        }
                        break
                    }

                    // Always pick the single highest-priority task so urgently tapped items jump to the front immediately
                    val now = System.currentTimeMillis()
                    val task = backupTaskDao.getPendingTasks(now, 1).firstOrNull() ?: break
                    lastSessionId = task.sessionId

                    val currentSession = backupTaskDao.getSession(task.sessionId)
                    if (currentSession?.status == "PAUSED" || currentSession?.status == "CANCELLED") {
                        break
                    }

                    when (executeSingleTask(task, vaultChatId, bypassWifiOnly)) {
                        TaskOutcome.SUCCESS_UPLOADED -> {
                            executedCount++
                            realUploadsCount++
                            cleanUploadsSinceSlowdown++
                            if (pacingMultiplier > 1 && cleanUploadsSinceSlowdown >= 25) {
                                pacingMultiplier = (pacingMultiplier / 2).coerceAtLeast(1)
                                cleanUploadsSinceSlowdown = 0
                            }
                            pendingIndexIds.add(task.mediaId)
                            if (pendingIndexIds.size >= INDEX_PUSH_INTERVAL) {
                                val deltaBatch = pendingIndexIds.toList()
                                pendingIndexIds.clear()
                                runCatching { indexRepository.pushIndex(deltaBatch) }
                            }
                            val jitter = kotlin.random.Random.nextLong(0L, PACING_JITTER_MS)
                            val delayMs = if (realUploadsCount % COOLDOWN_EVERY_N_UPLOADS == 0) {
                                BATCH_COOLDOWN_MS * pacingMultiplier + jitter * 4L
                            } else {
                                BASE_UPLOAD_PACING_MS * pacingMultiplier + jitter
                            }
                            delay(delayMs)
                        }
                        TaskOutcome.SUCCESS_DEDUPLICATED -> {
                            executedCount++
                            pendingIndexIds.add(task.mediaId)
                            if (pendingIndexIds.size >= INDEX_PUSH_INTERVAL) {
                                val deltaBatch = pendingIndexIds.toList()
                                pendingIndexIds.clear()
                                runCatching { indexRepository.pushIndex(deltaBatch) }
                            }
                        }
                        TaskOutcome.SKIP_AND_CONTINUE -> Unit
                        TaskOutcome.GLOBAL_PAUSE -> {
                            val summary = backupTaskDao.getSessionProgressSummary(task.sessionId)
                            notificationHelper.showProgress(
                                filename = null,
                                completed = summary.completedCount,
                                total = summary.totalCount,
                                waitingReason = _waitingReason.value ?: "Backup paused",
                                force = true,
                            )
                            break
                        }
                    }
                }
            } finally {
                if (pendingIndexIds.isNotEmpty()) {
                    val deltaBatch = pendingIndexIds.toList()
                    pendingIndexIds.clear()
                    runCatching { indexRepository.pushIndex(deltaBatch) }
                }
                _activeUploadProgress.value = null
                val sid = lastSessionId ?: backupTaskDao.getActiveSession()?.sessionId
                if (sid != null) {
                    val finalSummary = backupTaskDao.getSessionProgressSummary(sid)
                    if (finalSummary.pendingCount == 0 && executedCount > 0) {
                        notificationHelper.showCompleted(finalSummary.completedCount, finalSummary.failedCount)
                    }
                }
            }

            executedCount
        }
    }

    private suspend fun executeSingleTask(
        task: BackupTaskEntity,
        chatId: Long,
        bypassWifiOnly: Boolean,
    ): TaskOutcome {
        val relation = unifiedMediaDao.getById(task.mediaId)
        if (relation == null) {
            Log.e(TAG, "Task ${task.taskId} media ${task.mediaId} not found in DB")
            backupTaskDao.updateTaskState(task.taskId, "FAILED", lastError = "Media not found")
            updateSessionProgressForTask(task.sessionId)
            return TaskOutcome.SKIP_AND_CONTINUE
        }

        if (relation.remoteMetadata != null && relation.remoteMetadata.telegramMessageId != 0L) {
            unifiedMediaDao.updateBackupStatus(relation.media.id, BackupStatus.BACKED_UP.name)
            backupTaskDao.updateTaskState(task.taskId, "COMPLETED")
            updateSessionProgressForTask(task.sessionId)
            return TaskOutcome.SUCCESS_DEDUPLICATED
        }

        if (relation.media.sizeBytes >= SIZE_LIMIT_BYTES) {
            unifiedMediaDao.updateBackupStatus(relation.media.id, BackupStatus.OVERSIZED.name)
            backupTaskDao.updateTaskState(task.taskId, "FAILED", lastError = "Exceeds 2 GB Telegram limit")
            updateSessionProgressForTask(task.sessionId)
            return TaskOutcome.SKIP_AND_CONTINUE
        }

        val resolvedPathResult = resolveUploadableFilePath(
            mediaId = relation.media.id,
            filename = relation.media.filename,
            devicePath = relation.localMetadata?.devicePath,
            localUriStr = relation.localMetadata?.localUri,
            forceCopyToCache = false,
        )
        if (resolvedPathResult == null) {
            Log.e(TAG, "Could not resolve readable file for ${relation.media.filename} (${relation.localMetadata?.localUri})")
            unifiedMediaDao.updateBackupStatus(relation.media.id, BackupStatus.FAILED.name)
            backupTaskDao.updateTaskState(task.taskId, "FAILED", lastError = "Cannot read local file from device")
            updateSessionProgressForTask(task.sessionId)
            return TaskOutcome.SKIP_AND_CONTINUE
        }

        val (uploadPath, isTempCache) = resolvedPathResult
        var extraTempCacheToDelete: String? = null
        unifiedMediaDao.updateBackupStatus(relation.media.id, BackupStatus.UPLOADING.name)
        backupTaskDao.updateTaskState(task.taskId, "UPLOADING")
        val initialSummary = backupTaskDao.getSessionProgressSummary(task.sessionId)
        _activeUploadProgress.value = ActiveUploadProgress(
            mediaId = relation.media.id,
            filename = relation.media.filename,
            bytesUploaded = 0L,
            totalBytes = relation.media.sizeBytes,
        )
        notificationHelper.showProgress(
            filename = relation.media.filename,
            completed = initialSummary.completedCount,
            total = initialSummary.totalCount,
            bytesUploaded = 0L,
            totalBytes = relation.media.sizeBytes,
            force = true,
        )

        var thumbFileToDelete: File? = null
        try {
            val sha256 = computeSha256(uploadPath)

            // Check for SHA-256 duplicate already backed up in Telegram
            val duplicateRemote = unifiedMediaDao.findRelationBySha256(sha256)?.remoteMetadata
                ?: uploadedItemDao.findBySha256(sha256)?.let { existing ->
                    RemoteMediaMetadataEntity(
                        mediaId = relation.media.id,
                        telegramChatId = existing.telegramChatId,
                        telegramMessageId = existing.telegramMessageId,
                        thumbnailRemoteId = existing.thumbnailRemoteId,
                        uploadedAt = existing.uploadedAt,
                    )
                }

            if (duplicateRemote != null && duplicateRemote.telegramMessageId != 0L) {
                val updatedMedia = relation.media.copy(
                    backupStatus = BackupStatus.BACKED_UP.name,
                    sha256 = sha256,
                )
                unifiedMediaDao.upsertUnifiedMedia(
                    updatedMedia,
                    relation.localMetadata,
                    duplicateRemote.copy(mediaId = relation.media.id),
                )
                backupTaskDao.updateTaskState(task.taskId, "COMPLETED")
                updateSessionProgressForTask(task.sessionId)
                return TaskOutcome.SUCCESS_DEDUPLICATED
            }

            val mediaItemForThumb = MediaItem(
                id = relation.media.id.removePrefix("local_").toLongOrNull() ?: relation.media.id.hashCode().toLong(),
                uri = relation.localMetadata?.localUri?.let { Uri.parse(it) },
                displayName = relation.media.filename,
                sizeBytes = relation.media.sizeBytes,
                mimeType = relation.media.mimeType,
                dateAdded = relation.media.createdAt / 1000L,
                absolutePath = uploadPath,
            )

            val thumbInfo = ThumbnailGenerator.generateThumbnail(context, mediaItemForThumb)
            thumbFileToDelete = thumbInfo?.file
            val inputThumbnail = thumbInfo?.let {
                if (it.file.exists() && it.file.length() > 0 && it.width in 1..320 && it.height in 1..320) {
                    TdApi.InputThumbnail(TdApi.InputFileLocal(it.file.absolutePath), it.width, it.height)
                } else null
            }

            val successUpdate = try {
                sendDocumentAndAwaitResult(
                    task = task,
                    mediaId = relation.media.id,
                    filename = relation.media.filename,
                    totalSizeBytes = relation.media.sizeBytes,
                    chatId = chatId,
                    uploadPath = uploadPath,
                    inputThumbnail = inputThumbnail,
                    sessionCompleted = initialSummary.completedCount,
                    sessionTotal = initialSummary.totalCount,
                )
            } catch (firstError: Exception) {
                if (firstError is TelegramException && (isFloodWaitError(firstError.code, firstError.message) || isAccountRestrictionError(firstError.code, firstError.message))) {
                    throw firstError
                }
                Log.w(TAG, "First upload attempt failed for ${relation.media.filename}: ${firstError.message}")
                val cachedFallback = if (!isTempCache) {
                    resolveUploadableFilePath(
                        mediaId = relation.media.id,
                        filename = relation.media.filename,
                        devicePath = null,
                        localUriStr = relation.localMetadata?.localUri,
                        forceCopyToCache = true,
                    )
                } else null

                if (cachedFallback != null) {
                    extraTempCacheToDelete = cachedFallback.first
                    sendDocumentAndAwaitResult(
                        task = task,
                        mediaId = relation.media.id,
                        filename = relation.media.filename,
                        totalSizeBytes = relation.media.sizeBytes,
                        chatId = chatId,
                        uploadPath = cachedFallback.first,
                        inputThumbnail = null,
                        sessionCompleted = initialSummary.completedCount,
                        sessionTotal = initialSummary.totalCount,
                    )
                } else if (inputThumbnail != null) {
                    sendDocumentAndAwaitResult(
                        task = task,
                        mediaId = relation.media.id,
                        filename = relation.media.filename,
                        totalSizeBytes = relation.media.sizeBytes,
                        chatId = chatId,
                        uploadPath = uploadPath,
                        inputThumbnail = null,
                        sessionCompleted = initialSummary.completedCount,
                        sessionTotal = initialSummary.totalCount,
                    )
                } else {
                    throw firstError
                }
            }

            val realMsgId = successUpdate.message.id
            val docContent = successUpdate.message.content as? TdApi.MessageDocument
            val remoteThumbId = docContent?.document?.thumbnail?.file?.remote?.id ?: ""
            val nowMillis = System.currentTimeMillis()

            val updatedMedia = relation.media.copy(
                backupStatus = BackupStatus.BACKED_UP.name,
                sha256 = sha256,
                modifiedAt = nowMillis,
            )
            val remoteMeta = RemoteMediaMetadataEntity(
                mediaId = relation.media.id,
                telegramChatId = chatId,
                telegramMessageId = realMsgId,
                thumbnailRemoteId = remoteThumbId,
                uploadedAt = nowMillis,
            )
            unifiedMediaDao.upsertUnifiedMedia(updatedMedia, relation.localMetadata, remoteMeta)

            uploadedItemDao.insert(
                UploadedItemEntity(
                    indexId = relation.media.id,
                    localUri = relation.localMetadata?.localUri ?: "",
                    displayName = relation.media.filename,
                    sizeBytes = relation.media.sizeBytes,
                    mimeType = relation.media.mimeType,
                    sha256 = sha256,
                    takenAt = relation.media.createdAt,
                    telegramChatId = chatId,
                    telegramMessageId = realMsgId,
                    uploadedAt = nowMillis,
                    thumbnailRemoteId = remoteThumbId,
                )
            )

            _floodWaitState.value = FloodWaitState.None
            backupTaskDao.updateTaskState(task.taskId, "COMPLETED")
            updateSessionProgressForTask(task.sessionId)
            return TaskOutcome.SUCCESS_UPLOADED
        } catch (e: TelegramException) {
            Log.e(TAG, "TelegramException uploading ${relation.media.filename}: ${e.message}", e)
            return when {
                isFloodWaitError(e.code, e.message) -> {
                    pacingMultiplier = (pacingMultiplier * 2).coerceAtMost(4)
                    cleanUploadsSinceSlowdown = 0
                    val waitSeconds = (parseWaitSeconds(e.message ?: "") + 2L).coerceIn(15L, 86_400L)
                    val resumeAt = System.currentTimeMillis() + waitSeconds * 1000L
                    _floodWaitState.value = FloodWaitState.Waiting(resumeAt)
                    _waitingReason.value = "Telegram rate limit — auto-resuming in ${waitSeconds}s"

                    unifiedMediaDao.updateBackupStatus(relation.media.id, BackupStatus.PENDING_BACKUP.name)
                    backupTaskDao.updateTaskState(
                        taskId = task.taskId,
                        state = "FLOOD_WAIT",
                        lastError = "Telegram rate limit (${waitSeconds}s)",
                        nextAttemptTimestamp = resumeAt,
                        retryCount = task.retryCount + 1,
                    )
                    runCatching { workScheduler.scheduleDelayed(waitSeconds, bypassWifiOnly = bypassWifiOnly) }
                    TaskOutcome.GLOBAL_PAUSE
                }
                isAccountRestrictionError(e.code, e.message) -> {
                    unifiedMediaDao.updateBackupStatus(relation.media.id, BackupStatus.FAILED.name)
                    backupTaskDao.updateTaskState(task.taskId, "ACCOUNT_RESTRICTED", lastError = e.message)
                    updateSessionProgressForTask(task.sessionId)
                    TaskOutcome.GLOBAL_PAUSE
                }
                else -> {
                    val backoffSec = (1 shl minOf(task.retryCount, 6)) * 5L
                    unifiedMediaDao.updateBackupStatus(relation.media.id, BackupStatus.FAILED.name)
                    backupTaskDao.updateTaskState(
                        taskId = task.taskId,
                        state = "FAILED",
                        lastError = e.message ?: "Telegram error ${e.code}",
                        nextAttemptTimestamp = System.currentTimeMillis() + backoffSec * 1000L,
                        retryCount = task.retryCount + 1,
                    )
                    updateSessionProgressForTask(task.sessionId)
                    TaskOutcome.SKIP_AND_CONTINUE
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected error uploading ${relation.media.filename}: ${e.message}", e)
            unifiedMediaDao.updateBackupStatus(relation.media.id, BackupStatus.FAILED.name)
            backupTaskDao.updateTaskState(task.taskId, "FAILED", lastError = e.message ?: "Upload failed")
            updateSessionProgressForTask(task.sessionId)
            return TaskOutcome.SKIP_AND_CONTINUE
        } finally {
            thumbFileToDelete?.delete()
            if (isTempCache) {
                runCatching { File(uploadPath).delete() }
            }
            if (extraTempCacheToDelete != null) {
                runCatching { File(extraTempCacheToDelete).delete() }
            }
            _activeUploadProgress.value = null
        }
    }

    /**
     * Sends [uploadPath] as a Telegram document and waits reliably for either
     * [TdApi.UpdateMessageSendSucceeded] or [TdApi.UpdateMessageSendFailed].
     * Buffers incoming send events before calling [TdApi.SendMessage] so instant
     * completions or failures cannot race ahead of `tempMsgId` assignment.
     */
    private suspend fun sendDocumentAndAwaitResult(
        task: BackupTaskEntity,
        mediaId: String,
        filename: String,
        totalSizeBytes: Long,
        chatId: Long,
        uploadPath: String,
        inputThumbnail: TdApi.InputThumbnail?,
        sessionCompleted: Int,
        sessionTotal: Int,
    ): TdApi.UpdateMessageSendSucceeded = coroutineScope {
        val inputContent = TdApi.InputMessageDocument(
            TdApi.InputFileLocal(uploadPath),
            inputThumbnail,
            true,
            null,
        )

        val outcomesByTempId = ConcurrentHashMap<Long, TdApi.Object>()
        val outcomeSignal = Channel<Unit>(Channel.CONFLATED)
        var trackedFileId = 0
        var lastDbProgressAt = 0L

        val updateCollectorJob = launch(start = CoroutineStart.UNDISPATCHED) {
            client.updates.collect { upd ->
                when (upd) {
                    is TdApi.UpdateMessageSendSucceeded -> {
                        outcomesByTempId[upd.oldMessageId] = upd
                        outcomeSignal.trySend(Unit)
                    }
                    is TdApi.UpdateMessageSendFailed -> {
                        outcomesByTempId[upd.oldMessageId] = upd
                        outcomeSignal.trySend(Unit)
                    }
                    is TdApi.UpdateFile -> {
                        if (trackedFileId != 0 && upd.file.id == trackedFileId) {
                            val uploaded = upd.file.remote.uploadedSize
                            val total = if (upd.file.size > 0L) upd.file.size else totalSizeBytes
                            _activeUploadProgress.value = ActiveUploadProgress(
                                mediaId = mediaId,
                                filename = filename,
                                bytesUploaded = uploaded,
                                totalBytes = total,
                            )
                            notificationHelper.showProgress(
                                filename = filename,
                                completed = sessionCompleted,
                                total = sessionTotal,
                                bytesUploaded = uploaded,
                                totalBytes = total,
                            )
                            val now = System.currentTimeMillis()
                            if (now - lastDbProgressAt >= DB_PROGRESS_THROTTLE_MS || uploaded >= total) {
                                lastDbProgressAt = now
                                backupTaskDao.updateTaskProgress(task.taskId, uploaded)
                            }
                        }
                    }
                }
            }
        }

        try {
            val tempMsg = client.send(TdApi.SendMessage().also {
                it.chatId = chatId
                it.inputMessageContent = inputContent
            }) as TdApi.Message

            val tempMsgId = tempMsg.id
            trackedFileId = (tempMsg.content as? TdApi.MessageDocument)?.document?.document?.id ?: 0

            val result = withTimeout(UPLOAD_TIMEOUT_MS) {
                while (true) {
                    val existing = outcomesByTempId[tempMsgId]
                    if (existing != null) break
                    outcomeSignal.receive()
                }
                outcomesByTempId.getValue(tempMsgId)
            }

            when (result) {
                is TdApi.UpdateMessageSendSucceeded -> result
                is TdApi.UpdateMessageSendFailed -> {
                    throw TelegramException(result.error.code, result.error.message)
                }
                else -> throw IllegalStateException("Unexpected TDLib send update")
            }
        } finally {
            updateCollectorJob.cancel()
        }
    }

    private fun resolveUploadableFilePath(
        mediaId: String,
        filename: String,
        devicePath: String?,
        localUriStr: String?,
        forceCopyToCache: Boolean,
    ): Pair<String, Boolean>? {
        if (!forceCopyToCache && !devicePath.isNullOrBlank()) {
            val f = File(devicePath)
            if (f.exists() && f.length() > 0L && isActuallyReadable(f)) {
                return f.absolutePath to false
            }
        }
        if (!localUriStr.isNullOrBlank()) {
            val uri = Uri.parse(localUriStr)
            if (!forceCopyToCache && uri.scheme == "file" && uri.path != null) {
                val f = File(uri.path!!)
                if (f.exists() && f.length() > 0L && isActuallyReadable(f)) {
                    return f.absolutePath to false
                }
            }
            if (uri.scheme == "content") {
                val safeName = filename.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                val cacheFile = File(context.cacheDir, "upload_${mediaId}_$safeName")
                val copied = runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(cacheFile).use { output -> input.copyTo(output) }
                        true
                    } ?: false
                }.getOrDefault(false)
                if (copied && cacheFile.exists() && cacheFile.length() > 0L) {
                    return cacheFile.absolutePath to true
                }
            }
        }
        return null
    }

    private fun isActuallyReadable(file: File): Boolean {
        return runCatching {
            FileInputStream(file).use { stream -> stream.read() != -1 }
        }.getOrDefault(false)
    }

    private suspend fun updateSessionProgressForTask(sessionId: String) {
        val summary = backupTaskDao.getSessionProgressSummary(sessionId)
        backupTaskDao.updateSessionProgress(
            sessionId = sessionId,
            completedItems = summary.completedCount,
            failedItems = summary.failedCount,
            uploadedBytes = summary.uploadedBytes,
        )

        if (summary.pendingCount == 0 && summary.totalCount > 0) {
            backupTaskDao.updateSessionStatus(sessionId, "COMPLETED")
        }
    }

    private fun parseWaitSeconds(msg: String): Long = extractFloodWaitSeconds(msg)

    private fun computeSha256(path: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65_536)
        File(path).inputStream().use { input ->
            var bytesRead: Int
            while (input.read(buffer).also { bytesRead = it } != -1) {
                digest.update(buffer, 0, bytesRead)
            }
        }
        return "sha256:" + digest.digest().joinToString("") { "%02x".format(it) }
    }
}
