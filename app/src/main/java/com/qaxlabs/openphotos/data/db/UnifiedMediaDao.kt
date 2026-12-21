package com.qaxlabs.openphotos.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Data Access Object for accessing and mutating the unified media database.
 */
@Dao
interface UnifiedMediaDao {

    @Transaction
    @Query("SELECT * FROM media_items WHERE trashState = 0 ORDER BY createdAt DESC LIMIT :limit OFFSET :offset")
    suspend fun getUnifiedMediaPaged(limit: Int, offset: Int): List<UnifiedMediaRelation>

    @Transaction
    @Query("SELECT * FROM media_items WHERE trashState = 0 ORDER BY createdAt DESC LIMIT :limit OFFSET :offset")
    fun observeUnifiedMediaPaged(limit: Int, offset: Int): Flow<List<UnifiedMediaRelation>>

    @Transaction
    @Query("SELECT * FROM media_items WHERE trashState = 0 ORDER BY createdAt DESC")
    fun observeAllUnifiedMedia(): Flow<List<UnifiedMediaRelation>>

    @Transaction
    @Query("SELECT * FROM media_items WHERE trashState = 1 ORDER BY modifiedAt DESC")
    fun observeTrashedMedia(): Flow<List<UnifiedMediaRelation>>

    @Transaction
    @Query("SELECT * FROM media_items WHERE trashState = 0 AND favorite = 1 ORDER BY createdAt DESC")
    fun observeFavoriteMedia(): Flow<List<UnifiedMediaRelation>>

    @Transaction
    @Query("SELECT * FROM media_items WHERE trashState = 0")
    suspend fun getAllMediaSnapshot(): List<UnifiedMediaRelation>

    @Transaction
    @Query("SELECT * FROM media_items WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): UnifiedMediaRelation?

    @Transaction
    @Query("SELECT * FROM media_items WHERE id IN (:ids)")
    suspend fun getByIdsForChunk(ids: List<String>): List<UnifiedMediaRelation>

    @Transaction
    suspend fun getByIdsChunked(ids: List<String>): List<UnifiedMediaRelation> {
        if (ids.isEmpty()) return emptyList()
        if (ids.size <= 500) return getByIdsForChunk(ids)
        val result = ArrayList<UnifiedMediaRelation>(ids.size)
        ids.chunked(500).forEach { chunk ->
            result.addAll(getByIdsForChunk(chunk))
        }
        return result
    }

    @Transaction
    @Query("SELECT * FROM media_items WHERE id IN (SELECT mediaId FROM remote_media_metadata WHERE telegramMessageId = :messageId) LIMIT 1")
    suspend fun findByTelegramMessageId(messageId: Long): UnifiedMediaRelation?

    @Transaction
    @Query("SELECT * FROM media_items WHERE id IN (SELECT mediaId FROM local_media_metadata WHERE localUri = :localUri) LIMIT 1")
    suspend fun findByLocalUri(localUri: String): UnifiedMediaRelation?

    @Transaction
    @Query("SELECT * FROM media_items WHERE filename = :filename AND sizeBytes = :sizeBytes LIMIT 1")
    suspend fun findByFilenameAndSize(filename: String, sizeBytes: Long): UnifiedMediaRelation?

    @Query("SELECT * FROM media_items WHERE sha256 = :sha256 LIMIT 1")
    suspend fun findBySha256(sha256: String): MediaEntity?

    @Transaction
    @Query("SELECT * FROM media_items WHERE sha256 = :sha256 LIMIT 1")
    suspend fun findRelationBySha256(sha256: String): UnifiedMediaRelation?

    @Query("SELECT COUNT(*) FROM media_items WHERE trashState = 0")
    fun observeCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM media_items WHERE trashState = 0 AND backupStatus IN ('BACKED_UP', 'REMOTE_ONLY')")
    fun observeBackedUpCount(): Flow<Int>

    @Query("SELECT SUM(sizeBytes) FROM media_items WHERE trashState = 0 AND backupStatus IN ('BACKED_UP', 'REMOTE_ONLY')")
    fun observeBackedUpBytes(): Flow<Long?>

    @Query("SELECT COUNT(*) FROM media_items WHERE trashState = 0")
    suspend fun getCount(): Int

    @Query("UPDATE media_items SET favorite = :favorite, modifiedAt = :modifiedAt WHERE id = :id")
    suspend fun setFavorite(id: String, favorite: Boolean, modifiedAt: Long = System.currentTimeMillis())

    @Query("UPDATE media_items SET trashState = :trashState, modifiedAt = :modifiedAt WHERE id = :id")
    suspend fun setTrashState(id: String, trashState: Boolean, modifiedAt: Long = System.currentTimeMillis())

    @Query("UPDATE media_items SET backupStatus = :status, modifiedAt = :modifiedAt WHERE id = :id")
    suspend fun updateBackupStatus(id: String, status: String, modifiedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM local_media_metadata WHERE mediaId = :mediaId")
    suspend fun deleteLocalMetadata(mediaId: String)

    @Query("DELETE FROM remote_media_metadata WHERE mediaId = :mediaId")
    suspend fun deleteRemoteMetadata(mediaId: String)

    @Query("DELETE FROM remote_media_metadata WHERE telegramMessageId = 0 OR telegramChatId = 0")
    suspend fun deleteInvalidRemoteMetadata()

    @Query("DELETE FROM media_items WHERE backupStatus = 'REMOTE_ONLY' AND id NOT IN (SELECT mediaId FROM remote_media_metadata)")
    suspend fun deleteOrphanedGhostRemoteItems()

    @Transaction
    suspend fun clearLocalMetadataAndMarkRemoteOnly(mediaId: String) {
        deleteLocalMetadata(mediaId)
        updateBackupStatus(mediaId, "REMOTE_ONLY")
    }

    @Transaction
    suspend fun clearRemoteMetadataAndMarkLocalOnly(mediaId: String) {
        deleteRemoteMetadata(mediaId)
        updateBackupStatus(mediaId, "LOCAL_ONLY")
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMedia(media: MediaEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllMedia(media: List<MediaEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLocalMetadata(metadata: LocalMediaMetadataEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllLocalMetadata(metadata: List<LocalMediaMetadataEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRemoteMetadata(metadata: RemoteMediaMetadataEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllRemoteMetadata(metadata: List<RemoteMediaMetadataEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBackupTask(task: BackupTaskEntity)

    @Transaction
    suspend fun upsertUnifiedMedia(
        media: MediaEntity,
        localMetadata: LocalMediaMetadataEntity? = null,
        remoteMetadata: RemoteMediaMetadataEntity? = null,
        backupTask: BackupTaskEntity? = null,
    ) {
        insertMedia(media)
        localMetadata?.let { insertLocalMetadata(it) }
        remoteMetadata?.let { insertRemoteMetadata(it) }
        backupTask?.let { insertBackupTask(it) }
    }

    @Transaction
    suspend fun upsertUnifiedMediaBatch(
        mediaList: List<MediaEntity>,
        localMetadataList: List<LocalMediaMetadataEntity>,
        remoteMetadataList: List<RemoteMediaMetadataEntity> = emptyList(),
    ) {
        if (mediaList.isNotEmpty()) insertAllMedia(mediaList)
        if (localMetadataList.isNotEmpty()) insertAllLocalMetadata(localMetadataList)
        if (remoteMetadataList.isNotEmpty()) insertAllRemoteMetadata(remoteMetadataList)
    }

    @Query("UPDATE media_items SET backupStatus = :status, modifiedAt = :modifiedAt WHERE id IN (:ids)")
    suspend fun updateBackupStatusForIds(ids: List<String>, status: String, modifiedAt: Long = System.currentTimeMillis())

    @Transaction
    suspend fun updateBackupStatusBatch(ids: List<String>, status: String, modifiedAt: Long = System.currentTimeMillis()) {
        ids.chunked(500).forEach { chunk ->
            updateBackupStatusForIds(chunk, status, modifiedAt)
        }
    }

    @Query("DELETE FROM media_items WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM media_items")
    suspend fun clearAll()
}
