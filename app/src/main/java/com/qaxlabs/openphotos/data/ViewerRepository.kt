package com.qaxlabs.openphotos.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.FileProvider
import com.qaxlabs.openphotos.data.db.UploadedItemEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.drinkless.tdlib.TdApi
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** State of full-resolution file retrieval for the detail viewer. */
sealed interface ViewerFileState {
    /** No fetch started for this item. */
    data object Idle : ViewerFileState

    /** TDLib download in progress: 0.0 – 1.0 progress. */
    data class Loading(val progress: Float = 0f) : ViewerFileState

    /** Full file is ready at [localPath] (may be filesystem path or content:// URI string). */
    data class Ready(val localPath: String) : ViewerFileState

    /** Fetch failed. */
    data class Error(val message: String) : ViewerFileState
}

/**
 * Manages full-resolution Telegram file downloads, sharing, and MediaStore export
 * for the Google Photos-style detail viewer.
 */
@Singleton
class ViewerRepository @Inject constructor(
    private val client: TelegramClient,
    @ApplicationContext private val context: Context,
) {
    companion object {
        private const val TAG = "ViewerRepository"
        private const val DOWNLOAD_TIMEOUT_MS = 180_000L
    }

    private val fullresDir = File(context.cacheDir, "vault_fullres").also { it.mkdirs() }

    private val _stateMap = MutableStateFlow<Map<String, ViewerFileState>>(emptyMap())
    val stateMap: StateFlow<Map<String, ViewerFileState>> = _stateMap.asStateFlow()

    fun stateFor(indexId: String): ViewerFileState =
        _stateMap.value[indexId] ?: ViewerFileState.Idle

    private fun updateState(indexId: String, state: ViewerFileState) {
        _stateMap.value = _stateMap.value + (indexId to state)
    }

    suspend fun fetchFullResolution(item: UnifiedMediaItem, forceRetry: Boolean = false) = withContext(Dispatchers.IO) {
        val indexId = item.id
        val current = stateFor(indexId)
        if (!forceRetry && current is ViewerFileState.Ready) return@withContext
        if (current is ViewerFileState.Loading) return@withContext

        // 1. Verify local device path if present
        if (!item.devicePath.isNullOrBlank()) {
            val file = File(item.devicePath)
            if (file.exists() && file.canRead() && file.length() > 0) {
                updateState(indexId, ViewerFileState.Ready(file.absolutePath))
                return@withContext
            }
        }

        // 2. Verify content:// URI if accessible on this device
        val localUri = item.localUri
        if (localUri != null && localUri.scheme == "content") {
            val accessible = runCatching {
                context.contentResolver.openAssetFileDescriptor(localUri, "r")?.use { true } ?: false
            }.getOrDefault(false)
            if (accessible) {
                updateState(indexId, ViewerFileState.Ready(localUri.toString()))
                return@withContext
            }
        } else if (localUri != null && localUri.scheme == "file") {
            val path = localUri.path
            if (!path.isNullOrBlank() && File(path).exists() && File(path).length() > 0) {
                updateState(indexId, ViewerFileState.Ready(path))
                return@withContext
            }
        }

        // 3. Check cached full-res directory
        val ext = extensionFor(item.filename, item.mimeType)
        val safeId = indexId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val cacheFile = File(fullresDir, "${safeId}.${ext}")
        if (cacheFile.exists() && cacheFile.length() > 0) {
            updateState(indexId, ViewerFileState.Ready(cacheFile.absolutePath))
            return@withContext
        }

        // 4. Download from Telegram
        val chatId = item.telegramChatId
        val messageId = item.telegramMessageId
        if (chatId == null || chatId == 0L || messageId == null || messageId == 0L) {
            updateState(indexId, ViewerFileState.Error("Cloud reference missing (chatId=$chatId, msgId=$messageId)"))
            return@withContext
        }

        downloadFromTelegram(
            indexId = indexId,
            chatId = chatId,
            messageId = messageId,
            cacheFile = cacheFile,
        )
    }

    suspend fun fetchFullResolution(entity: UploadedItemEntity) {
        val item = UnifiedMediaItem(
            id = entity.indexId,
            filename = entity.displayName,
            mimeType = entity.mimeType,
            mediaType = if (entity.mimeType.startsWith("video/")) MediaType.VIDEO else MediaType.IMAGE,
            sizeBytes = entity.sizeBytes,
            createdAt = entity.takenAt,
            sha256 = entity.sha256,
            backupStatus = BackupStatus.BACKED_UP,
            localUri = entity.localUri.takeIf { it.isNotBlank() }?.let { Uri.parse(it) },
            telegramChatId = entity.telegramChatId,
            telegramMessageId = entity.telegramMessageId,
            thumbnailRemoteId = entity.thumbnailRemoteId,
            uploadedAt = entity.uploadedAt,
        )
        fetchFullResolution(item)
    }

    private suspend fun ensureChatLoaded(chatId: Long) {
        runCatching { client.send(TdApi.GetChat(chatId)) }
            .onFailure {
                if (chatId > 0L) {
                    runCatching { client.send(TdApi.CreatePrivateChat(chatId, false)) }
                }
            }
    }

    private suspend fun fetchFreshMessage(chatId: Long, messageId: Long): Result<TdApi.Message> {
        ensureChatLoaded(chatId)
        val direct = runCatching {
            client.send(TdApi.GetMessage(chatId, messageId)) as TdApi.Message
        }
        if (direct.isSuccess) return direct

        val history = runCatching {
            val req = TdApi.GetChatHistory().also {
                it.chatId = chatId
                it.fromMessageId = 0L
                it.offset = 0
                it.limit = 100
                it.onlyLocal = false
            }
            val msgs = client.send(req) as TdApi.Messages
            msgs.messages.firstOrNull { it.id == messageId }
                ?: throw (direct.exceptionOrNull() ?: IllegalStateException("Message #$messageId not found in vault channel"))
        }
        return if (history.isSuccess) history else direct
    }

    private suspend fun downloadFromTelegram(
        indexId: String,
        chatId: Long,
        messageId: Long,
        cacheFile: File,
    ) = withContext(Dispatchers.IO) {
        updateState(indexId, ViewerFileState.Loading(0f))
        try {
            if (!client.isAuthorized.value) {
                val auth = runCatching { client.send(TdApi.GetAuthorizationState()) }.getOrNull()
                if (auth !is TdApi.AuthorizationStateReady) {
                    withTimeoutOrNull(10_000L) { client.isAuthorized.first { it } }
                }
            }

            val messageResult = fetchFreshMessage(chatId, messageId)
            val message = messageResult.getOrNull()
            if (message == null) {
                val errMsg = messageResult.exceptionOrNull()?.message ?: "Could not reach Telegram message"
                updateState(indexId, ViewerFileState.Error(errMsg))
                return@withContext
            }

            var file = extractFileFromMessage(message)
            if (file == null) {
                updateState(indexId, ViewerFileState.Error("Unsupported Telegram message format"))
                return@withContext
            }

            val firstPath = downloadTdFileWithProgress(indexId, file)
            val resolvedPath = if (firstPath != null) {
                firstPath
            } else {
                // Refresh message from server in case file_reference expired and retry once
                val refreshed = runCatching {
                    val req = TdApi.GetChatHistory().also {
                        it.chatId = chatId
                        it.fromMessageId = messageId
                        it.offset = -1
                        it.limit = 3
                        it.onlyLocal = false
                    }
                    (client.send(req) as TdApi.Messages).messages.firstOrNull { it.id == messageId }
                }.getOrNull()
                val refreshedFile = refreshed?.let { extractFileFromMessage(it) }
                if (refreshedFile != null) {
                    downloadTdFileWithProgress(indexId, refreshedFile)
                } else null
            }

            if (resolvedPath == null) {
                updateState(indexId, ViewerFileState.Error("Download failed or timed out"))
                return@withContext
            }

            val srcFile = File(resolvedPath)
            if (srcFile.exists() && srcFile.length() > 0) {
                srcFile.copyTo(cacheFile, overwrite = true)
                updateState(indexId, ViewerFileState.Ready(cacheFile.absolutePath))
                Log.d(TAG, "Full-res cached: ${cacheFile.name}")
            } else {
                updateState(indexId, ViewerFileState.Error("Downloaded file is missing or empty"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "downloadFromTelegram failed for $indexId", e)
            updateState(indexId, ViewerFileState.Error(e.message ?: "Download failed"))
        }
    }

    private fun extractFileFromMessage(message: TdApi.Message): TdApi.File? {
        return when (val content = message.content) {
            is TdApi.MessageDocument -> content.document.document
            is TdApi.MessagePhoto -> content.photo.sizes.maxByOrNull { it.width * it.height }?.photo
            is TdApi.MessageVideo -> content.video.video
            else -> null
        }
    }

    private suspend fun downloadTdFileWithProgress(indexId: String, file: TdApi.File): String? = coroutineScope {
        if (file.local.isDownloadingCompleted && file.local.path.isNotEmpty()) {
            val f = File(file.local.path)
            if (f.exists() && f.length() > 0) return@coroutineScope f.absolutePath
        }

        val fileId = file.id
        val completedDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeoutOrNull(DOWNLOAD_TIMEOUT_MS) {
                client.updates
                    .filterIsInstance<TdApi.UpdateFile>()
                    .first { update ->
                        val f = update.file
                        if (f.id == fileId) {
                            if (!f.local.isDownloadingCompleted && f.expectedSize > 0) {
                                val progress = (f.local.downloadedSize.toFloat() / f.expectedSize.toFloat()).coerceIn(0f, 1f)
                                updateState(indexId, ViewerFileState.Loading(progress))
                            }
                            f.local.isDownloadingCompleted && f.local.path.isNotEmpty()
                        } else false
                    }
            }
        }

        val startFile = try {
            client.send(TdApi.DownloadFile(fileId, 32, 0, 0, false)) as? TdApi.File
        } catch (e: Exception) {
            completedDeferred.cancel()
            Log.w(TAG, "DownloadFile($fileId) failed immediately: ${e.message}")
            return@coroutineScope null
        }

        if (startFile != null && startFile.local.isDownloadingCompleted && startFile.local.path.isNotEmpty()) {
            completedDeferred.cancel()
            val f = File(startFile.local.path)
            if (f.exists() && f.length() > 0) return@coroutineScope f.absolutePath
        }

        val completed = completedDeferred.await()
        if (completed != null && completed.file.local.path.isNotEmpty()) {
            val f = File(completed.file.local.path)
            if (f.exists() && f.length() > 0) return@coroutineScope f.absolutePath
        }

        val checked = runCatching { client.send(TdApi.GetFile(fileId)) as? TdApi.File }.getOrNull()
        if (checked != null && checked.local.isDownloadingCompleted && checked.local.path.isNotEmpty()) {
            val f = File(checked.local.path)
            if (f.exists() && f.length() > 0) return@coroutineScope f.absolutePath
        }
        null
    }

    suspend fun getShareableUri(item: UnifiedMediaItem): Uri? = withContext(Dispatchers.IO) {
        val currentState = stateFor(item.id)
        if (currentState is ViewerFileState.Ready) {
            val path = currentState.localPath
            if (path.startsWith("content://")) {
                return@withContext Uri.parse(path)
            }
            val file = File(path)
            if (file.exists()) {
                return@withContext FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file,
                )
            }
        }

        if (item.localUri != null && item.localUri.scheme == "content") {
            return@withContext item.localUri
        }

        if (!item.devicePath.isNullOrBlank()) {
            val f = File(item.devicePath)
            if (f.exists()) {
                return@withContext FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    f,
                )
            }
        }

        fetchFullResolution(item)
        val after = stateFor(item.id)
        if (after is ViewerFileState.Ready) {
            val path = after.localPath
            return@withContext if (path.startsWith("content://")) {
                Uri.parse(path)
            } else {
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", File(path))
            }
        }
        null
    }

    suspend fun saveToMediaStore(
        filename: String,
        mimeType: String,
        createdAtMillis: Long,
        localPath: String,
    ): Uri? = withContext(Dispatchers.IO) {
        try {
            if (localPath.startsWith("content://")) {
                return@withContext Uri.parse(localPath)
            }
            val srcFile = File(localPath)
            if (!srcFile.exists()) return@withContext null

            val contentValues = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                if (createdAtMillis > 0L) {
                    put(MediaStore.MediaColumns.DATE_TAKEN, createdAtMillis)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val relativePath = if (mimeType.startsWith("video/")) {
                        "${Environment.DIRECTORY_MOVIES}/OpenPhotos"
                    } else {
                        "${Environment.DIRECTORY_PICTURES}/OpenPhotos"
                    }
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
            }

            val collection = if (mimeType.startsWith("video/")) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                } else {
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                }
            } else {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                } else {
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                }
            }

            val resolver = context.contentResolver
            val uri = resolver.insert(collection, contentValues) ?: return@withContext null

            resolver.openOutputStream(uri)?.use { out ->
                srcFile.inputStream().use { it.copyTo(out) }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val updateValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                resolver.update(uri, updateValues, null, null)
            }

            Log.d(TAG, "Saved to MediaStore: $uri")
            uri
        } catch (e: Exception) {
            Log.e(TAG, "saveToMediaStore failed for $filename", e)
            null
        }
    }

    suspend fun saveToMediaStore(
        entity: UploadedItemEntity,
        localPath: String,
    ): Uri? = saveToMediaStore(
        filename = entity.displayName,
        mimeType = entity.mimeType,
        createdAtMillis = entity.takenAt,
        localPath = localPath,
    )

    private fun extensionFor(filename: String, mimeType: String): String {
        val fromName = filename.substringAfterLast('.', "").lowercase()
        if (fromName.isNotBlank() && fromName.length <= 5) return fromName
        return mimeType.substringAfterLast('/').ifBlank { "bin" }
    }
}
