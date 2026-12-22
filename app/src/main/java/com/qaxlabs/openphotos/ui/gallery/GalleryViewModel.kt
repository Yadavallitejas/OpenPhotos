package com.qaxlabs.openphotos.ui.gallery

import android.content.IntentSender
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.qaxlabs.openphotos.data.AlbumRepository
import com.qaxlabs.openphotos.data.BackupStatus
import com.qaxlabs.openphotos.data.IndexRepository
import com.qaxlabs.openphotos.data.LocalDeletionOutcome
import com.qaxlabs.openphotos.data.MediaRepository
import com.qaxlabs.openphotos.data.MediaType
import com.qaxlabs.openphotos.data.StorageManagementRepository
import com.qaxlabs.openphotos.data.SyncState
import com.qaxlabs.openphotos.data.ThumbnailRepository
import com.qaxlabs.openphotos.data.UnifiedMediaItem
import com.qaxlabs.openphotos.data.UnifiedMediaRepository
import com.qaxlabs.openphotos.data.ViewerFileState
import com.qaxlabs.openphotos.data.ViewerRepository
import com.qaxlabs.openphotos.data.db.AlbumEntity
import com.qaxlabs.openphotos.data.db.BackupSessionEntity
import com.qaxlabs.openphotos.data.db.UploadedItemEntity
import com.qaxlabs.openphotos.data.engine.ActiveUploadProgress
import com.qaxlabs.openphotos.data.engine.AdaptiveUploadScheduler
import com.qaxlabs.openphotos.data.engine.BackupSessionManager
import com.qaxlabs.openphotos.data.engine.ContinuousBackupEngine
import com.qaxlabs.openphotos.data.util.ScanProgress
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject

private val headerDateFormatter = DateTimeFormatter
    .ofPattern("EEE, MMM d, yyyy")
    .withZone(ZoneId.systemDefault())

fun normalizeEpochMillis(rawTimestamp: Long): Long {
    if (rawTimestamp <= 0L) return 0L
    return if (rawTimestamp < 10_000_000_000L) rawTimestamp * 1000L else rawTimestamp
}

fun getItemDate(epochMillis: Long): LocalDate {
    val millis = normalizeEpochMillis(epochMillis)
    if (millis <= 0L) return LocalDate.MIN
    return Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate()
}

fun formatDateHeader(date: LocalDate): String {
    val today = LocalDate.now(ZoneId.systemDefault())
    return when {
        date == today -> "Today"
        date == today.minusDays(1) -> "Yesterday"
        date == LocalDate.MIN -> "Unknown Date"
        else -> headerDateFormatter.format(date)
    }
}

data class DateMediaGroup(
    val dateKey: LocalDate,
    val headerTitle: String,
    val items: List<VaultGalleryItem>,
)

data class DeviceFolder(
    val name: String,
    val items: List<VaultGalleryItem>,
    val coverItem: VaultGalleryItem?,
    val totalBytes: Long,
)

data class AlbumSummary(
    val album: AlbumEntity,
    val itemCount: Int,
    val coverItem: VaultGalleryItem?,
)

enum class GalleryFilter {
    ALL,
    PHOTOS,
    VIDEOS,
    LOCAL_ONLY,
    CLOUD_ONLY,
    BACKED_UP,
    PENDING_BACKUP,
}

data class VaultGalleryItem(
    val indexId: String,
    val localUri: String,
    val devicePath: String? = null,
    val displayName: String,
    val sizeBytes: Long,
    val mimeType: String,
    val isUploading: Boolean,
    val isBackedUp: Boolean,
    val backupStatus: BackupStatus = BackupStatus.LOCAL_ONLY,
    val entity: UploadedItemEntity? = null,
    val thumbnailPath: String? = null,
    val takenAt: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val durationMs: Long = 0L,
    val favorite: Boolean = false,
    val trashState: Boolean = false,
    val sha256: String = "",
    val telegramChatId: Long? = null,
    val telegramMessageId: Long? = null,
    val thumbnailRemoteId: String? = null,
    val uploadedAt: Long? = null,
) {
    val isVideo: Boolean get() = mimeType.startsWith("video/")
    val hasLocalCopy: Boolean get() = backupStatus != BackupStatus.REMOTE_ONLY && (localUri.isNotBlank() || !devicePath.isNullOrBlank())
    val hasCloudCopy: Boolean get() = telegramMessageId != null && telegramMessageId != 0L

    fun toUnifiedDomain(): UnifiedMediaItem = UnifiedMediaItem(
        id = indexId,
        filename = displayName,
        mimeType = mimeType,
        mediaType = if (isVideo) MediaType.VIDEO else MediaType.IMAGE,
        sizeBytes = sizeBytes,
        width = width,
        height = height,
        durationMs = durationMs,
        createdAt = takenAt,
        sha256 = sha256,
        favorite = favorite,
        trashState = trashState,
        backupStatus = backupStatus,
        localUri = localUri.takeIf { it.isNotBlank() }?.let { Uri.parse(it) },
        devicePath = devicePath,
        telegramChatId = telegramChatId,
        telegramMessageId = telegramMessageId,
        thumbnailRemoteId = thumbnailRemoteId,
        uploadedAt = uploadedAt,
    )
}

sealed interface DownloadResult {
    data object Success : DownloadResult
    data class Failure(val reason: String) : DownloadResult
}

sealed interface GalleryActionEvent {
    data class Message(val text: String) : GalleryActionEvent
    data class ShareMedia(val uri: Uri, val mimeType: String) : GalleryActionEvent
    data class RequestDeviceDeleteConsent(
        val intentSender: IntentSender,
        val mediaIds: List<String>,
    ) : GalleryActionEvent
}

/**
 * Unified ViewModel for Photos timeline, Collections, Search, Albums, and Detail Viewer.
 */
@HiltViewModel
class GalleryViewModel @Inject constructor(
    private val thumbnailRepository: ThumbnailRepository,
    private val viewerRepository: ViewerRepository,
    private val unifiedMediaRepository: UnifiedMediaRepository,
    private val mediaRepository: MediaRepository,
    private val albumRepository: AlbumRepository,
    private val indexRepository: IndexRepository,
    private val storageManagementRepository: StorageManagementRepository,
    private val backupSessionManager: BackupSessionManager,
    private val adaptiveUploadScheduler: AdaptiveUploadScheduler,
    private val continuousBackupEngine: ContinuousBackupEngine,
) : ViewModel() {

    val scanProgress: StateFlow<ScanProgress> = mediaRepository.scanProgress
    val syncState: StateFlow<SyncState> = indexRepository.syncState
    val activeSession: StateFlow<BackupSessionEntity?> = backupSessionManager.observeActiveSession()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val activeUploadProgress: StateFlow<ActiveUploadProgress?> = adaptiveUploadScheduler.activeUploadProgress
    val backupWaitingReason: StateFlow<String?> = adaptiveUploadScheduler.waitingReason
    val viewerStateMap: StateFlow<Map<String, ViewerFileState>> = viewerRepository.stateMap

    private val _isInitialLoading = MutableStateFlow(true)
    val isInitialLoading: StateFlow<Boolean> = _isInitialLoading.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _activeFilter = MutableStateFlow(GalleryFilter.ALL)
    val activeFilter: StateFlow<GalleryFilter> = _activeFilter.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _selectedItemIds = MutableStateFlow<Set<String>>(emptySet())
    val selectedItemIds: StateFlow<Set<String>> = _selectedItemIds.asStateFlow()

    val isMultiSelectMode: StateFlow<Boolean> = _selectedItemIds.map { it.isNotEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private val _downloadResult = MutableSharedFlow<DownloadResult>(extraBufferCapacity = 1)
    val downloadResult: SharedFlow<DownloadResult> = _downloadResult.asSharedFlow()

    private val _events = MutableSharedFlow<GalleryActionEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<GalleryActionEvent> = _events.asSharedFlow()

    private val thumbnailMap: StateFlow<Map<String, String>> = thumbnailRepository.thumbnailPaths

    private val rawUnifiedItems: StateFlow<List<UnifiedMediaItem>> =
        unifiedMediaRepository.observeAllUnifiedMedia()
            .onEach { _isInitialLoading.value = false }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val combinedItems: StateFlow<List<VaultGalleryItem>> = combine(
        rawUnifiedItems,
        thumbnailMap,
    ) { items, thumbs ->
        items.map { it.toGalleryItem(thumbs) }
            .sortedByDescending { normalizeEpochMillis(it.takenAt) }
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val favoriteItems: StateFlow<List<VaultGalleryItem>> = combine(
        unifiedMediaRepository.observeFavoriteMedia(),
        thumbnailMap,
    ) { items, thumbs ->
        items.map { it.toGalleryItem(thumbs) }
            .sortedByDescending { normalizeEpochMillis(it.takenAt) }
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val trashedItems: StateFlow<List<VaultGalleryItem>> = combine(
        unifiedMediaRepository.observeTrashedMedia(),
        thumbnailMap,
    ) { items, thumbs ->
        items.map { it.toGalleryItem(thumbs) }
            .sortedByDescending { normalizeEpochMillis(it.takenAt) }
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val filteredCombinedItems: StateFlow<List<VaultGalleryItem>> = combine(
        combinedItems,
        _activeFilter,
        _searchQuery,
    ) { items, filter, query ->
        items.filter { item ->
            val matchesQuery = query.isBlank() ||
                item.displayName.contains(query, ignoreCase = true) ||
                item.mimeType.contains(query, ignoreCase = true) ||
                formatDateHeader(getItemDate(item.takenAt)).contains(query, ignoreCase = true)
            val matchesFilter = when (filter) {
                GalleryFilter.ALL -> true
                GalleryFilter.PHOTOS -> !item.isVideo
                GalleryFilter.VIDEOS -> item.isVideo
                GalleryFilter.LOCAL_ONLY -> !item.hasCloudCopy
                GalleryFilter.CLOUD_ONLY -> item.backupStatus == BackupStatus.REMOTE_ONLY
                GalleryFilter.BACKED_UP -> item.hasCloudCopy
                GalleryFilter.PENDING_BACKUP -> item.backupStatus == BackupStatus.PENDING_BACKUP || item.backupStatus == BackupStatus.UPLOADING
            }
            matchesQuery && matchesFilter
        }
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val dateGroupList: StateFlow<List<DateMediaGroup>> = filteredCombinedItems.map { items ->
        groupItemsByDate(items)
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val allAlbums: StateFlow<List<AlbumEntity>> = albumRepository.allAlbums
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val albumSummaries: StateFlow<List<AlbumSummary>> = combine(
        allAlbums,
        combinedItems,
    ) { albums, items ->
        val itemMap = items.associateBy { it.indexId }
        albums.map { album ->
            AlbumSummary(
                album = album,
                itemCount = 0, // Populated individually in UI via observeAlbumCount or crossRefs
                coverItem = album.coverMediaId?.let { itemMap[it] },
            )
        }
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val deviceFolders: StateFlow<List<DeviceFolder>> = combinedItems.map { items ->
        items
            .filter { it.hasLocalCopy && !it.devicePath.isNullOrBlank() }
            .groupBy { item ->
                File(item.devicePath!!).parentFile?.name ?: "Device"
            }
            .map { (folderName, folderItems) ->
                DeviceFolder(
                    name = folderName,
                    items = folderItems,
                    coverItem = folderItems.firstOrNull(),
                    totalBytes = folderItems.sumOf { it.sizeBytes },
                )
            }
            .sortedByDescending { it.items.size }
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        if (hasMediaPermissions()) {
            startMediaScanAndBackup(forceShowProgress = false)
            registerMediaObserver()
        } else {
            _isInitialLoading.value = false
        }

        // Ensure cloud vault is synced if not already syncing/done
        viewModelScope.launch {
            val currentSync = syncState.value
            if (currentSync is SyncState.Idle || currentSync is SyncState.Error) {
                runCatching { indexRepository.syncFromRemote() }
            }
        }

        // Re-fetch missing cloud thumbnails whenever remote sync finishes
        viewModelScope.launch(Dispatchers.IO) {
            syncState.collect { state ->
                if (state is SyncState.Done) {
                    thumbnailRepository.clearFailedCache()
                    val remoteCandidates = rawUnifiedItems.value
                        .filter { it.backupStatus == BackupStatus.REMOTE_ONLY && it.telegramMessageId != null && it.telegramMessageId != 0L }
                        .take(36)
                    remoteCandidates.forEach { item ->
                        if (thumbnailRepository.getCachedThumbnailPath(item.id) == null) {
                            launch { thumbnailRepository.ensureThumbnail(item, forceRetry = true) }
                        }
                    }
                }
            }
        }

        // Proactively pre-fetch thumbnails for recent cloud-only items once per item
        val preRequestedIds = java.util.Collections.synchronizedSet(HashSet<String>())
        viewModelScope.launch(Dispatchers.IO) {
            rawUnifiedItems.collect { items ->
                val remoteCandidates = items
                    .filter {
                        it.backupStatus == BackupStatus.REMOTE_ONLY &&
                            it.telegramMessageId != null &&
                            it.telegramMessageId != 0L &&
                            !preRequestedIds.contains(it.id)
                    }
                    .take(24)
                remoteCandidates.forEach { item ->
                    preRequestedIds.add(item.id)
                    if (thumbnailRepository.getCachedThumbnailPath(item.id) == null) {
                        launch { thumbnailRepository.ensureThumbnail(item) }
                    }
                }
            }
        }
    }

    private fun registerMediaObserver() {
        mediaRepository.registerObserver(viewModelScope) {
            viewModelScope.launch {
                mediaRepository.startFullScan(forceShowProgress = false)
                continuousBackupEngine.processContinuousMediaChanges(runScan = false)
            }
        }
    }

    private fun startMediaScanAndBackup(forceShowProgress: Boolean) {
        viewModelScope.launch {
            mediaRepository.startFullScan(forceShowProgress = forceShowProgress)
            _isInitialLoading.value = false
            continuousBackupEngine.processContinuousMediaChanges(runScan = false)
        }
    }

    fun hasMediaPermissions(): Boolean = mediaRepository.hasMediaPermissions()

    fun onPermissionsUpdated() {
        if (hasMediaPermissions()) {
            registerMediaObserver()
            startMediaScanAndBackup(forceShowProgress = false)
        }
    }

    fun startMediaScan() {
        registerMediaObserver()
        startMediaScanAndBackup(forceShowProgress = true)
    }

    fun refreshLibrary() {
        if (_isRefreshing.value) return
        viewModelScope.launch {
            _isRefreshing.value = true
            thumbnailRepository.clearFailedCache()
            runCatching { indexRepository.syncFromRemote() }
            if (hasMediaPermissions()) {
                runCatching { mediaRepository.startFullScan(forceShowProgress = false) }
                runCatching { continuousBackupEngine.processContinuousMediaChanges(runScan = false) }
            }
            _isRefreshing.value = false
        }
    }

    fun syncIfStale() {
        viewModelScope.launch {
            runCatching { indexRepository.syncIfStale() }
        }
    }

    fun loadNextPage(pageSize: Int = 60) {
        // Room Flow already emits the live unified library; kept for scroll listener compatibility.
    }

    fun requestThumbnail(item: VaultGalleryItem, forceRetry: Boolean = false) {
        if (!item.hasCloudCopy) return
        if (!forceRetry && item.thumbnailPath != null && File(item.thumbnailPath).exists()) return
        viewModelScope.launch(Dispatchers.IO) {
            thumbnailRepository.ensureThumbnail(item.toUnifiedDomain(), forceRetry = forceRetry)
        }
    }

    fun setFilter(filter: GalleryFilter) {
        _activeFilter.value = filter
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun toggleItemSelection(indexId: String) {
        _selectedItemIds.update { current ->
            if (current.contains(indexId)) current - indexId else current + indexId
        }
    }

    fun selectAll() {
        _selectedItemIds.value = filteredCombinedItems.value.map { it.indexId }.toSet()
    }

    fun clearSelection() {
        _selectedItemIds.value = emptySet()
    }

    fun createAlbum(title: String) {
        viewModelScope.launch {
            val album = albumRepository.createAlbum(title)
            if (_selectedItemIds.value.isNotEmpty()) {
                albumRepository.addMediaToAlbum(album.albumId, _selectedItemIds.value.toList())
                clearSelection()
                _events.tryEmit(GalleryActionEvent.Message("Added to \"${album.title}\""))
            }
        }
    }

    fun addSelectedToAlbum(albumId: String) {
        viewModelScope.launch {
            val ids = _selectedItemIds.value.toList()
            if (ids.isNotEmpty()) {
                albumRepository.addMediaToAlbum(albumId, ids)
                clearSelection()
                _events.tryEmit(GalleryActionEvent.Message("Added ${ids.size} item(s) to album"))
            }
        }
    }

    fun addItemToAlbum(albumId: String, mediaId: String) {
        viewModelScope.launch {
            albumRepository.addMediaToAlbum(albumId, listOf(mediaId))
            _events.tryEmit(GalleryActionEvent.Message("Added to album"))
        }
    }

    fun removeItemFromAlbum(albumId: String, mediaId: String) {
        viewModelScope.launch {
            albumRepository.removeMediaFromAlbum(albumId, mediaId)
        }
    }

    fun renameAlbum(albumId: String, newTitle: String) {
        viewModelScope.launch {
            albumRepository.renameAlbum(albumId, newTitle)
        }
    }

    fun deleteAlbum(albumId: String) {
        viewModelScope.launch {
            albumRepository.deleteAlbum(albumId)
        }
    }

    fun observeAlbumMedia(albumId: String): Flow<List<VaultGalleryItem>> {
        return combine(
            albumRepository.observeMediaForAlbum(albumId),
            thumbnailMap,
        ) { items, thumbs ->
            items.map { it.toGalleryItem(thumbs) }
        }
    }

    fun observeAlbumItemCount(albumId: String): Flow<Int> =
        albumRepository.observeItemCountForAlbum(albumId)

    fun fetchCloudThumbnail(indexId: String) {
        val item = findByIndexId(indexId) ?: return
        requestThumbnail(item)
    }

    fun toggleFavorite(indexId: String) {
        val item = findByIndexId(indexId) ?: return
        viewModelScope.launch {
            unifiedMediaRepository.setFavorite(indexId, !item.favorite)
            indexRepository.pushFullSnapshot()
        }
    }

    fun backupSelected() {
        val ids = _selectedItemIds.value.toList()
        if (ids.isEmpty()) return
        clearSelection()
        _events.tryEmit(GalleryActionEvent.Message("Uploading ${ids.size} selected item(s) first…"))
        viewModelScope.launch {
            backupSessionManager.startBackupForMediaIds(ids, prioritizeToTop = true)
        }
    }

    fun backupItem(indexId: String) {
        _events.tryEmit(GalleryActionEvent.Message("Moved to top of backup queue — uploading next"))
        viewModelScope.launch {
            backupSessionManager.startBackupForMediaIds(listOf(indexId), prioritizeToTop = true)
        }
    }

    fun backupAllPending() {
        viewModelScope.launch {
            val session = backupSessionManager.backupAllLocalPending()
            if (session != null) {
                _events.tryEmit(GalleryActionEvent.Message("Backing up ${session.totalItems} item(s) to Telegram"))
            } else {
                _events.tryEmit(GalleryActionEvent.Message("All photos and videos are already backed up"))
            }
        }
    }

    fun pauseBackup() {
        viewModelScope.launch { backupSessionManager.pauseActiveSession() }
    }

    fun resumeBackup() {
        viewModelScope.launch {
            backupSessionManager.resumeActiveSession()
        }
    }

    fun moveSelectedToTrash() {
        val ids = _selectedItemIds.value.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            storageManagementRepository.moveToTrash(ids)
            clearSelection()
            _events.tryEmit(GalleryActionEvent.Message("Moved ${ids.size} item(s) to Trash"))
        }
    }

    fun moveToTrash(indexId: String) {
        viewModelScope.launch {
            storageManagementRepository.moveToTrash(listOf(indexId))
            _events.tryEmit(GalleryActionEvent.Message("Moved to Trash"))
        }
    }

    fun restoreFromTrash(ids: List<String>) {
        viewModelScope.launch {
            storageManagementRepository.restoreFromTrash(ids)
            _events.tryEmit(GalleryActionEvent.Message("Restored ${ids.size} item(s)"))
        }
    }

    fun deleteDeviceCopy(indexId: String) {
        val item = findByIndexId(indexId) ?: return
        viewModelScope.launch {
            when (val outcome = storageManagementRepository.deleteDeviceCopiesWithConsent(listOf(item.toUnifiedDomain()))) {
                is LocalDeletionOutcome.Completed -> {
                    _events.tryEmit(GalleryActionEvent.Message("Removed device copy (cloud copy kept)"))
                }
                is LocalDeletionOutcome.RequiresConfirmation -> {
                    _events.tryEmit(GalleryActionEvent.RequestDeviceDeleteConsent(outcome.intentSender, outcome.mediaIds))
                }
            }
        }
    }

    fun confirmDeviceCopiesDeleted(mediaIds: List<String>) {
        viewModelScope.launch {
            storageManagementRepository.confirmDeviceCopiesDeleted(mediaIds)
            _events.tryEmit(GalleryActionEvent.Message("Device copy removed"))
        }
    }

    fun deleteCloudCopy(indexId: String) {
        val item = findByIndexId(indexId) ?: return
        viewModelScope.launch {
            storageManagementRepository.deleteCloudCopy(item.toUnifiedDomain())
            _events.tryEmit(GalleryActionEvent.Message("Deleted from Telegram Vault"))
        }
    }

    fun deleteEverywhere(indexId: String) {
        val item = findByIndexId(indexId) ?: findTrashedByIndexId(indexId) ?: return
        viewModelScope.launch {
            storageManagementRepository.deleteEverywhere(item.toUnifiedDomain())
            _events.tryEmit(GalleryActionEvent.Message("Permanently deleted"))
        }
    }

    fun shareItem(indexId: String) {
        val item = findByIndexId(indexId) ?: return
        viewModelScope.launch {
            val uri = viewerRepository.getShareableUri(item.toUnifiedDomain())
            if (uri != null) {
                _events.tryEmit(GalleryActionEvent.ShareMedia(uri, item.mimeType))
            } else {
                _events.tryEmit(GalleryActionEvent.Message("Wait for download to finish before sharing"))
            }
        }
    }

    fun findByIndexId(indexId: String): VaultGalleryItem? =
        combinedItems.value.firstOrNull { it.indexId == indexId }

    private fun findTrashedByIndexId(indexId: String): VaultGalleryItem? =
        trashedItems.value.firstOrNull { it.indexId == indexId }

    fun fetchFullResolution(indexId: String, forceRetry: Boolean = false) {
        val item = findByIndexId(indexId) ?: return
        viewModelScope.launch {
            viewerRepository.fetchFullResolution(item.toUnifiedDomain(), forceRetry = forceRetry)
        }
    }

    fun downloadToGallery(indexId: String) {
        val item = findByIndexId(indexId) ?: return
        viewModelScope.launch {
            var state = viewerRepository.stateFor(indexId)
            if (state !is ViewerFileState.Ready) {
                viewerRepository.fetchFullResolution(item.toUnifiedDomain())
                state = viewerRepository.stateFor(indexId)
            }
            val localPath = (state as? ViewerFileState.Ready)?.localPath
            if (localPath == null) {
                _downloadResult.tryEmit(DownloadResult.Failure("File not ready yet"))
                return@launch
            }
            val uri = viewerRepository.saveToMediaStore(
                filename = item.displayName,
                mimeType = item.mimeType,
                createdAtMillis = item.takenAt,
                localPath = localPath,
            )
            if (uri != null) {
                _downloadResult.tryEmit(DownloadResult.Success)
            } else {
                _downloadResult.tryEmit(DownloadResult.Failure("Failed to save to device"))
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        mediaRepository.unregisterObserver()
    }

    private fun UnifiedMediaItem.toGalleryItem(thumbs: Map<String, String>): VaultGalleryItem {
        val safeId = id.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val cachedThumb = thumbs[id] ?: thumbs[safeId] ?: thumbnailRepository.getCachedThumbnailPath(id)
        val isBacked = backupStatus == BackupStatus.BACKED_UP ||
            backupStatus == BackupStatus.REMOTE_ONLY ||
            (telegramMessageId != null && telegramMessageId != 0L)
        val hasLocal = backupStatus != BackupStatus.REMOTE_ONLY && (localUri != null || !devicePath.isNullOrBlank())

        val entity = if (telegramChatId != null && telegramMessageId != null && telegramMessageId != 0L) {
            UploadedItemEntity(
                indexId = id,
                localUri = if (hasLocal) (localUri?.toString() ?: "") else "",
                displayName = filename,
                sizeBytes = sizeBytes,
                mimeType = mimeType,
                sha256 = sha256,
                takenAt = createdAt,
                telegramChatId = telegramChatId,
                telegramMessageId = telegramMessageId,
                uploadedAt = uploadedAt ?: modifiedAt,
                thumbnailRemoteId = thumbnailRemoteId ?: "",
            )
        } else null

        return VaultGalleryItem(
            indexId = id,
            localUri = if (hasLocal) (localUri?.toString() ?: devicePath ?: "") else "",
            devicePath = if (hasLocal) devicePath else null,
            displayName = filename,
            sizeBytes = sizeBytes,
            mimeType = mimeType,
            isUploading = backupStatus == BackupStatus.UPLOADING || backupStatus == BackupStatus.PENDING_BACKUP,
            isBackedUp = isBacked,
            backupStatus = backupStatus,
            entity = entity,
            thumbnailPath = cachedThumb,
            takenAt = createdAt,
            width = width,
            height = height,
            durationMs = durationMs,
            favorite = favorite,
            trashState = trashState,
            sha256 = sha256,
            telegramChatId = telegramChatId,
            telegramMessageId = telegramMessageId,
            thumbnailRemoteId = thumbnailRemoteId,
            uploadedAt = uploadedAt,
        )
    }
}

fun groupItemsByDate(items: List<VaultGalleryItem>): List<DateMediaGroup> {
    return items
        .groupBy { item -> getItemDate(item.takenAt) }
        .toSortedMap(compareByDescending { it })
        .map { (dateKey, itemList) ->
            DateMediaGroup(
                dateKey = dateKey,
                headerTitle = formatDateHeader(dateKey),
                items = itemList,
            )
        }
}
