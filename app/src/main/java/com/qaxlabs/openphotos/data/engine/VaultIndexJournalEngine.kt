package com.qaxlabs.openphotos.data.engine

import android.content.Context
import android.util.Log
import com.qaxlabs.openphotos.data.SecureStore
import com.qaxlabs.openphotos.data.TelegramClient
import com.qaxlabs.openphotos.data.VaultChannelRepository
import com.qaxlabs.openphotos.data.VaultIndexAlbumEntry
import com.qaxlabs.openphotos.data.VaultIndexDelta
import com.qaxlabs.openphotos.data.VaultIndexEntryV2
import com.qaxlabs.openphotos.data.VaultIndexV2
import com.qaxlabs.openphotos.data.VaultIndexV2Spec
import com.qaxlabs.openphotos.data.db.AlbumDao
import com.qaxlabs.openphotos.data.db.UnifiedMediaRelation
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.drinkless.tdlib.TdApi
import java.io.File
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

private const val PUSH_TIMEOUT_MS = 60_000L

@Singleton
class VaultIndexJournalEngine @Inject constructor(
    private val client: TelegramClient,
    private val vaultChannelRepository: VaultChannelRepository,
    private val secureStore: SecureStore,
    private val albumDao: AlbumDao,
    @ApplicationContext private val context: Context,
) {
    companion object {
        private const val TAG = "VaultIndexJournalEngine"
        private const val COMPACTION_THRESHOLD = 30
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val journalMutex = Mutex()
    private var deltaCountSinceSnapshot = 0
    private val sequenceCounter = AtomicLong(System.currentTimeMillis() / 1000L)

    fun updateSequenceWatermark(seq: Long) {
        sequenceCounter.updateAndGet { current -> maxOf(current, seq) }
    }

    private fun nextSequence(): Long = sequenceCounter.incrementAndGet()

    /**
     * Appends an incremental delta journal entry to Telegram without rewriting the full snapshot.
     */
    suspend fun appendDelta(
        added: List<VaultIndexEntryV2> = emptyList(),
        deletedIds: List<String> = emptyList(),
        updated: List<VaultIndexEntryV2> = emptyList(),
        albums: List<VaultIndexAlbumEntry> = emptyList(),
        deletedAlbumIds: List<String> = emptyList(),
    ): Boolean = journalMutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                val chatId = vaultChannelRepository.getOrCreateVaultChannel()
                val nextSeq = nextSequence()

                val delta = VaultIndexDelta(
                    version = 2,
                    sequenceNumber = nextSeq,
                    timestamp = Instant.now().toString(),
                    addedFiles = added,
                    deletedFileIds = deletedIds,
                    updatedFiles = updated,
                    albums = albums,
                    deletedAlbumIds = deletedAlbumIds,
                )

                val jsonText = json.encodeToString(delta)
                val tmpFile = File(context.cacheDir, "${VaultIndexV2Spec.JOURNAL_PREFIX}$nextSeq.json")
                tmpFile.writeText(jsonText)

                val inputDoc = TdApi.InputMessageDocument(
                    TdApi.InputFileLocal(tmpFile.absolutePath),
                    null,
                    true,
                    TdApi.FormattedText(VaultIndexV2Spec.JOURNAL_CAPTION, emptyArray()),
                )

                sendDocumentAndAwait(chatId, inputDoc)
                tmpFile.delete()
                deltaCountSinceSnapshot++
                Log.d(TAG, "Appended journal delta seq=$nextSeq with ${added.size} added, ${updated.size} updated, ${deletedIds.size} deleted.")
                true
            } catch (e: Exception) {
                Log.e(TAG, "appendDelta failed (non-fatal): ${e.message}", e)
                false
            }
        }
    }

    /**
     * Creates a full consolidated [VaultIndexV2] snapshot document and uploads/edits it in Telegram.
     * Only serializes items that actually exist in Telegram cloud ([telegramMessageId] != 0).
     */
    suspend fun createAndPushSnapshot(relations: List<UnifiedMediaRelation>): VaultIndexV2? = journalMutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                val chatId = vaultChannelRepository.getOrCreateVaultChannel()
                val nextSeq = nextSequence()

                val allAlbums = runCatching { albumDao.getAllAlbums() }.getOrDefault(emptyList())
                val crossRefs = runCatching { albumDao.getAllCrossRefs() }.getOrDefault(emptyList())
                val albumsByMediaId = crossRefs.groupBy({ it.mediaId }, { it.albumId })

                val cloudRelations = relations.filter {
                    val msgId = it.remoteMetadata?.telegramMessageId ?: 0L
                    msgId != 0L
                }

                val entries = cloudRelations.map { rel ->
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

                val albumEntries = allAlbums.map { album ->
                    VaultIndexAlbumEntry(
                        id = album.albumId,
                        title = album.title,
                        createdAt = Instant.ofEpochMilli(album.createdAt).toString(),
                        coverIndexId = album.coverMediaId,
                    )
                }

                val snapshot = VaultIndexV2(
                    version = 2,
                    sequenceNumber = nextSeq,
                    createdAt = Instant.now().toString(),
                    files = entries,
                    albums = albumEntries,
                )

                val jsonText = json.encodeToString(snapshot)
                val tmpFile = File(context.cacheDir, VaultIndexV2Spec.V2_INDEX_FILENAME)
                tmpFile.writeText(jsonText)

                val inputDoc = TdApi.InputMessageDocument(
                    TdApi.InputFileLocal(tmpFile.absolutePath),
                    null,
                    true,
                    TdApi.FormattedText(VaultIndexV2Spec.INDEX_CAPTION_V2, emptyArray()),
                )

                val cachedMsgId = secureStore.getIndexMessageId()
                if (cachedMsgId != null) {
                    try {
                        val editReq = TdApi.EditMessageMedia().also {
                            it.chatId = chatId
                            it.messageId = cachedMsgId
                            it.inputMessageContent = inputDoc
                        }
                        client.send(editReq)
                        runCatching { client.send(TdApi.PinChatMessage(chatId, cachedMsgId, true, false)) }
                        Log.d(TAG, "Edited V2 snapshot message $cachedMsgId (${entries.size} files, ${albumEntries.size} albums)")
                    } catch (_: Exception) {
                        secureStore.clearIndexMessageId()
                        sendNewSnapshotMessage(chatId, inputDoc)
                    }
                } else {
                    sendNewSnapshotMessage(chatId, inputDoc)
                }

                tmpFile.delete()
                deltaCountSinceSnapshot = 0
                snapshot
            } catch (e: Exception) {
                Log.e(TAG, "createAndPushSnapshot failed: ${e.message}", e)
                null
            }
        }
    }

    private suspend fun sendNewSnapshotMessage(chatId: Long, inputDoc: TdApi.InputMessageDocument) {
        val permId = sendDocumentAndAwait(chatId, inputDoc)
        secureStore.setIndexMessageId(permId)
        runCatching { client.send(TdApi.PinChatMessage(chatId, permId, true, false)) }
        Log.i(TAG, "Sent & pinned new V2 index snapshot message permanent ID = $permId")
    }

    private suspend fun sendDocumentAndAwait(chatId: Long, inputDoc: TdApi.InputMessageDocument): Long = coroutineScope {
        val sendReq = TdApi.SendMessage().also {
            it.chatId = chatId
            it.inputMessageContent = inputDoc
        }
        var tempId = 0L
        val completion = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(PUSH_TIMEOUT_MS) {
                client.updates
                    .filterIsInstance<TdApi.UpdateMessageSendSucceeded>()
                    .first { tempId != 0L && it.oldMessageId == tempId }
            }
        }
        val tempMsg = client.send(sendReq) as TdApi.Message
        tempId = tempMsg.id
        completion.await().message.id
    }

    fun shouldCompacting(): Boolean = deltaCountSinceSnapshot >= COMPACTION_THRESHOLD
}
