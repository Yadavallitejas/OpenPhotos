package com.qaxlabs.openphotos.data.engine

import android.util.Log
import com.qaxlabs.openphotos.data.BackupStatus
import com.qaxlabs.openphotos.data.TelegramClient
import com.qaxlabs.openphotos.data.VaultChannelRepository
import com.qaxlabs.openphotos.data.VaultIndex
import com.qaxlabs.openphotos.data.VaultIndexV2Spec
import com.qaxlabs.openphotos.data.db.MediaEntity
import com.qaxlabs.openphotos.data.db.RemoteMediaMetadataEntity
import com.qaxlabs.openphotos.data.db.UnifiedMediaDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Reconciles orphaned Telegram upload messages across the full Vault channel history
 * (uploads that succeeded to Telegram but weren't registered in the local/remote index,
 * or media sent directly to the OpenPhotos Vault channel).
 */
@Singleton
class OrphanedUploadReconciler @Inject constructor(
    private val client: TelegramClient,
    private val vaultChannelRepository: VaultChannelRepository,
    private val unifiedMediaDao: UnifiedMediaDao,
) {
    companion object {
        private const val TAG = "OrphanedUploadReconciler"
        private const val PAGE_LIMIT = 100
        private const val MAX_PAGES = 50
    }

    private data class ExtractedRemoteMedia(
        val fileName: String,
        val mimeType: String,
        val sizeBytes: Long,
        val isVideo: Boolean,
        val width: Int,
        val height: Int,
        val durationMs: Long,
        val remoteThumbId: String?,
    )

    suspend fun reconcileOrphanedUploads(): Int = withContext(Dispatchers.IO) {
        var reconciledCount = 0
        try {
            val chatId = vaultChannelRepository.getOrCreateVaultChannel()
            var fromMessageId = 0L

            for (page in 0 until MAX_PAGES) {
                val historyReq = TdApi.GetChatHistory().also {
                    it.chatId = chatId
                    it.fromMessageId = fromMessageId
                    it.offset = 0
                    it.limit = PAGE_LIMIT
                    it.onlyLocal = false
                }

                val messagesResult = runCatching {
                    client.send(historyReq) as TdApi.Messages
                }.getOrNull() ?: break

                val messages = messagesResult.messages
                if (messages.isEmpty()) break

                for (msg in messages) {
                    val extracted = extractMediaFromMessage(msg) ?: continue

                    // Skip index snapshots and journal files
                    if (isIndexOrJournalFile(extracted.fileName)) continue

                    // Deduplicate by telegramMessageId first
                    if (unifiedMediaDao.findByTelegramMessageId(msg.id) != null) continue

                    val deterministicId = "tg_${chatId}_${msg.id}"
                    if (unifiedMediaDao.getById(deterministicId) != null) continue

                    // Check if a matching local item already exists by filename + size
                    val existingLocal = if (extracted.sizeBytes > 0L) {
                        unifiedMediaDao.findByFilenameAndSize(extracted.fileName, extracted.sizeBytes)
                    } else null

                    val takenAt = msg.date * 1_000L

                    if (existingLocal != null && existingLocal.remoteMetadata == null) {
                        val updatedMedia = existingLocal.media.copy(
                            backupStatus = if (existingLocal.localMetadata != null) {
                                BackupStatus.BACKED_UP.name
                            } else {
                                BackupStatus.REMOTE_ONLY.name
                            },
                            width = if (existingLocal.media.width > 0) existingLocal.media.width else extracted.width,
                            height = if (existingLocal.media.height > 0) existingLocal.media.height else extracted.height,
                            durationMs = if (existingLocal.media.durationMs > 0) existingLocal.media.durationMs else extracted.durationMs,
                        )
                        val remoteMeta = RemoteMediaMetadataEntity(
                            mediaId = existingLocal.media.id,
                            telegramChatId = chatId,
                            telegramMessageId = msg.id,
                            thumbnailRemoteId = extracted.remoteThumbId,
                            uploadedAt = takenAt,
                        )
                        unifiedMediaDao.upsertUnifiedMedia(updatedMedia, existingLocal.localMetadata, remoteMeta)
                    } else {
                        val mediaEntity = MediaEntity(
                            id = deterministicId,
                            filename = extracted.fileName,
                            mimeType = extracted.mimeType,
                            mediaType = if (extracted.isVideo) "VIDEO" else "IMAGE",
                            sizeBytes = extracted.sizeBytes,
                            width = extracted.width,
                            height = extracted.height,
                            durationMs = extracted.durationMs,
                            createdAt = takenAt,
                            modifiedAt = takenAt,
                            sha256 = "sha256:tg_${msg.id}",
                            backupStatus = BackupStatus.REMOTE_ONLY.name,
                        )
                        val remoteMeta = RemoteMediaMetadataEntity(
                            mediaId = deterministicId,
                            telegramChatId = chatId,
                            telegramMessageId = msg.id,
                            thumbnailRemoteId = extracted.remoteThumbId,
                            uploadedAt = takenAt,
                        )
                        unifiedMediaDao.upsertUnifiedMedia(mediaEntity, null, remoteMeta)
                    }

                    reconciledCount++
                    Log.i(TAG, "Reconciled cloud media message id=${msg.id} file='${extracted.fileName}'")
                }

                fromMessageId = messages.last().id
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to reconcile orphaned uploads: ${e.message}", e)
        }
        reconciledCount
    }

    private fun extractMediaFromMessage(msg: TdApi.Message): ExtractedRemoteMedia? {
        return when (val content = msg.content) {
            is TdApi.MessageDocument -> {
                val doc = content.document
                val mime = doc.mimeType.ifEmpty { guessMimeFromName(doc.fileName) }
                val isMedia = mime.startsWith("image/") || mime.startsWith("video/")
                if (!isMedia && isIndexOrJournalFile(doc.fileName)) return null
                // Ignore non-media documents unless they look like photos/videos
                if (!isMedia) return null
                ExtractedRemoteMedia(
                    fileName = doc.fileName.ifEmpty { "DOC_${msg.id}" },
                    mimeType = mime,
                    sizeBytes = doc.document.size,
                    isVideo = mime.startsWith("video/"),
                    width = doc.thumbnail?.width ?: 0,
                    height = doc.thumbnail?.height ?: 0,
                    durationMs = 0L,
                    remoteThumbId = doc.thumbnail?.file?.remote?.id,
                )
            }
            is TdApi.MessagePhoto -> {
                val largest = content.photo.sizes.maxByOrNull { it.width * it.height } ?: return null
                val smallest = content.photo.sizes.minByOrNull { it.width * it.height }
                ExtractedRemoteMedia(
                    fileName = "IMG_${msg.id}.jpg",
                    mimeType = "image/jpeg",
                    sizeBytes = largest.photo.size,
                    isVideo = false,
                    width = largest.width,
                    height = largest.height,
                    durationMs = 0L,
                    remoteThumbId = smallest?.photo?.remote?.id ?: largest.photo.remote.id,
                )
            }
            is TdApi.MessageVideo -> {
                val vid = content.video
                ExtractedRemoteMedia(
                    fileName = vid.fileName.ifEmpty { "VID_${msg.id}.mp4" },
                    mimeType = vid.mimeType.ifEmpty { "video/mp4" },
                    sizeBytes = vid.video.size,
                    isVideo = true,
                    width = vid.width,
                    height = vid.height,
                    durationMs = vid.duration * 1_000L,
                    remoteThumbId = vid.thumbnail?.file?.remote?.id,
                )
            }
            else -> null
        }
    }

    private fun isIndexOrJournalFile(fileName: String): Boolean {
        return fileName == VaultIndex.INDEX_FILENAME ||
            fileName == VaultIndexV2Spec.V1_INDEX_FILENAME ||
            fileName == VaultIndexV2Spec.V2_INDEX_FILENAME ||
            fileName.startsWith(VaultIndexV2Spec.JOURNAL_PREFIX)
    }

    private fun guessMimeFromName(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "heic", "heif" -> "image/heic"
            "avif" -> "image/avif"
            "bmp" -> "image/bmp"
            "dng", "raw" -> "image/x-adobe-dng"
            "gif" -> "image/gif"
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            "webm" -> "video/webm"
            "avi" -> "video/x-msvideo"
            "ts" -> "video/mp2t"
            "3gp" -> "video/3gpp"
            else -> "application/octet-stream"
        }
    }
}
