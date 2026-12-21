package com.qaxlabs.openphotos.ui.upload

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.qaxlabs.openphotos.data.FloodWaitState
import com.qaxlabs.openphotos.data.MediaItem
import com.qaxlabs.openphotos.data.UploadQueueItem
import com.qaxlabs.openphotos.data.UploadRepository
import com.qaxlabs.openphotos.data.UploadState
import com.qaxlabs.openphotos.data.db.BackupSessionEntity
import com.qaxlabs.openphotos.data.db.BackupTaskDao
import com.qaxlabs.openphotos.data.db.BackupTaskEntity
import com.qaxlabs.openphotos.data.engine.ActiveUploadProgress
import com.qaxlabs.openphotos.data.engine.AdaptiveUploadScheduler
import com.qaxlabs.openphotos.data.engine.BackupSessionManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class UploadViewModel @Inject constructor(
    private val uploadRepository: UploadRepository,
    private val sessionManager: BackupSessionManager,
    private val adaptiveScheduler: AdaptiveUploadScheduler,
    private val backupTaskDao: BackupTaskDao,
) : ViewModel() {

    /** Active or paused backup session state. */
    val activeSession: StateFlow<BackupSessionEntity?> = sessionManager.observeActiveSession()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = null,
        )

    /** Latest backup session (includes completed/failed so errors remain visible in UploadScreen). */
    val latestSession: StateFlow<BackupSessionEntity?> = backupTaskDao.observeLatestSession()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = null,
        )

    /** Persistent backup tasks for current or latest session. */
    val persistentTasks: StateFlow<List<BackupTaskEntity>> = latestSession
        .flatMapLatest { session ->
            if (session != null) {
                backupTaskDao.observeTasksForSession(session.sessionId)
            } else {
                flowOf(emptyList())
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList(),
        )

    /** Adaptive upload scheduler flood wait state. */
    val adaptiveFloodWaitState: StateFlow<FloodWaitState> = adaptiveScheduler.floodWaitState

    /** Real-time currently uploading file progress. */
    val activeUploadProgress: StateFlow<ActiveUploadProgress?> = adaptiveScheduler.activeUploadProgress

    /** Legacy queue snapshot (kept for compatibility). */
    val queue: StateFlow<List<UploadQueueItem>> = uploadRepository.queue

    val floodWaitState: StateFlow<FloodWaitState> = uploadRepository.floodWaitState

    val doneCount: Int
        get() = uploadRepository.queue.value.count { it.state is UploadState.Done }

    val totalCount: Int
        get() = uploadRepository.queue.value.size

    val oversizedCount: Int
        get() = uploadRepository.queue.value.count { it.state is UploadState.Oversized }

    val failedCount: Int
        get() = uploadRepository.queue.value.count { it.state is UploadState.Failed }

    val hasActiveUploads: Boolean
        get() = uploadRepository.queue.value.any { it.state is UploadState.Uploading }

    val isAllFinished: Boolean
        get() = uploadRepository.queue.value.isNotEmpty() &&
            uploadRepository.queue.value.none { it.state is UploadState.Queued || it.state is UploadState.Uploading }

    /**
     * Starts a persistent backup session for user-selected device [items]
     * without duplicating into the legacy queue.
     */
    fun startUserBackupSession(items: List<MediaItem>) {
        viewModelScope.launch {
            sessionManager.startUserBackupSession(items)
        }
    }

    fun startUpload(items: List<MediaItem>) = startUserBackupSession(items)

    fun backupAllUnbacked() {
        viewModelScope.launch {
            sessionManager.backupAllLocalPending()
        }
    }

    fun clearQueue() {
        uploadRepository.clearQueue()
    }

    fun retryUpload(itemId: String) {
        uploadRepository.retryItem(itemId)
        viewModelScope.launch {
            sessionManager.retryTask(itemId)
        }
    }

    fun pauseBackup() {
        viewModelScope.launch {
            sessionManager.pauseActiveSession()
        }
    }

    fun resumeBackup() {
        viewModelScope.launch {
            sessionManager.resumeActiveSession()
            adaptiveScheduler.executePendingTasks()
        }
    }

    fun cancelBackup() {
        viewModelScope.launch {
            sessionManager.cancelActiveSession()
        }
    }
}
