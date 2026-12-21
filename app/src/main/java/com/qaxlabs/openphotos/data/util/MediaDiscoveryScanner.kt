package com.qaxlabs.openphotos.data.util

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import com.qaxlabs.openphotos.data.BackupStatus
import com.qaxlabs.openphotos.data.db.LocalMediaMetadataEntity
import com.qaxlabs.openphotos.data.db.MediaEntity
import com.qaxlabs.openphotos.data.db.UnifiedMediaDao
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * State of device media library scanning.
 */
sealed interface ScanProgress {
    object Idle : ScanProgress
    data class Scanning(val scannedCount: Int, val totalEstimate: Int) : ScanProgress
    data class Completed(val totalDiscovered: Int) : ScanProgress
    data class Error(val message: String) : ScanProgress
}

/**
 * High-performance MediaStore scanner that discovers device photos and videos,
 * diffs against an in-memory Room snapshot, and commits only changed items in
 * batched Room transactions so scrolling/UI never stalls.
 */
@Singleton
class MediaDiscoveryScanner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: UnifiedMediaDao,
) {
    companion object {
        private const val TAG = "MediaDiscoveryScanner"
        private const val BATCH_SIZE = 250
        private const val SORT_ORDER = "${MediaStore.MediaColumns.DATE_ADDED} DESC"

        @Suppress("DEPRECATION")
        private val PROJECTION = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT,
            MediaStore.MediaColumns.DATA,
        )

        @Suppress("DEPRECATION")
        private val VIDEO_PROJECTION = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.MIME_TYPE,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.DATE_MODIFIED,
            MediaStore.Video.Media.DATE_TAKEN,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.DATA,
        )
    }

    private val scanMutex = Mutex()
    private val _progress = MutableStateFlow<ScanProgress>(ScanProgress.Idle)
    val progress: StateFlow<ScanProgress> = _progress.asStateFlow()

    suspend fun performFullScan(
        forceShowProgress: Boolean = false,
        scanImages: Boolean = true,
        scanVideos: Boolean = true,
    ): Int = scanMutex.withLock {
        withContext(Dispatchers.IO) {
            val existingSnapshot = dao.getAllMediaSnapshot()
            val showProgress = forceShowProgress || existingSnapshot.isEmpty()

            if (showProgress) {
                _progress.value = ScanProgress.Scanning(0, 0)
            }
            var totalDiscovered = 0

            try {
                val imageList = if (scanImages) {
                    scanCollection(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, isVideo = false)
                } else emptyList()
                val videoList = if (scanVideos) {
                    scanCollection(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, isVideo = true)
                } else emptyList()

                val merged = (imageList + videoList).sortedByDescending { it.media.createdAt }
                val activeLocalUris = HashSet<String>(merged.size)
                merged.forEach { activeLocalUris.add(it.localMeta.localUri) }

                // Index existing Room records in memory for O(1) lookup (avoids thousands of SQLite queries)
                val byId = HashMap<String, com.qaxlabs.openphotos.data.db.UnifiedMediaRelation>(existingSnapshot.size)
                val byLocalUri = HashMap<String, com.qaxlabs.openphotos.data.db.UnifiedMediaRelation>(existingSnapshot.size)
                val bySha256 = HashMap<String, com.qaxlabs.openphotos.data.db.UnifiedMediaRelation>(existingSnapshot.size)
                val byNameSize = HashMap<String, com.qaxlabs.openphotos.data.db.UnifiedMediaRelation>(existingSnapshot.size)

                for (rel in existingSnapshot) {
                    byId[rel.media.id] = rel
                    rel.localMetadata?.localUri?.let { byLocalUri[it] = rel }
                    bySha256[rel.media.sha256] = rel
                    if (rel.media.sizeBytes > 0L) {
                        byNameSize["${rel.media.filename}|${rel.media.sizeBytes}"] = rel
                    }
                }

                val mediaToUpsert = ArrayList<MediaEntity>()
                val localMetaToUpsert = ArrayList<LocalMediaMetadataEntity>()

                for (item in merged) {
                    val existing = byId[item.media.id]
                        ?: byLocalUri[item.localMeta.localUri]
                        ?: bySha256[item.media.sha256]
                        ?: (if (item.media.sizeBytes > 0L) byNameSize["${item.media.filename}|${item.media.sizeBytes}"] else null)

                    if (existing != null) {
                        val hasRemote = existing.remoteMetadata != null &&
                            existing.remoteMetadata.telegramMessageId != 0L

                        val resolvedStatus = when {
                            hasRemote -> BackupStatus.BACKED_UP.name
                            existing.media.backupStatus == BackupStatus.UPLOADING.name -> BackupStatus.UPLOADING.name
                            existing.media.backupStatus == BackupStatus.PENDING_BACKUP.name -> BackupStatus.PENDING_BACKUP.name
                            existing.media.backupStatus == BackupStatus.FAILED.name -> BackupStatus.FAILED.name
                            existing.media.backupStatus == BackupStatus.OVERSIZED.name -> BackupStatus.OVERSIZED.name
                            else -> BackupStatus.LOCAL_ONLY.name
                        }

                        val newWidth = if (item.media.width > 0) item.media.width else existing.media.width
                        val newHeight = if (item.media.height > 0) item.media.height else existing.media.height
                        val newDuration = if (item.media.durationMs > 0L) item.media.durationMs else existing.media.durationMs

                        val updatedMedia = existing.media.copy(
                            width = newWidth,
                            height = newHeight,
                            durationMs = newDuration,
                            backupStatus = resolvedStatus,
                        )
                        val updatedLocalMeta = item.localMeta.copy(mediaId = existing.media.id)

                        // Only write if something actually changed!
                        if (updatedMedia != existing.media || updatedLocalMeta != existing.localMetadata) {
                            mediaToUpsert.add(updatedMedia)
                            localMetaToUpsert.add(updatedLocalMeta)
                        }
                    } else {
                        mediaToUpsert.add(item.media)
                        localMetaToUpsert.add(item.localMeta)
                    }
                }

                val totalEstimate = merged.size
                if (showProgress) {
                    _progress.value = ScanProgress.Scanning(0, totalEstimate)
                }

                // Commit changes in large batched transactions (zero writes if nothing changed!)
                if (mediaToUpsert.isNotEmpty()) {
                    mediaToUpsert.chunked(BATCH_SIZE).forEachIndexed { idx, mediaChunk ->
                        val start = idx * BATCH_SIZE
                        val end = minOf(start + mediaChunk.size, localMetaToUpsert.size)
                        val localChunk = localMetaToUpsert.subList(start, end)
                        dao.upsertUnifiedMediaBatch(mediaChunk, localChunk)
                    }
                }
                totalDiscovered = merged.size
                if (showProgress) {
                    _progress.value = ScanProgress.Scanning(totalDiscovered, totalEstimate)
                }

                // Reconcile local files that were deleted outside the app
                for (rel in existingSnapshot) {
                    val localMeta = rel.localMetadata ?: continue
                    if (localMeta.localUri !in activeLocalUris) {
                        val pathExists = !localMeta.devicePath.isNullOrBlank() && File(localMeta.devicePath).exists()
                        if (!pathExists) {
                            val hasRemote = rel.remoteMetadata != null && rel.remoteMetadata.telegramMessageId != 0L
                            if (hasRemote) {
                                dao.clearLocalMetadataAndMarkRemoteOnly(rel.media.id)
                            } else {
                                dao.deleteById(rel.media.id)
                            }
                        }
                    }
                }

                Log.i(TAG, "Scan done: $totalDiscovered local files (${mediaToUpsert.size} updated).")
                _progress.value = ScanProgress.Completed(totalDiscovered)
                totalDiscovered
            } catch (e: Exception) {
                Log.e(TAG, "Error during media discovery scan: ${e.message}", e)
                _progress.value = ScanProgress.Error(e.message ?: "Failed to scan media")
                0
            }
        }
    }

    private data class DiscoveredItem(
        val media: MediaEntity,
        val localMeta: LocalMediaMetadataEntity,
    )

    @Suppress("DEPRECATION")
    private fun scanCollection(collectionUri: Uri, isVideo: Boolean): List<DiscoveredItem> {
        val results = mutableListOf<DiscoveredItem>()
        val projection = if (isVideo) VIDEO_PROJECTION else PROJECTION

        runCatching {
            context.contentResolver.query(
                collectionUri,
                projection,
                null,
                null,
                SORT_ORDER,
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val dateAddedCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                val dateModCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                val dateTakenCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_TAKEN)
                val widthCol = cursor.getColumnIndex(MediaStore.MediaColumns.WIDTH)
                val heightCol = cursor.getColumnIndex(MediaStore.MediaColumns.HEIGHT)
                val durationCol = if (isVideo) cursor.getColumnIndex(MediaStore.Video.Media.DURATION) else -1
                val dataCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val displayName = cursor.getString(nameCol) ?: "Media_$id"
                    val sizeBytes = cursor.getLong(sizeCol)
                    val mimeType = cursor.getString(mimeCol) ?: if (isVideo) "video/mp4" else "image/jpeg"
                    val dateAddedSeconds = cursor.getLong(dateAddedCol)
                    val dateModSeconds = cursor.getLong(dateModCol)
                    val dateTakenMillis = if (dateTakenCol >= 0) cursor.getLong(dateTakenCol) else 0L
                    val width = if (widthCol >= 0) cursor.getInt(widthCol) else 0
                    val height = if (heightCol >= 0) cursor.getInt(heightCol) else 0
                    val durationMs = if (durationCol >= 0) cursor.getLong(durationCol) else 0L
                    val absolutePath = if (dataCol >= 0) cursor.getString(dataCol) else null

                    if (sizeBytes <= 0L) continue

                    val contentUri = ContentUris.withAppendedId(collectionUri, id)
                    val createdAtMillis = when {
                        dateTakenMillis > 0L -> dateTakenMillis
                        dateAddedSeconds > 0L -> dateAddedSeconds * 1_000L
                        else -> System.currentTimeMillis()
                    }
                    val modifiedAtMillis = if (dateModSeconds > 0L) dateModSeconds * 1_000L else createdAtMillis

                    val mediaId = "local_$id"
                    val pseudoSha256 = "sha256:local_${id}_${sizeBytes}_$dateAddedSeconds"

                    val mediaEntity = MediaEntity(
                        id = mediaId,
                        filename = displayName,
                        mimeType = mimeType,
                        mediaType = if (isVideo) "VIDEO" else "IMAGE",
                        sizeBytes = sizeBytes,
                        width = width,
                        height = height,
                        durationMs = durationMs,
                        createdAt = createdAtMillis,
                        modifiedAt = modifiedAtMillis,
                        sha256 = pseudoSha256,
                        backupStatus = BackupStatus.LOCAL_ONLY.name,
                    )

                    val localMeta = LocalMediaMetadataEntity(
                        mediaId = mediaId,
                        localUri = contentUri.toString(),
                        devicePath = absolutePath,
                        dateAdded = createdAtMillis,
                    )

                    results += DiscoveredItem(mediaEntity, localMeta)
                }
            }
        }

        return results
    }
}
