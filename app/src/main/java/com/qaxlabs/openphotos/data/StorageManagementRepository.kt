package com.qaxlabs.openphotos.data

import android.app.RecoverableSecurityException
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import com.qaxlabs.openphotos.data.db.UnifiedMediaDao
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Statistics snapshot for the storage dashboard.
 */
data class StorageStats(
    val localCount: Int = 0,
    val cloudCount: Int = 0,
    val backedUpCount: Int = 0,
    val remoteOnlyCount: Int = 0,
    val localOnlyCount: Int = 0,
    val pendingCount: Int = 0,
    val failedCount: Int = 0,
    val totalLocalBytes: Long = 0L,
    val totalCloudBytes: Long = 0L,
    val thumbnailCacheBytes: Long = 0L,
    val fullresCacheBytes: Long = 0L,
    val recoverableBytes: Long = 0L,
)

/**
 * Result of requesting local device file deletion (supporting Android 11+ Scoped Storage consent).
 */
sealed interface LocalDeletionOutcome {
    data class Completed(val freedBytes: Long, val deletedCount: Int) : LocalDeletionOutcome
    data class RequiresConfirmation(
        val intentSender: IntentSender,
        val mediaIds: List<String>,
        val expectedFreedBytes: Long,
    ) : LocalDeletionOutcome
}

/**
 * Repository managing independent local/cloud deletion, Scoped Storage delete requests,
 * trash/restore, space recovery, cache cleanup, and storage analytics.
 */
@Singleton
class StorageManagementRepository @Inject constructor(
    private val client: TelegramClient,
    private val unifiedMediaDao: UnifiedMediaDao,
    private val indexRepository: IndexRepository,
    @ApplicationContext private val context: Context,
) {
    companion object {
        private const val TAG = "StorageManagementRepo"
    }

    /**
     * Attempts to delete a local device file (via File.delete or ContentResolver.delete)
     * while preserving any Telegram cloud copy.
     */
    suspend fun deleteDeviceCopy(item: UnifiedMediaItem): Boolean = withContext(Dispatchers.IO) {
        val deleted = tryDeleteLocalFileDirect(item.devicePath, item.localUri)
        if (deleted) {
            markLocalCopyRemovedInDb(item.id)
        }
        deleted
    }

    /**
     * Attempts to delete local copies for [items] and returns a [LocalDeletionOutcome].
     * On Android 11+ (API 30+), if direct deletion is blocked by Scoped Storage,
     * returns [LocalDeletionOutcome.RequiresConfirmation] with a system [IntentSender].
     */
    suspend fun deleteDeviceCopiesWithConsent(items: List<UnifiedMediaItem>): LocalDeletionOutcome = withContext(Dispatchers.IO) {
        var freedBytes = 0L
        var deletedCount = 0
        val needsConsentUris = mutableListOf<Uri>()
        val needsConsentIds = mutableListOf<String>()
        var expectedConsentBytes = 0L

        for (item in items) {
            val uri = item.localUri
            if (tryDeleteLocalFileDirect(item.devicePath, uri)) {
                freedBytes += item.sizeBytes
                deletedCount++
                markLocalCopyRemovedInDb(item.id)
            } else if (uri != null && uri.scheme == "content") {
                needsConsentUris.add(uri)
                needsConsentIds.add(item.id)
                expectedConsentBytes += item.sizeBytes
            }
        }

        if (needsConsentUris.isNotEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val pendingIntent = MediaStore.createDeleteRequest(context.contentResolver, needsConsentUris)
            return@withContext LocalDeletionOutcome.RequiresConfirmation(
                intentSender = pendingIntent.intentSender,
                mediaIds = needsConsentIds,
                expectedFreedBytes = expectedConsentBytes,
            )
        }

        LocalDeletionOutcome.Completed(freedBytes, deletedCount)
    }

    /**
     * Finalizes Room state after the user grants Scoped Storage delete confirmation.
     */
    suspend fun confirmDeviceCopiesDeleted(mediaIds: List<String>) = withContext(Dispatchers.IO) {
        for (id in mediaIds) {
            markLocalCopyRemovedInDb(id)
        }
    }

    private suspend fun markLocalCopyRemovedInDb(mediaId: String) {
        val relation = unifiedMediaDao.getById(mediaId) ?: return
        val hasRemote = relation.remoteMetadata != null && relation.remoteMetadata.telegramMessageId != 0L
        if (hasRemote) {
            unifiedMediaDao.clearLocalMetadataAndMarkRemoteOnly(mediaId)
        } else {
            unifiedMediaDao.deleteById(mediaId)
        }
    }

    private fun tryDeleteLocalFileDirect(devicePath: String?, localUri: Uri?): Boolean {
        if (localUri != null && localUri.scheme == "content") {
            val rows = runCatching {
                context.contentResolver.delete(localUri, null, null)
            }.getOrElse { e ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && e is RecoverableSecurityException) {
                    Log.d(TAG, "RecoverableSecurityException for $localUri")
                }
                0
            }
            if (rows > 0) return true
        }
        if (!devicePath.isNullOrBlank()) {
            val file = File(devicePath)
            if (!file.exists()) return true
            if (file.delete()) return true
        }
        return false
    }

    /**
     * Deletes the Telegram cloud copy while preserving the local file on device.
     */
    suspend fun deleteCloudCopy(item: UnifiedMediaItem): Boolean = withContext(Dispatchers.IO) {
        var cloudDeleted = false
        val chatId = item.telegramChatId
        val msgId = item.telegramMessageId

        if (chatId != null && msgId != null && msgId != 0L) {
            try {
                val req = TdApi.DeleteMessages(chatId, longArrayOf(msgId), true)
                client.send(req)
                cloudDeleted = true
                Log.i(TAG, "Deleted Telegram document message id=$msgId from channel $chatId")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to delete Telegram message: ${e.message}", e)
            }
        }

        val relation = unifiedMediaDao.getById(item.id)
        if (relation != null) {
            if (relation.localMetadata != null) {
                unifiedMediaDao.clearRemoteMetadataAndMarkLocalOnly(item.id)
            } else {
                unifiedMediaDao.deleteById(item.id)
            }
        }

        indexRepository.pushFullSnapshot()
        cloudDeleted
    }

    /**
     * Deletes both local device file and Telegram cloud copy permanently.
     */
    suspend fun deleteEverywhere(item: UnifiedMediaItem): Boolean = withContext(Dispatchers.IO) {
        val localSuccess = deleteDeviceCopy(item)
        val cloudSuccess = deleteCloudCopy(item)
        unifiedMediaDao.deleteById(item.id)
        indexRepository.pushFullSnapshot()
        localSuccess || cloudSuccess
    }

    suspend fun moveToTrash(mediaIds: List<String>) = withContext(Dispatchers.IO) {
        mediaIds.forEach { unifiedMediaDao.setTrashState(it, true) }
        indexRepository.pushFullSnapshot()
    }

    suspend fun restoreFromTrash(mediaIds: List<String>) = withContext(Dispatchers.IO) {
        mediaIds.forEach { unifiedMediaDao.setTrashState(it, false) }
        indexRepository.pushFullSnapshot()
    }

    /**
     * Identifies verified backed-up items and deletes local files to free up space.
     * Supports Android 11+ Scoped Storage confirmation if needed.
     */
    suspend fun freeUpSpaceWithConsent(): LocalDeletionOutcome = withContext(Dispatchers.IO) {
        val allRelations = unifiedMediaDao.getAllMediaSnapshot()
        val candidates = allRelations
            .map { it.toDomain() }
            .filter {
                it.backupStatus == BackupStatus.BACKED_UP &&
                    it.telegramMessageId != null &&
                    it.telegramMessageId != 0L &&
                    (it.localUri != null || !it.devicePath.isNullOrBlank())
            }
        deleteDeviceCopiesWithConsent(candidates)
    }

    /**
     * Legacy helper for non-UI callers.
     */
    suspend fun freeUpSpace(): Long = withContext(Dispatchers.IO) {
        when (val outcome = freeUpSpaceWithConsent()) {
            is LocalDeletionOutcome.Completed -> outcome.freedBytes
            is LocalDeletionOutcome.RequiresConfirmation -> 0L
        }
    }

    /**
     * Clears cached thumbnails and downloaded full-res files in `<cacheDir>`.
     */
    suspend fun clearCache(): Long = withContext(Dispatchers.IO) {
        var cleared = 0L
        listOf("vault_thumbnails", "vault_fullres").forEach { dirName ->
            val dir = File(context.cacheDir, dirName)
            if (dir.exists()) {
                dir.walkTopDown().filter { it.isFile }.forEach { f ->
                    val len = f.length()
                    if (f.delete()) cleared += len
                }
            }
        }
        cleared
    }

    /**
     * Calculates storage statistics for the dashboard.
     */
    suspend fun calculateStorageStats(): StorageStats = withContext(Dispatchers.IO) {
        val relations = unifiedMediaDao.getAllMediaSnapshot()
        var localCount = 0
        var cloudCount = 0
        var backedUpCount = 0
        var remoteOnlyCount = 0
        var localOnlyCount = 0
        var pendingCount = 0
        var failedCount = 0
        var totalLocalBytes = 0L
        var totalCloudBytes = 0L
        var recoverableBytes = 0L

        for (rel in relations) {
            val status = rel.media.backupStatus
            val isLocal = rel.localMetadata != null
            val isRemote = rel.remoteMetadata != null && rel.remoteMetadata.telegramMessageId != 0L

            if (isLocal) {
                localCount++
                totalLocalBytes += rel.media.sizeBytes
            }
            if (isRemote) {
                cloudCount++
                totalCloudBytes += rel.media.sizeBytes
            }

            when (status) {
                BackupStatus.BACKED_UP.name -> {
                    backedUpCount++
                    if (isLocal && isRemote) {
                        recoverableBytes += rel.media.sizeBytes
                    }
                }
                BackupStatus.REMOTE_ONLY.name -> remoteOnlyCount++
                BackupStatus.LOCAL_ONLY.name -> localOnlyCount++
                BackupStatus.PENDING_BACKUP.name, BackupStatus.UPLOADING.name -> pendingCount++
                BackupStatus.FAILED.name -> failedCount++
            }
        }

        val thumbsDir = File(context.cacheDir, "vault_thumbnails")
        val fullresDir = File(context.cacheDir, "vault_fullres")

        val thumbBytes = thumbsDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val fullresBytes = fullresDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

        StorageStats(
            localCount = localCount,
            cloudCount = cloudCount,
            backedUpCount = backedUpCount,
            remoteOnlyCount = remoteOnlyCount,
            localOnlyCount = localOnlyCount,
            pendingCount = pendingCount,
            failedCount = failedCount,
            totalLocalBytes = totalLocalBytes,
            totalCloudBytes = totalCloudBytes,
            thumbnailCacheBytes = thumbBytes,
            fullresCacheBytes = fullresBytes,
            recoverableBytes = recoverableBytes,
        )
    }
}
