package com.qaxlabs.openphotos.data

import android.content.Context
import android.net.Uri
import android.util.Log
import com.qaxlabs.openphotos.data.db.AlbumDao
import com.qaxlabs.openphotos.data.db.AlbumEntity
import com.qaxlabs.openphotos.data.db.ItemAlbumCrossRef
import com.qaxlabs.openphotos.data.db.LocalMediaMetadataEntity
import com.qaxlabs.openphotos.data.db.MediaEntity
import com.qaxlabs.openphotos.data.db.RemoteMediaMetadataEntity
import com.qaxlabs.openphotos.data.db.UnifiedMediaDao
import com.qaxlabs.openphotos.data.db.UploadedItemDao
import com.qaxlabs.openphotos.data.db.UploadedItemEntity
import com.qaxlabs.openphotos.data.di.ApplicationScope
import com.qaxlabs.openphotos.data.engine.OrphanedUploadReconciler
import com.qaxlabs.openphotos.data.engine.VaultIndexJournalEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.drinkless.tdlib.TdApi
import java.io.File
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

sealed class SyncState {
    object Idle : SyncState()
    object Syncing : SyncState()
    data class Done(val itemCount: Int) : SyncState()
    data class Error(val message: String) : SyncState()
}

@Singleton
class IndexRepository @Inject constructor(
    private val client: TelegramClient,
    private val dao: UploadedItemDao,
    private val unifiedMediaDao: UnifiedMediaDao,
    private val albumDao: AlbumDao,
    private val secureStore: SecureStore,
    private val vaultChannelRepository: VaultChannelRepository,
    private val journalEngine: VaultIndexJournalEngine,
    private val orphanReconciler: OrphanedUploadReconciler,
    @ApplicationContext private val context: Context,
    @ApplicationScope private val scope: CoroutineScope,
) {
    companion object {
        private const val TAG = "IndexRepository"
        private const val DOWNLOAD_TIMEOUT_MS = 30_000L
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val _syncState = MutableStateFlow<SyncState>(SyncState.Idle)
    val syncState: StateFlow<SyncState> = _syncState.asStateFlow()

    private val pushMutex = Mutex()
    private val syncMutex = Mutex()

    @Volatile
    private var lastSyncFinishedAtMs: Long = 0L

    /**
     * Syncs from Telegram only if [maxAgeMs] has elapsed since the last completed sync.
     */
    suspend fun syncIfStale(maxAgeMs: Long = 30_000L) {
        if (System.currentTimeMillis() - lastSyncFinishedAtMs < maxAgeMs) return
        syncFromRemote()
    }

    /**
     * Pulls the remote index (V1 or V2 + journal deltas) from the Telegram vault channel
     * and merges it cleanly into Room WITHOUT wiping local device media.
     * Also reconciles any untracked media messages directly from channel history.
     */
    suspend fun syncFromRemote() = syncMutex.withLock {
        withContext(Dispatchers.IO) {
            _syncState.value = SyncState.Syncing
            try {
                val chatId = vaultChannelRepository.getOrCreateVaultChannel()
                val discovered = scanForIndexAndJournals(chatId)

                val mergedEntries = LinkedHashMap<String, VaultIndexEntryV2>()
                val restoredAlbums = LinkedHashMap<String, VaultIndexAlbumEntry>()
                val explicitDeletedAlbums = HashSet<String>()
                var snapshotSeq = 0L

                val indexMessage = discovered.snapshotMessage
                if (indexMessage != null) {
                    val jsonText = downloadDocumentText(indexMessage)
                    val docName = (indexMessage.content as? TdApi.MessageDocument)?.document?.fileName ?: ""

                    if (docName == VaultIndexV2Spec.V2_INDEX_FILENAME || jsonText.contains("\"sequenceNumber\"")) {
                        val v2 = json.decodeFromString<VaultIndexV2>(jsonText)
                        snapshotSeq = v2.sequenceNumber
                        journalEngine.updateSequenceWatermark(v2.sequenceNumber)
                        v2.files.forEach { entry ->
                            if (entry.messageId != 0L) {
                                mergedEntries[entry.id] = entry
                            }
                        }
                        v2.albums.forEach { albumEntry ->
                            restoredAlbums[albumEntry.id] = albumEntry
                        }
                    } else {
                        val v1 = json.decodeFromString<VaultIndex>(jsonText)
                        v1.files.forEach { entry ->
                            if (entry.messageId != 0L) {
                                mergedEntries[entry.id] = entry.toV2(chatId)
                            }
                        }
                    }
                    secureStore.setIndexMessageId(indexMessage.id)
                }

                // Replay any journal deltas newer than snapshot
                val parsedDeltas = discovered.journalMessages.mapNotNull { msg ->
                    runCatching {
                        val text = downloadDocumentText(msg)
                        json.decodeFromString<VaultIndexDelta>(text)
                    }.getOrNull()
                }.sortedBy { it.sequenceNumber }

                for (delta in parsedDeltas) {
                    journalEngine.updateSequenceWatermark(delta.sequenceNumber)
                    if (delta.sequenceNumber > snapshotSeq) {
                        delta.addedFiles.forEach { entry ->
                            if (entry.messageId != 0L) mergedEntries[entry.id] = entry
                        }
                        delta.updatedFiles.forEach { entry ->
                            if (entry.messageId != 0L) mergedEntries[entry.id] = entry
                        }
                        delta.deletedFileIds.forEach { deletedId ->
                            mergedEntries.remove(deletedId)
                        }
                        delta.albums.forEach { albumEntry ->
                            restoredAlbums[albumEntry.id] = albumEntry
                            explicitDeletedAlbums.remove(albumEntry.id)
                        }
                        delta.deletedAlbumIds.forEach { deletedAlbumId ->
                            restoredAlbums.remove(deletedAlbumId)
                            explicitDeletedAlbums.add(deletedAlbumId)
                        }
                    }
                }

                // Clean up any invalid/ghost remote records from earlier versions before merging
                unifiedMediaDao.deleteInvalidRemoteMetadata()
                unifiedMediaDao.deleteOrphanedGhostRemoteItems()

                // Merge remote entries into Room first so MediaEntity rows & ID mappings exist before album cross-refs
                val legacyEntities = mutableListOf<UploadedItemEntity>()
                val remoteIdToLocalTargetId = HashMap<String, String>(mergedEntries.size)
                val syncedMediaAlbums = LinkedHashMap<String, List<String>>(mergedEntries.size)

                for (entry in mergedEntries.values) {
                    val mergedId = mergeRemoteEntryIntoRoom(entry, chatId)
                    remoteIdToLocalTargetId[entry.id] = mergedId
                    syncedMediaAlbums[mergedId] = entry.albums
                    legacyEntities.add(entry.toLegacyEntity(chatId, mergedId))
                }

                // Reconcile albums across devices (insert/rename/delete without touching unsynced local-only drafts)
                val hasRemoteIndexState = indexMessage != null || parsedDeltas.isNotEmpty()
                val previouslySyncedAlbumIds = secureStore.getSyncedAlbumIds()
                if (hasRemoteIndexState) {
                    val remoteDeletedAlbums = explicitDeletedAlbums + (previouslySyncedAlbumIds - restoredAlbums.keys)
                    if (remoteDeletedAlbums.isNotEmpty()) {
                        remoteDeletedAlbums.toList().chunked(500).forEach { chunk ->
                            runCatching { albumDao.deleteAlbumsByIds(chunk) }
                        }
                    }

                    for (albumEntry in restoredAlbums.values) {
                        val createdMillis = runCatching { Instant.parse(albumEntry.createdAt).toEpochMilli() }
                            .getOrDefault(System.currentTimeMillis())
                        val rawCover = albumEntry.coverIndexId
                        val resolvedCover = rawCover?.let { coverId ->
                            remoteIdToLocalTargetId[coverId]
                                ?: coverId.takeIf { unifiedMediaDao.getById(it) != null }
                        }
                        albumDao.insertAlbum(
                            AlbumEntity(
                                albumId = albumEntry.id,
                                title = albumEntry.title,
                                createdAt = createdMillis,
                                coverMediaId = resolvedCover,
                            )
                        )
                    }
                    secureStore.setSyncedAlbumIds(restoredAlbums.keys)
                }

                // Reconcile album memberships safely without violating foreign keys
                val validAlbumIds = albumDao.getAllAlbums().map { it.albumId }.toHashSet()
                val crossRefsToInsert = mutableListOf<ItemAlbumCrossRef>()
                for ((mergedMediaId, remoteAlbumIds) in syncedMediaAlbums) {
                    val desiredRemoteAlbumIds = remoteAlbumIds.filter { it in validAlbumIds }.toSet()
                    if (previouslySyncedAlbumIds.isNotEmpty()) {
                        val existingRefs = albumDao.getCrossRefsForMedia(mergedMediaId)
                        val staleAlbumIds = existingRefs
                            .map { it.albumId }
                            .filter { it in previouslySyncedAlbumIds && it !in desiredRemoteAlbumIds }
                        if (staleAlbumIds.isNotEmpty()) {
                            staleAlbumIds.chunked(500).forEach { chunk ->
                                runCatching { albumDao.removeCrossRefsForMediaInAlbums(mergedMediaId, chunk) }
                            }
                        }
                    }
                    desiredRemoteAlbumIds.forEach { albumId ->
                        crossRefsToInsert.add(ItemAlbumCrossRef(albumId = albumId, mediaId = mergedMediaId))
                    }
                }

                if (crossRefsToInsert.isNotEmpty()) {
                    crossRefsToInsert.chunked(500).forEach { chunk ->
                        runCatching { albumDao.insertCrossRefs(chunk) }
                    }
                }

                // Ensure any restored album with items has a valid local coverMediaId
                if (hasRemoteIndexState) {
                    for (album in albumDao.getAllAlbums()) {
                        val hasValidCover = album.coverMediaId != null && unifiedMediaDao.getById(album.coverMediaId) != null
                        if (!hasValidCover) {
                            val firstItemId = albumDao.getMediaForAlbum(album.albumId).firstOrNull()?.media?.id
                            if (firstItemId != null) {
                                albumDao.updateCoverMediaId(album.albumId, firstItemId)
                            }
                        }
                    }
                }

                // Sync legacy UploadedItemDao cleanly
                dao.clearAll()
                if (legacyEntities.isNotEmpty()) {
                    dao.insertAll(legacyEntities)
                }

                // Reconcile any untracked uploads directly from Telegram channel history
                val orphansCount = orphanReconciler.reconcileOrphanedUploads()
                if (orphansCount > 0) {
                    Log.i(TAG, "Reconciled $orphansCount orphaned uploads from Telegram channel.")
                }

                val totalCount = mergedEntries.size + orphansCount
                lastSyncFinishedAtMs = System.currentTimeMillis()
                Log.i(TAG, "Synced $totalCount cloud items, ${restoredAlbums.size} albums (index=${mergedEntries.size}, orphans=$orphansCount)")
                _syncState.value = SyncState.Done(totalCount)
            } catch (e: Exception) {
                Log.e(TAG, "syncFromRemote failed", e)
                _syncState.value = SyncState.Error(e.message ?: "Sync failed")
            }
        }
    }

    private suspend fun mergeRemoteEntryIntoRoom(entry: VaultIndexEntryV2, defaultChatId: Long): String {
        val takenAtMillis = runCatching { Instant.parse(entry.takenAt).toEpochMilli() }.getOrDefault(0L)
        val uploadedAtMillis = runCatching { Instant.parse(entry.uploadedAt).toEpochMilli() }.getOrDefault(takenAtMillis)
        val effectiveChatId = if (entry.chatId != 0L) entry.chatId else defaultChatId
        val isRealChecksum = entry.checksum.startsWith("sha256:") && !entry.checksum.startsWith("sha256:local_") && entry.checksum.length > 20

        // Locate any existing matching media record in Room
        val existing = unifiedMediaDao.findByTelegramMessageId(entry.messageId)
            ?: unifiedMediaDao.getById(entry.id)
            ?: (if (isRealChecksum) unifiedMediaDao.findRelationBySha256(entry.checksum) else null)
            ?: (if (entry.sizeBytes > 0L) unifiedMediaDao.findByFilenameAndSize(entry.filename, entry.sizeBytes) else null)

        val targetId = existing?.media?.id ?: entry.id
        val existingLocal = existing?.localMetadata
        val verifiedLocal = if (existingLocal != null && isLocalUriAccessible(existingLocal.localUri, existingLocal.devicePath)) {
            existingLocal
        } else {
            null
        }

        val effectiveStatus = if (verifiedLocal != null) {
            BackupStatus.BACKED_UP.name
        } else {
            BackupStatus.REMOTE_ONLY.name
        }

        val isVideo = entry.mimeType.startsWith("video/")
        val mediaEntity = MediaEntity(
            id = targetId,
            filename = entry.filename,
            mimeType = entry.mimeType,
            mediaType = if (isVideo) "VIDEO" else "IMAGE",
            sizeBytes = entry.sizeBytes,
            width = if (entry.width > 0) entry.width else (existing?.media?.width ?: 0),
            height = if (entry.height > 0) entry.height else (existing?.media?.height ?: 0),
            durationMs = if (entry.durationMs > 0L) entry.durationMs else (existing?.media?.durationMs ?: 0L),
            createdAt = if (takenAtMillis > 0L) takenAtMillis else (existing?.media?.createdAt ?: uploadedAtMillis),
            modifiedAt = maxOf(uploadedAtMillis, existing?.media?.modifiedAt ?: 0L),
            sha256 = entry.checksum,
            favorite = entry.favorite || (existing?.media?.favorite == true),
            trashState = entry.trashState,
            backupStatus = effectiveStatus,
        )

        val remoteMeta = RemoteMediaMetadataEntity(
            mediaId = targetId,
            telegramChatId = effectiveChatId,
            telegramMessageId = entry.messageId,
            thumbnailRemoteId = entry.thumbnailRemoteId,
            uploadedAt = uploadedAtMillis,
        )

        if (existingLocal != null && verifiedLocal == null) {
            unifiedMediaDao.deleteLocalMetadata(targetId)
        }
        unifiedMediaDao.upsertUnifiedMedia(mediaEntity, verifiedLocal, remoteMeta)
        return targetId
    }

    private fun isLocalUriAccessible(localUri: String, devicePath: String?): Boolean {
        if (!devicePath.isNullOrBlank()) {
            val file = File(devicePath)
            if (file.exists() && file.length() > 0) return true
        }
        if (localUri.startsWith("file://")) {
            val file = File(localUri.removePrefix("file://"))
            return file.exists() && file.length() > 0
        }
        if (localUri.startsWith("content://")) {
            return runCatching {
                context.contentResolver.openAssetFileDescriptor(Uri.parse(localUri), "r")?.use { true } ?: false
            }.getOrDefault(false)
        }
        return false
    }

    /**
     * Builds full V2 snapshot or incremental journal delta from Room and writes it to Telegram.
     * Passing [deltaMediaIds] serializes only newly uploaded items for low-RAM delta pushes.
     */
    suspend fun pushIndex(deltaMediaIds: List<String>? = null) {
        pushMutex.withLock {
            try {
                val chatId = vaultChannelRepository.getOrCreateVaultChannel()

                if (journalEngine.shouldCompacting() || secureStore.getIndexMessageId() == null) {
                    val relations = unifiedMediaDao.getAllMediaSnapshot()
                    val snapshot = journalEngine.createAndPushSnapshot(relations)
                    if (snapshot != null) {
                        secureStore.setSyncedAlbumIds(snapshot.albums.map { it.id }.toSet())
                    }
                } else {
                    val relations = if (!deltaMediaIds.isNullOrEmpty()) {
                        unifiedMediaDao.getByIdsChunked(deltaMediaIds)
                    } else {
                        unifiedMediaDao.getAllMediaSnapshot()
                    }
                    val crossRefs = runCatching { albumDao.getAllCrossRefs() }.getOrDefault(emptyList())
                    val albumsByMediaId = crossRefs.groupBy({ it.mediaId }, { it.albumId })
                    val albumEntries = runCatching { albumDao.getAllAlbums() }.getOrDefault(emptyList()).map { album ->
                        VaultIndexAlbumEntry(
                            id = album.albumId,
                            title = album.title,
                            createdAt = Instant.ofEpochMilli(album.createdAt).toString(),
                            coverIndexId = album.coverMediaId,
                        )
                    }
                    val entries = relations
                        .filter { (it.remoteMetadata?.telegramMessageId ?: 0L) != 0L }
                        .map { rel ->
                            VaultIndexEntryV2(
                                id = rel.media.id,
                                messageId = rel.remoteMetadata!!.telegramMessageId,
                                filename = rel.media.filename,
                                sizeBytes = rel.media.sizeBytes,
                                checksum = rel.media.sha256,
                                takenAt = Instant.ofEpochMilli(rel.media.createdAt).toString(),
                                uploadedAt = Instant.ofEpochMilli(rel.remoteMetadata.uploadedAt).toString(),
                                mimeType = rel.media.mimeType,
                                localUri = rel.localMetadata?.localUri ?: "",
                                chatId = rel.remoteMetadata.telegramChatId.takeIf { it != 0L } ?: chatId,
                                thumbnailRemoteId = rel.remoteMetadata.thumbnailRemoteId,
                                favorite = rel.media.favorite,
                                trashState = rel.media.trashState,
                                albums = albumsByMediaId[rel.media.id] ?: emptyList(),
                                width = rel.media.width,
                                height = rel.media.height,
                                durationMs = rel.media.durationMs,
                            )
                        }
                    if (entries.isNotEmpty() || albumEntries.isNotEmpty()) {
                        journalEngine.appendDelta(added = entries, albums = albumEntries)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "pushIndex failed (non-fatal)", e)
            }
        }
    }

    /**
     * Forces a full V2 snapshot compaction (used after album/favorite/delete changes).
     */
    suspend fun pushFullSnapshot() {
        pushMutex.withLock {
            try {
                val relations = unifiedMediaDao.getAllMediaSnapshot()
                val snapshot = journalEngine.createAndPushSnapshot(relations)
                if (snapshot != null) {
                    secureStore.setSyncedAlbumIds(snapshot.albums.map { it.id }.toSet())
                }
            } catch (e: Exception) {
                Log.e(TAG, "pushFullSnapshot failed (non-fatal)", e)
            }
        }
    }

    private data class DiscoveredIndexMessages(
        val snapshotMessage: TdApi.Message?,
        val journalMessages: List<TdApi.Message>,
    )

    private suspend fun scanForIndexAndJournals(chatId: Long): DiscoveredIndexMessages {
        var v2Snapshot: TdApi.Message? = null
        var v1Snapshot: TdApi.Message? = null
        val journals = mutableListOf<TdApi.Message>()

        // 1. Check pinned snapshot message (works even in channels with 50k+ photos)
        val pinnedMessage = runCatching {
            client.send(TdApi.GetChatPinnedMessage(chatId)) as TdApi.Message
        }.getOrNull()
        val pinnedDocName = (pinnedMessage?.content as? TdApi.MessageDocument)?.document?.fileName
        if (pinnedMessage != null && pinnedDocName == VaultIndexV2Spec.V2_INDEX_FILENAME) {
            v2Snapshot = pinnedMessage
        }

        // 2. Check cached index message if pinned lookup missed
        if (v2Snapshot == null) {
            val cachedId = secureStore.getIndexMessageId()
            if (cachedId != null) {
                val message = runCatching {
                    client.send(TdApi.GetMessage(chatId, cachedId)) as TdApi.Message
                }.getOrNull()
                val docName = (message?.content as? TdApi.MessageDocument)?.document?.fileName
                if (message != null && docName != null) {
                    if (docName == VaultIndexV2Spec.V2_INDEX_FILENAME) v2Snapshot = message
                    else if (docName == VaultIndex.INDEX_FILENAME || docName == VaultIndexV2Spec.V1_INDEX_FILENAME) v1Snapshot = message
                } else {
                    secureStore.clearIndexMessageId()
                }
            }
        }

        // 3. Server-side document search for V2 snapshot (finds edited/old snapshots past 500 messages)
        if (v2Snapshot == null) {
            val foundDocs = runCatching {
                val req = TdApi.SearchChatMessages().also { s ->
                    s.chatId = chatId
                    s.query = VaultIndexV2Spec.V2_INDEX_FILENAME
                    s.fromMessageId = 0L
                    s.offset = 0
                    s.limit = 10
                    s.filter = TdApi.SearchMessagesFilterDocument()
                }
                client.send(req) as TdApi.FoundChatMessages
            }.getOrNull()
            v2Snapshot = foundDocs?.messages?.firstOrNull { msg ->
                (msg.content as? TdApi.MessageDocument)?.document?.fileName == VaultIndexV2Spec.V2_INDEX_FILENAME
            }
        }

        // 4. Scan recent history for recent journal deltas (and V1 fallback)
        var fromMessageId = 0L
        repeat(5) {
            val historyResult = runCatching {
                val req = TdApi.GetChatHistory().also { r ->
                    r.chatId = chatId
                    r.fromMessageId = fromMessageId
                    r.offset = 0
                    r.limit = 100
                    r.onlyLocal = false
                }
                client.send(req) as TdApi.Messages
            }.getOrNull() ?: return@repeat

            if (historyResult.messages.isEmpty()) return@repeat

            for (msg in historyResult.messages) {
                val content = msg.content as? TdApi.MessageDocument ?: continue
                val name = content.document.fileName
                when {
                    name == VaultIndexV2Spec.V2_INDEX_FILENAME && v2Snapshot == null -> v2Snapshot = msg
                    (name == VaultIndex.INDEX_FILENAME || name == VaultIndexV2Spec.V1_INDEX_FILENAME) && v1Snapshot == null -> v1Snapshot = msg
                    name.startsWith(VaultIndexV2Spec.JOURNAL_PREFIX) -> journals.add(msg)
                }
            }

            fromMessageId = historyResult.messages.last().id
        }

        return DiscoveredIndexMessages(
            snapshotMessage = v2Snapshot ?: v1Snapshot,
            journalMessages = journals,
        )
    }

    private suspend fun downloadDocumentText(message: TdApi.Message): String = coroutineScope {
        val doc = (message.content as TdApi.MessageDocument).document
        val file = doc.document

        if (file.local.isDownloadingCompleted && file.local.path.isNotEmpty()) {
            val f = File(file.local.path)
            if (f.exists()) return@coroutineScope f.readText()
        }

        val completedDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(DOWNLOAD_TIMEOUT_MS) {
                client.updates
                    .filterIsInstance<TdApi.UpdateFile>()
                    .filter { it.file.id == file.id && it.file.local.isDownloadingCompleted }
                    .first()
            }
        }

        val syncResult = runCatching {
            client.send(TdApi.DownloadFile(file.id, 32, 0, 0, true)) as? TdApi.File
        }.getOrNull()

        if (syncResult != null && syncResult.local.isDownloadingCompleted && syncResult.local.path.isNotEmpty()) {
            completedDeferred.cancel()
            return@coroutineScope File(syncResult.local.path).readText()
        }

        val completed = completedDeferred.await()
        File(completed.file.local.path).readText()
    }
}

fun VaultIndexEntry.toV2(defaultChatId: Long): VaultIndexEntryV2 = VaultIndexEntryV2(
    id = id,
    messageId = messageId,
    filename = filename,
    sizeBytes = sizeBytes,
    checksum = checksum,
    takenAt = takenAt,
    uploadedAt = uploadedAt,
    mimeType = mimeType,
    localUri = localUri,
    chatId = if (chatId != 0L) chatId else defaultChatId,
    thumbnailRemoteId = thumbnailRemoteId,
)

fun VaultIndexEntryV2.toLegacyEntity(defaultChatId: Long, resolvedId: String = id): UploadedItemEntity = UploadedItemEntity(
    indexId = resolvedId,
    localUri = localUri,
    displayName = filename,
    sizeBytes = sizeBytes,
    mimeType = mimeType,
    sha256 = checksum,
    takenAt = runCatching { Instant.parse(takenAt).toEpochMilli() }.getOrDefault(0L),
    telegramChatId = if (this.chatId != 0L) this.chatId else defaultChatId,
    telegramMessageId = messageId,
    uploadedAt = runCatching { Instant.parse(uploadedAt).toEpochMilli() }.getOrDefault(0L),
    thumbnailRemoteId = thumbnailRemoteId ?: "",
)

/** Converts a JSON index entry back into a Room entity during [IndexRepository.syncFromRemote]. */
fun VaultIndexEntry.toEntity(chatId: Long): UploadedItemEntity = UploadedItemEntity(
    indexId = id,
    localUri = localUri,
    displayName = filename,
    sizeBytes = sizeBytes,
    mimeType = mimeType,
    sha256 = checksum,
    takenAt = runCatching { Instant.parse(takenAt).toEpochMilli() }.getOrDefault(0L),
    telegramChatId = if (this.chatId != 0L) this.chatId else chatId,
    telegramMessageId = messageId,
    uploadedAt = runCatching { Instant.parse(uploadedAt).toEpochMilli() }.getOrDefault(0L),
    thumbnailRemoteId = thumbnailRemoteId,
)

/** Converts a Room entity to a JSON index entry for [IndexRepository.pushIndex]. */
fun UploadedItemEntity.toIndexEntry(): VaultIndexEntry = VaultIndexEntry(
    id = indexId,
    messageId = telegramMessageId,
    filename = displayName,
    sizeBytes = sizeBytes,
    checksum = sha256,
    takenAt = Instant.ofEpochMilli(takenAt).toString(),
    uploadedAt = Instant.ofEpochMilli(uploadedAt).toString(),
    mimeType = mimeType,
    localUri = localUri,
    chatId = telegramChatId,
    thumbnailRemoteId = thumbnailRemoteId,
)
