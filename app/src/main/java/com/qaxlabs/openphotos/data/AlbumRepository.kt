package com.qaxlabs.openphotos.data

import com.qaxlabs.openphotos.data.db.AlbumDao
import com.qaxlabs.openphotos.data.db.AlbumEntity
import com.qaxlabs.openphotos.data.db.ItemAlbumCrossRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AlbumRepository @Inject constructor(
    private val albumDao: AlbumDao,
    private val indexRepository: IndexRepository,
) {
    /**
     * Observes all user albums sorted alphabetically.
     */
    val allAlbums: Flow<List<AlbumEntity>> = albumDao.observeAllAlbums()

    fun observeItemCountForAlbum(albumId: String): Flow<Int> =
        albumDao.observeItemCountForAlbum(albumId)

    /**
     * Creates a new user album and pushes the updated index.
     */
    suspend fun createAlbum(title: String): AlbumEntity = withContext(Dispatchers.IO) {
        val albumId = UUID.randomUUID().toString()
        val album = AlbumEntity(
            albumId = albumId,
            title = title.trim(),
            createdAt = System.currentTimeMillis(),
            coverMediaId = null,
        )
        albumDao.insertAlbum(album)
        indexRepository.pushFullSnapshot()
        album
    }

    /**
     * Renames an existing user album.
     */
    suspend fun renameAlbum(albumId: String, newTitle: String) = withContext(Dispatchers.IO) {
        albumDao.renameAlbum(albumId, newTitle.trim())
        indexRepository.pushFullSnapshot()
    }

    /**
     * Deletes a user album without deleting the original media files.
     */
    suspend fun deleteAlbum(albumId: String) = withContext(Dispatchers.IO) {
        albumDao.deleteAlbum(albumId)
        indexRepository.pushFullSnapshot()
    }

    /**
     * Associates one or more media items with an album.
     */
    suspend fun addMediaToAlbum(albumId: String, mediaIds: List<String>) = withContext(Dispatchers.IO) {
        val refs = mediaIds.map { mediaId ->
            ItemAlbumCrossRef(albumId = albumId, mediaId = mediaId)
        }
        refs.chunked(500).forEach { chunk ->
            albumDao.insertCrossRefs(chunk)
        }

        val album = albumDao.getAlbumById(albumId)
        if (album != null && album.coverMediaId.isNullOrEmpty() && mediaIds.isNotEmpty()) {
            albumDao.updateCoverMediaId(albumId, mediaIds.first())
        }

        indexRepository.pushFullSnapshot()
    }

    /**
     * Removes a media item from an album and refreshes the cover if needed.
     */
    suspend fun removeMediaFromAlbum(albumId: String, mediaId: String) = withContext(Dispatchers.IO) {
        albumDao.removeCrossRef(albumId, mediaId)
        val album = albumDao.getAlbumById(albumId)
        if (album != null && album.coverMediaId == mediaId) {
            val nextCover = albumDao.getMediaForAlbum(albumId).firstOrNull()?.media?.id
            albumDao.updateCoverMediaId(albumId, nextCover)
        }
        indexRepository.pushFullSnapshot()
    }

    /**
     * Observes media items belonging to a specific album.
     */
    fun observeMediaForAlbum(albumId: String): Flow<List<UnifiedMediaItem>> {
        return albumDao.observeMediaForAlbum(albumId).map { relations ->
            relations.map { it.toDomain() }
        }
    }
}
