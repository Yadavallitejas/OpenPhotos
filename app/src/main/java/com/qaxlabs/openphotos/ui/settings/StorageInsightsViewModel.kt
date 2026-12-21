package com.qaxlabs.openphotos.ui.settings

import android.content.IntentSender
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.qaxlabs.openphotos.data.LocalDeletionOutcome
import com.qaxlabs.openphotos.data.StorageManagementRepository
import com.qaxlabs.openphotos.data.StorageStats
import com.qaxlabs.openphotos.data.UnifiedMediaItem
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface FreeUpSpaceEvent {
    data class Freed(val bytes: Long, val count: Int) : FreeUpSpaceEvent
    data class NeedsConsent(
        val intentSender: IntentSender,
        val mediaIds: List<String>,
        val expectedBytes: Long,
    ) : FreeUpSpaceEvent
    data class CacheCleared(val bytes: Long) : FreeUpSpaceEvent
}

@HiltViewModel
class StorageInsightsViewModel @Inject constructor(
    private val storageRepo: StorageManagementRepository,
) : ViewModel() {

    private val _stats = MutableStateFlow(StorageStats())
    val stats: StateFlow<StorageStats> = _stats.asStateFlow()

    private val _isFreeingSpace = MutableStateFlow(false)
    val isFreeingSpace: StateFlow<Boolean> = _isFreeingSpace.asStateFlow()

    private val _events = MutableSharedFlow<FreeUpSpaceEvent>(extraBufferCapacity = 2)
    val events: SharedFlow<FreeUpSpaceEvent> = _events.asSharedFlow()

    init {
        loadStorageStats()
    }

    fun loadStorageStats() {
        viewModelScope.launch {
            _stats.value = storageRepo.calculateStorageStats()
        }
    }

    fun freeUpSpace() {
        viewModelScope.launch {
            _isFreeingSpace.value = true
            when (val outcome = storageRepo.freeUpSpaceWithConsent()) {
                is LocalDeletionOutcome.Completed -> {
                    _events.tryEmit(FreeUpSpaceEvent.Freed(outcome.freedBytes, outcome.deletedCount))
                    _stats.value = storageRepo.calculateStorageStats()
                }
                is LocalDeletionOutcome.RequiresConfirmation -> {
                    _events.tryEmit(
                        FreeUpSpaceEvent.NeedsConsent(
                            intentSender = outcome.intentSender,
                            mediaIds = outcome.mediaIds,
                            expectedBytes = outcome.expectedFreedBytes,
                        )
                    )
                }
            }
            _isFreeingSpace.value = false
        }
    }

    fun onDeviceDeletionConfirmed(mediaIds: List<String>, expectedBytes: Long) {
        viewModelScope.launch {
            storageRepo.confirmDeviceCopiesDeleted(mediaIds)
            _events.tryEmit(FreeUpSpaceEvent.Freed(expectedBytes, mediaIds.size))
            _stats.value = storageRepo.calculateStorageStats()
        }
    }

    fun clearCache() {
        viewModelScope.launch {
            val bytes = storageRepo.clearCache()
            _events.tryEmit(FreeUpSpaceEvent.CacheCleared(bytes))
            _stats.value = storageRepo.calculateStorageStats()
        }
    }

    fun deleteDeviceCopy(item: UnifiedMediaItem) {
        viewModelScope.launch {
            storageRepo.deleteDeviceCopy(item)
            loadStorageStats()
        }
    }

    fun deleteCloudCopy(item: UnifiedMediaItem) {
        viewModelScope.launch {
            storageRepo.deleteCloudCopy(item)
            loadStorageStats()
        }
    }

    fun deleteEverywhere(item: UnifiedMediaItem) {
        viewModelScope.launch {
            storageRepo.deleteEverywhere(item)
            loadStorageStats()
        }
    }
}
