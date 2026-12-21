package com.qaxlabs.openphotos.ui.settings

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.PermMedia
import androidx.compose.material.icons.filled.Queue
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.qaxlabs.openphotos.ui.components.BackupStatusCard
import com.qaxlabs.openphotos.ui.components.BottomNavCapsule
import com.qaxlabs.openphotos.ui.components.NavDestination
import com.qaxlabs.openphotos.ui.gallery.GalleryViewModel
import com.qaxlabs.openphotos.ui.upload.UploadViewModel
import com.qaxlabs.openphotos.ui.util.formatFileSize

/**
 * Google Photos-style Backup & Storage Hub ("Backup" tab).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StorageDashboardScreen(
    onNavigateDestination: (NavDestination) -> Unit = {},
    onOpenMediaPicker: () -> Unit = {},
    onOpenUploadQueue: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    showBottomBar: Boolean = true,
    vm: StorageInsightsViewModel = hiltViewModel(),
    backupSettingsVm: BackupSettingsViewModel = hiltViewModel(),
    uploadVm: UploadViewModel = hiltViewModel(),
    galleryVm: GalleryViewModel = hiltViewModel(),
) {
    val stats by vm.stats.collectAsStateWithLifecycle()
    val isFreeingSpace by vm.isFreeingSpace.collectAsStateWithLifecycle()
    val autoBackupEnabled by backupSettingsVm.autoBackupEnabled.collectAsStateWithLifecycle()
    val wifiOnly by backupSettingsVm.wifiOnly.collectAsStateWithLifecycle()
    val activeSession by uploadVm.activeSession.collectAsStateWithLifecycle()
    val activeUploadProgress by uploadVm.activeUploadProgress.collectAsStateWithLifecycle()
    val isRefreshing by galleryVm.isRefreshing.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    var showFreeUpDialog by remember { mutableStateOf(false) }
    var pendingConsentIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var pendingExpectedBytes by remember { mutableLongStateOf(0L) }

    val deleteConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && pendingConsentIds.isNotEmpty()) {
            vm.onDeviceDeletionConfirmed(pendingConsentIds, pendingExpectedBytes)
        }
        pendingConsentIds = emptyList()
        pendingExpectedBytes = 0L
    }

    LaunchedEffect(Unit) {
        vm.loadStorageStats()
        vm.events.collect { event ->
            when (event) {
                is FreeUpSpaceEvent.Freed -> {
                    snackbarHostState.showSnackbar("Freed ${event.bytes.formatFileSize()} (${event.count} items)")
                }
                is FreeUpSpaceEvent.NeedsConsent -> {
                    pendingConsentIds = event.mediaIds
                    pendingExpectedBytes = event.expectedBytes
                    deleteConsentLauncher.launch(IntentSenderRequest.Builder(event.intentSender).build())
                }
                is FreeUpSpaceEvent.CacheCleared -> {
                    snackbarHostState.showSnackbar("Cleared ${event.bytes.formatFileSize()} of cache")
                }
            }
        }
    }

    if (showFreeUpDialog) {
        AlertDialog(
            onDismissRequest = { showFreeUpDialog = false },
            title = { Text("Free up ${stats.recoverableBytes.formatFileSize()}?") },
            text = {
                Text(
                    "Remove original photos and videos from your device that are already safely backed up in your Telegram Vault. You can still view and download them anytime in OpenPhotos."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        vm.freeUpSpace()
                        showFreeUpDialog = false
                    },
                ) {
                    Text("Free up space")
                }
            },
            dismissButton = {
                TextButton(onClick = { showFreeUpDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Backup & Storage",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Medium,
                    )
                },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = "Settings")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        bottomBar = {
            if (showBottomBar) {
                BottomNavCapsule(
                    currentDestination = NavDestination.BACKUP,
                    onNavigate = onNavigateDestination,
                )
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // ── Active Backup Session Card ──────────────────────────────────
            val session = activeSession
            if (session != null && session.status in listOf("ACTIVE", "PAUSED")) {
                BackupStatusCard(
                    session = session,
                    currentFileName = activeUploadProgress?.filename,
                    currentBytesUploaded = activeUploadProgress?.bytesUploaded ?: 0L,
                    currentTotalBytes = activeUploadProgress?.totalBytes ?: 0L,
                    onPause = { uploadVm.pauseBackup() },
                    onResume = { uploadVm.resumeBackup() },
                    onOpenDetails = onOpenUploadQueue,
                )
            }

            // ── Backup Summary Card ─────────────────────────────────────────
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = if (stats.localOnlyCount == 0 && stats.cloudCount > 0) Icons.Filled.CloudDone else Icons.Filled.CloudSync,
                            contentDescription = null,
                            tint = if (stats.localOnlyCount == 0 && stats.cloudCount > 0) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = when {
                                    stats.localOnlyCount == 0 && stats.cloudCount > 0 -> "Backup complete"
                                    stats.localOnlyCount > 0 -> "${stats.localOnlyCount} item(s) not backed up"
                                    else -> "Telegram Cloud Vault"
                                },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "${stats.cloudCount} items in Telegram (${stats.totalCloudBytes.formatFileSize()})",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            onClick = { uploadVm.backupAllUnbacked() },
                            enabled = stats.localOnlyCount > 0 || stats.failedCount > 0,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Filled.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Back up all")
                        }
                        OutlinedButton(
                            onClick = onOpenMediaPicker,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Filled.PermMedia, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Pick photos")
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Automatic backup",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Switch(
                            checked = autoBackupEnabled,
                            onCheckedChange = { backupSettingsVm.setAutoBackupEnabled(it) },
                        )
                    }

                    if (autoBackupEnabled) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Back up over Wi-Fi only",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Switch(
                                checked = wifiOnly,
                                onCheckedChange = { backupSettingsVm.setWifiOnly(it) },
                            )
                        }
                    }
                }
            }

            // ── Free Up Device Space Card ───────────────────────────────────
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DeleteSweep,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(26.dp),
                        )
                        Column {
                            Text(
                                text = "Free up space on this device",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = if (stats.recoverableBytes > 0L) {
                                    "${stats.recoverableBytes.formatFileSize()} (${stats.backedUpCount} backed-up items) can be safely removed from device"
                                } else {
                                    "No duplicate backed-up local files to remove"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    Button(
                        onClick = { showFreeUpDialog = true },
                        enabled = stats.recoverableBytes > 0L && !isFreeingSpace,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (isFreeingSpace) {
                            CircularProgressIndicator(
                                color = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Text(
                                if (stats.recoverableBytes > 0L) "Free up ${stats.recoverableBytes.formatFileSize()}"
                                else "Nothing to free up"
                            )
                        }
                    }
                }
            }

            // ── Storage Breakdown ───────────────────────────────────────────
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(Icons.Filled.Smartphone, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("Storage Overview", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    }
                    StorageMetricRow("On device", "${stats.localCount} items • ${stats.totalLocalBytes.formatFileSize()}")
                    StorageMetricRow("In Telegram Vault", "${stats.cloudCount} items • ${stats.totalCloudBytes.formatFileSize()}")
                    StorageMetricRow("Cloud-only (freed from device)", "${stats.remoteOnlyCount} items")
                    StorageMetricRow("Queued / uploading", "${stats.pendingCount} items")
                    if (stats.failedCount > 0) {
                        StorageMetricRow("Failed", "${stats.failedCount} items")
                    }
                }
            }

            // ── Quick Utilities ─────────────────────────────────────────────
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column {
                    ListItem(
                        headlineContent = { Text("Sync with Telegram Vault") },
                        supportingContent = { Text("Restore remote index, albums & orphaned uploads") },
                        leadingContent = {
                            if (isRefreshing) {
                                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Filled.Sync, contentDescription = null)
                            }
                        },
                        modifier = Modifier
                            .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                            .clickable(enabled = !isRefreshing) { galleryVm.refreshLibrary() },
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    ListItem(
                        headlineContent = { Text("Upload queue & activity") },
                        supportingContent = { Text("View task progress, pause, resume, or retry") },
                        leadingContent = { Icon(Icons.Filled.Queue, contentDescription = null) },
                        modifier = Modifier.clickable(onClick = onOpenUploadQueue),
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    ListItem(
                        headlineContent = { Text("Clear local preview cache") },
                        supportingContent = {
                            val totalCache = stats.thumbnailCacheBytes + stats.fullresCacheBytes
                            Text("Thumbnails: ${stats.thumbnailCacheBytes.formatFileSize()} • Originals: ${stats.fullresCacheBytes.formatFileSize()} (${totalCache.formatFileSize()})")
                        },
                        leadingContent = { Icon(Icons.Filled.CleaningServices, contentDescription = null) },
                        modifier = Modifier
                            .clip(RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp))
                            .clickable { vm.clearCache() },
                    )
                }
            }
        }
    }
}

@Composable
private fun StorageMetricRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
