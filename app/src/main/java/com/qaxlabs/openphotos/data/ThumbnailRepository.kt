package com.qaxlabs.openphotos.data

import android.content.Context
import android.util.Log
import com.qaxlabs.openphotos.data.db.UploadedItemEntity
import com.qaxlabs.openphotos.data.util.ThumbnailGenerator
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages downloading and local disk caching of lightweight photo/video thumbnail previews.
 *
 * Ensures TDLib authorization & chat context are ready, refreshes stale message/file references
 * from Telegram servers when needed, supports Document/Photo/Video messages, and falls back
 * to generating thumbnails locally when a Telegram document lacks an embedded thumbnail.
 */
@Singleton
class ThumbnailRepository @Inject constructor(
    private val client: TelegramClient,
    @ApplicationContext private val context: Context,
) {
    companion object {
        private const val TAG = "ThumbnailRepository"
        private const val DOWNLOAD_TIMEOUT_MS = 25_000L
        private const val FALLBACK_MEDIA_MAX_BYTES = 50L * 1024L * 1024L
        private const val MAX_CONCURRENT_THUMB_FETCHES = 4
        private const val RETRY_COOLDOWN_MS = 4_000L
    }

    private val downloadSemaphore = Semaphore(MAX_CONCURRENT_THUMB_FETCHES)
    private val inFlight = ConcurrentHashMap<String, Deferred<File?>>()
    private val lastFailureTimeMs = ConcurrentHashMap<String, Long>()
    private val loadedChats = ConcurrentHashMap.newKeySet<Long>()
    private val thumbsDir = File(context.cacheDir, "vault_thumbnails").also { it.mkdirs() }

    private val _thumbnailPaths = MutableStateFlow<Map<String, String>>(loadExistingCache())
    val thumbnailPaths: StateFlow<Map<String, String>> = _thumbnailPaths.asStateFlow()

    private fun loadExistingCache(): Map<String, String> {
        val map = HashMap<String, String>()
        thumbsDir.listFiles()?.forEach { file ->
            if (file.isFile && file.length() > 0 && file.name.endsWith(".jpg")) {
                val id = file.name.removeSuffix(".jpg")
                map[id] = file.absolutePath
            }
        }
        return map
    }

    fun getCachedThumbnailPath(mediaId: String): String? {
        val safeId = sanitizeId(mediaId)
        _thumbnailPaths.value[mediaId]?.let { path ->
            if (File(path).exists() && File(path).length() > 0) return path
        }
        _thumbnailPaths.value[safeId]?.let { path ->
            if (File(path).exists() && File(path).length() > 0) return path
        }
        val cached = File(thumbsDir, "$safeId.jpg")
        return if (cached.exists() && cached.length() > 0) cached.absolutePath else null
    }

    fun clearFailedCache() {
        lastFailureTimeMs.clear()
        loadedChats.clear()
    }

    suspend fun ensureThumbnail(item: UnifiedMediaItem, forceRetry: Boolean = false): File? = withContext(Dispatchers.IO) {
        val safeId = sanitizeId(item.id)
        val cachedFile = File(thumbsDir, "$safeId.jpg")
        if (cachedFile.exists() && cachedFile.length() > 0) {
            recordCachedPath(item.id, cachedFile.absolutePath)
            return@withContext cachedFile
        }

        val chatId = item.telegramChatId ?: return@withContext null
        val messageId = item.telegramMessageId ?: return@withContext null
        if (messageId == 0L || chatId == 0L) return@withContext null

        if (!forceRetry) {
            val lastFail = lastFailureTimeMs[item.id] ?: 0L
            if (System.currentTimeMillis() - lastFail < RETRY_COOLDOWN_MS) {
                return@withContext null
            }
        }

        val deferred = coroutineScope {
            inFlight[item.id] ?: run {
                val newDeferred = async {
                    fetchRemoteThumbnailInternal(
                        mediaId = item.id,
                        chatId = chatId,
                        messageId = messageId,
                        isVideo = item.mediaType == MediaType.VIDEO,
                        cachedFile = cachedFile,
                    )
                }
                val existing = inFlight.putIfAbsent(item.id, newDeferred)
                if (existing != null) {
                    newDeferred.cancel()
                    existing
                } else {
                    newDeferred
                }
            }
        }

        return@withContext try {
            val file = deferred.await()
            if (file != null && file.exists() && file.length() > 0) {
                lastFailureTimeMs.remove(item.id)
                recordCachedPath(item.id, file.absolutePath)
                file
            } else {
                lastFailureTimeMs[item.id] = System.currentTimeMillis()
                null
            }
        } catch (e: Exception) {
            lastFailureTimeMs[item.id] = System.currentTimeMillis()
            Log.w(TAG, "ensureThumbnail failed for ${item.id}: ${e.message}")
            null
        } finally {
            inFlight.remove(item.id)
        }
    }

    suspend fun getOrFetchThumbnailFile(entity: UploadedItemEntity): File? = withContext(Dispatchers.IO) {
        val safeId = sanitizeId(entity.indexId)
        val cachedFile = File(thumbsDir, "$safeId.jpg")
        if (cachedFile.exists() && cachedFile.length() > 0) {
            recordCachedPath(entity.indexId, cachedFile.absolutePath)
            return@withContext cachedFile
        }

        if (entity.telegramChatId == 0L || entity.telegramMessageId == 0L) return@withContext null

        val result = fetchRemoteThumbnailInternal(
            mediaId = entity.indexId,
            chatId = entity.telegramChatId,
            messageId = entity.telegramMessageId,
            isVideo = entity.mimeType.startsWith("video/"),
            cachedFile = cachedFile,
        )
        if (result != null) {
            recordCachedPath(entity.indexId, result.absolutePath)
        }
        result
    }

    private suspend fun ensureAuthorized(): Boolean {
        if (client.isAuthorized.value) return true
        val state = runCatching { client.send(TdApi.GetAuthorizationState()) }.getOrNull()
        if (state is TdApi.AuthorizationStateReady) return true
        return withTimeoutOrNull(10_000L) { client.isAuthorized.first { it } } == true
    }

    private suspend fun ensureChatLoaded(chatId: Long) {
        if (loadedChats.contains(chatId)) return
        val ok = runCatching {
            client.send(TdApi.GetChat(chatId))
            true
        }.getOrElse {
            if (chatId > 0L) {
                runCatching {
                    client.send(TdApi.CreatePrivateChat(chatId, false))
                    true
                }.getOrDefault(false)
            } else {
                false
            }
        }
        if (ok) loadedChats.add(chatId)
    }

    private suspend fun fetchFreshMessage(chatId: Long, messageId: Long): TdApi.Message? {
        ensureChatLoaded(chatId)

        // Try GetMessage first
        val direct = runCatching {
            client.send(TdApi.GetMessage(chatId, messageId)) as TdApi.Message
        }.getOrNull()
        if (direct != null) return direct

        // Fallback: fetch from server via GetChatHistory around messageId
        val history = runCatching {
            val req = TdApi.GetChatHistory().also {
                it.chatId = chatId
                it.fromMessageId = messageId
                it.offset = -1
                it.limit = 5
                it.onlyLocal = false
            }
            client.send(req) as TdApi.Messages
        }.getOrNull()

        return history?.messages?.firstOrNull { it.id == messageId }
    }

    private suspend fun fetchRemoteThumbnailInternal(
        mediaId: String,
        chatId: Long,
        messageId: Long,
        isVideo: Boolean,
        cachedFile: File,
    ): File? = downloadSemaphore.withPermit {
        if (cachedFile.exists() && cachedFile.length() > 0) return@withPermit cachedFile
        if (!ensureAuthorized()) return@withPermit null

        try {
            var message = fetchFreshMessage(chatId, messageId) ?: return@withPermit null
            val attemptResult = extractAndSaveThumbnail(message, isVideo, cachedFile)
            if (attemptResult != null) return@withPermit attemptResult

            // If file reference was expired in local TDLib cache, force a server refresh and retry once
            val serverHistory = runCatching {
                val req = TdApi.GetChatHistory().also {
                    it.chatId = chatId
                    it.fromMessageId = messageId
                    it.offset = -1
                    it.limit = 3
                    it.onlyLocal = false
                }
                client.send(req) as TdApi.Messages
            }.getOrNull()
            val refreshed = serverHistory?.messages?.firstOrNull { it.id == messageId }
            if (refreshed != null) {
                message = refreshed
                return@withPermit extractAndSaveThumbnail(message, isVideo, cachedFile)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to download thumbnail for $mediaId: ${e.message}", e)
        }
        null
    }

    private suspend fun extractAndSaveThumbnail(
        message: TdApi.Message,
        isVideo: Boolean,
        cachedFile: File,
    ): File? {
        when (val content = message.content) {
            is TdApi.MessageDocument -> {
                val doc = content.document
                val thumb = doc.thumbnail
                if (thumb != null) {
                    val downloadedPath = downloadTdFile(thumb.file, priority = 32)
                    if (downloadedPath != null) {
                        val src = File(downloadedPath)
                        if (src.exists() && src.length() > 0) {
                            if (thumb.format is TdApi.ThumbnailFormatMpeg4) {
                                val generated = ThumbnailGenerator.generateThumbnailFromFile(src, isVideo = true, destFile = cachedFile)
                                if (generated != null) return generated
                            } else {
                                src.copyTo(cachedFile, overwrite = true)
                                return cachedFile
                            }
                        }
                    }
                }

                // Fallback: download document itself if <= 50 MB and generate thumbnail locally
                if (doc.document.size in 1L..FALLBACK_MEDIA_MAX_BYTES) {
                    val fullPath = downloadTdFile(doc.document, priority = 16)
                    if (fullPath != null) {
                        val generated = ThumbnailGenerator.generateThumbnailFromFile(
                            sourceFile = File(fullPath),
                            isVideo = isVideo,
                            destFile = cachedFile,
                        )
                        if (generated != null) return generated
                    }
                }
            }

            is TdApi.MessagePhoto -> {
                val sizes = content.photo.sizes
                val preferred = sizes
                    .sortedBy { it.width * it.height }
                    .firstOrNull { it.width >= 200 || it.height >= 200 }
                    ?: sizes.maxByOrNull { it.width * it.height }
                if (preferred != null) {
                    val path = downloadTdFile(preferred.photo, priority = 32)
                    if (path != null) {
                        val src = File(path)
                        if (src.exists() && src.length() > 0) {
                            src.copyTo(cachedFile, overwrite = true)
                            return cachedFile
                        }
                    }
                }
            }

            is TdApi.MessageVideo -> {
                val thumb = content.video.thumbnail
                if (thumb != null) {
                    val path = downloadTdFile(thumb.file, priority = 32)
                    if (path != null) {
                        val src = File(path)
                        if (src.exists() && src.length() > 0) {
                            if (thumb.format is TdApi.ThumbnailFormatMpeg4) {
                                val generated = ThumbnailGenerator.generateThumbnailFromFile(src, isVideo = true, destFile = cachedFile)
                                if (generated != null) return generated
                            } else {
                                src.copyTo(cachedFile, overwrite = true)
                                return cachedFile
                            }
                        }
                    }
                }
                if (content.video.video.size in 1L..FALLBACK_MEDIA_MAX_BYTES) {
                    val fullPath = downloadTdFile(content.video.video, priority = 16)
                    if (fullPath != null) {
                        val generated = ThumbnailGenerator.generateThumbnailFromFile(
                            sourceFile = File(fullPath),
                            isVideo = true,
                            destFile = cachedFile,
                        )
                        if (generated != null) return generated
                    }
                }
            }

            else -> Log.d(TAG, "Unsupported message content for thumbnail: ${content.javaClass.simpleName}")
        }
        return null
    }

    /**
     * Downloads a TDLib file asynchronously via [UpdateFile] without blocking 25s if TDLib returns an error.
     */
    private suspend fun downloadTdFile(file: TdApi.File, priority: Int = 32): String? = coroutineScope {
        if (file.local.isDownloadingCompleted && file.local.path.isNotEmpty()) {
            val f = File(file.local.path)
            if (f.exists() && f.length() > 0) return@coroutineScope f.absolutePath
        }

        val completedDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeoutOrNull(DOWNLOAD_TIMEOUT_MS) {
                client.updates
                    .filterIsInstance<TdApi.UpdateFile>()
                    .filter { it.file.id == file.id && (it.file.local.isDownloadingCompleted || !it.file.local.isDownloadingActive) }
                    .first { it.file.local.isDownloadingCompleted && it.file.local.path.isNotEmpty() }
            }
        }

        val startResult = try {
            client.send(TdApi.DownloadFile(file.id, priority, 0, 0, false)) as? TdApi.File
        } catch (e: Exception) {
            completedDeferred.cancel()
            Log.w(TAG, "DownloadFile(${file.id}) rejected immediately: ${e.message}")
            return@coroutineScope null
        }

        if (startResult != null && startResult.local.isDownloadingCompleted && startResult.local.path.isNotEmpty()) {
            completedDeferred.cancel()
            val f = File(startResult.local.path)
            if (f.exists() && f.length() > 0) return@coroutineScope f.absolutePath
        }

        val updateCompleted = completedDeferred.await()
        if (updateCompleted != null && updateCompleted.file.local.path.isNotEmpty()) {
            val f = File(updateCompleted.file.local.path)
            if (f.exists() && f.length() > 0) return@coroutineScope f.absolutePath
        }

        val checked = runCatching { client.send(TdApi.GetFile(file.id)) as? TdApi.File }.getOrNull()
        if (checked != null && checked.local.isDownloadingCompleted && checked.local.path.isNotEmpty()) {
            val f = File(checked.local.path)
            if (f.exists() && f.length() > 0) return@coroutineScope f.absolutePath
        }
        null
    }

    private fun recordCachedPath(id: String, path: String) {
        val safeId = sanitizeId(id)
        _thumbnailPaths.update { current ->
            if (current[id] == path && current[safeId] == path) current
            else current + (id to path) + (safeId to path)
        }
    }

    private fun sanitizeId(id: String): String = id.replace(Regex("[^a-zA-Z0-9._-]"), "_")
}
