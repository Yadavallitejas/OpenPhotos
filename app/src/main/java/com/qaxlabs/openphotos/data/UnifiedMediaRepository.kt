package com.qaxlabs.openphotos.data

import android.content.Context
import com.qaxlabs.openphotos.data.db.LocalMediaMetadataEntity
import com.qaxlabs.openphotos.data.db.MediaEntity
import com.qaxlabs.openphotos.data.db.RemoteMediaMetadataEntity
import com.qaxlabs.openphotos.data.db.UnifiedMediaDao
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Single source of truth repository for querying and managing the unified local
 * and Telegram cloud media library.
 *
 * All local scans, remote index syncs, orphan reconciliations, and uploads converge
 * cleanly into Room's [UnifiedMediaDao] so the UI observes one deduplicated stream.
 */
@Singleton
class UnifiedMediaRepository @Inject constructor(
    private val dao: UnifiedMediaDao,
    private val mediaRepository: MediaRepository,
    @ApplicationContext private val context: Context,
) {
    /**
     * Observes all active (non-trashed) media items in the unified database
     * ordered chronologically newest-first.
     */
    fun observeAllUnifiedMedia(): Flow<List<UnifiedMediaItem>> {
        return dao.observeAllUnifiedMedia().map { relations ->
            relations.map { it.toDomain() }
        }
    }

    /**
     * Observes all favorite active media items.
     */
    fun observeFavoriteMedia(): Flow<List<UnifiedMediaItem>> {
        return dao.observeFavoriteMedia().map { relations ->
            relations.map { it.toDomain() }
        }
    }

    /**
     * Observes all soft-deleted (trashed) media items.
     */
    fun observeTrashedMedia(): Flow<List<UnifiedMediaItem>> {
        return dao.observeTrashedMedia().map { relations ->
            relations.map { it.toDomain() }
        }
    }

    /**
     * Retrieves a paginated snapshot of unified media items from the database.
     */
    suspend fun getUnifiedMediaPaged(limit: Int, offset: Int): List<UnifiedMediaItem> = withContext(Dispatchers.IO) {
        dao.getUnifiedMediaPaged(limit, offset).map { it.toDomain() }
    }

    suspend fun getById(id: String): UnifiedMediaItem? = withContext(Dispatchers.IO) {
        dao.getById(id)?.toDomain()
    }

    suspend fun setFavorite(id: String, favorite: Boolean) = withContext(Dispatchers.IO) {
        dao.setFavorite(id, favorite)
    }

    suspend fun setTrashState(id: String, trashed: Boolean) = withContext(Dispatchers.IO) {
        dao.setTrashState(id, trashed)
    }

    /**
     * Persists a unified media item into the database tables.
     */
    suspend fun saveUnifiedMediaItem(item: UnifiedMediaItem) = withContext(Dispatchers.IO) {
        val mediaEntity = MediaEntity(
            id = item.id,
            filename = item.filename,
            mimeType = item.mimeType,
            mediaType = item.mediaType.name,
            sizeBytes = item.sizeBytes,
            width = item.width,
            height = item.height,
            durationMs = item.durationMs,
            createdAt = item.createdAt,
            modifiedAt = item.modifiedAt,
            sha256 = item.sha256,
            favorite = item.favorite,
            trashState = item.trashState,
            backupStatus = item.backupStatus.name,
        )

        val localMeta = item.localUri?.let {
            LocalMediaMetadataEntity(
                mediaId = item.id,
                localUri = it.toString(),
                devicePath = item.devicePath,
                dateAdded = item.createdAt,
            )
        }

        val remoteMeta = if (item.telegramChatId != null && item.telegramMessageId != null) {
            RemoteMediaMetadataEntity(
                mediaId = item.id,
                telegramChatId = item.telegramChatId,
                telegramMessageId = item.telegramMessageId,
                thumbnailRemoteId = item.thumbnailRemoteId,
                uploadedAt = item.uploadedAt ?: System.currentTimeMillis(),
            )
        } else null

        dao.upsertUnifiedMedia(mediaEntity, localMeta, remoteMeta)
    }
}
