package com.qaxlabs.openphotos.ui.upload

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.HourglassBottom
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.qaxlabs.openphotos.data.FloodWaitState
import com.qaxlabs.openphotos.data.UploadQueueItem
import com.qaxlabs.openphotos.data.UploadState
import com.qaxlabs.openphotos.data.db.BackupTaskEntity
import com.qaxlabs.openphotos.data.engine.ActiveUploadProgress
import com.qaxlabs.openphotos.ui.util.formatFileSize
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.ceil

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UploadScreen(
    onDone: () -> Unit,
    onBack: () -> Unit = onDone,
    vm: UploadViewModel = hiltViewModel(),
) {
    val queue by vm.queue.collectAsStateWithLifecycle()
    val floodWaitState by vm.floodWaitState.collectAsStateWithLifecycle()
    val activeSession by vm.activeSession.collectAsStateWithLifecycle()
    val latestSession by vm.latestSession.collectAsStateWithLifecycle()
    val adaptiveFloodWait by vm.adaptiveFloodWaitState.collectAsStateWithLifecycle()
    val persistentTasks by vm.persistentTasks.collectAsStateWithLifecycle()
    val activeUploadProgress by vm.activeUploadProgress.collectAsStateWithLifecycle()
    val displaySession = activeSession ?: latestSession

    val effectiveFloodWait = if (floodWaitState is FloodWaitState.Waiting) floodWaitState else adaptiveFloodWait

    val doneCount = remember(queue) { queue.count { it.state is UploadState.Done } }
    val totalCount = remember(queue) { queue.size }
    val isAllFinished = remember(queue) {
        queue.isNotEmpty() && queue.none { it.state is UploadState.Queued || it.state is UploadState.Uploading }
    }

    val effectiveDoneCount = displaySession?.completedItems ?: doneCount
    val effectiveTotalCount = displaySession?.totalItems ?: totalCount
    val effectiveIsFinished = if (displaySession != null) {
        displaySession.status == "COMPLETED" || displaySession.status == "CANCELLED"
    } else isAllFinished

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Backing up to Telegram Vault", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        if (effectiveTotalCount > 0) {
                            Text(
                                text = "$effectiveDoneCount of $effectiveTotalCount completed",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (effectiveIsFinished && effectiveTotalCount > 0) {
                        TextButton(onClick = {
                            vm.clearQueue()
                            onDone()
                        }) {
                            Text("Done")
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(MaterialTheme.colorScheme.background),
        ) {
            FloodWaitBanner(effectiveFloodWait)

            if (displaySession != null) {
                val session = displaySession
                val failedInSession = persistentTasks.count { it.state == "FAILED" || it.state == "ACCOUNT_RESTRICTED" }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = when {
                                    session.status == "PAUSED" -> "Backup Paused"
                                    session.status == "ACTIVE" -> "Active Backup Session"
                                    failedInSession > 0 -> "Backup Finished ($failedInSession failed)"
                                    else -> "Backup Completed"
                                },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "${session.completedItems} / ${session.totalItems} items • ${session.uploadedBytes.formatFileSize()} / ${session.totalBytes.formatFileSize()}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row {
                            if (session.status == "ACTIVE") {
                                IconButton(onClick = { vm.pauseBackup() }) {
                                    Icon(Icons.Filled.Pause, contentDescription = "Pause")
                                }
                            } else if (session.status == "PAUSED") {
                                IconButton(onClick = { vm.resumeBackup() }) {
                                    Icon(Icons.Filled.PlayArrow, contentDescription = "Resume")
                                }
                            }
                            if (session.status in listOf("ACTIVE", "PAUSED")) {
                                IconButton(onClick = { vm.cancelBackup() }) {
                                    Icon(Icons.Filled.Close, contentDescription = "Cancel", tint = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }

            if (!effectiveIsFinished && effectiveTotalCount > 0) {
                LinearProgressIndicator(
                    progress = { effectiveDoneCount.toFloat() / effectiveTotalCount.coerceAtLeast(1) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            if (persistentTasks.isEmpty() && queue.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CloudDone,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(48.dp),
                        )
                        Text(
                            text = "No active uploads",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = "Select photos or enable Auto-Backup to queue uploads.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (persistentTasks.isNotEmpty()) {
                        items(persistentTasks, key = { it.taskId }) { task ->
                            PersistentTaskRow(
                                task = task,
                                activeProgress = if (activeUploadProgress?.mediaId == task.mediaId) activeUploadProgress else null,
                                onRetry = { vm.retryUpload(task.taskId) },
                            )
                        }
                    } else {
                        items(queue, key = { it.id }) { item ->
                            UploadItemRow(
                                item = item,
                                onRetry = { vm.retryUpload(item.id) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PersistentTaskRow(
    task: BackupTaskEntity,
    activeProgress: ActiveUploadProgress?,
    onRetry: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = activeProgress?.filename ?: task.mediaId,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${task.totalBytes.formatFileSize()} • ${task.state}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (task.state == "UPLOADING" && activeProgress != null) {
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { activeProgress.fraction },
                    modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = "${activeProgress.bytesUploaded.formatFileSize()} / ${activeProgress.totalBytes.formatFileSize()}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (task.state == "FAILED" && !task.lastError.isNullOrBlank()) {
                Text(
                    text = task.lastError,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(Modifier.width(10.dp))

        when (task.state) {
            "COMPLETED" -> Icon(Icons.Filled.CheckCircle, contentDescription = "Done", tint = MaterialTheme.colorScheme.secondary)
            "UPLOADING" -> CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            "FAILED", "ACCOUNT_RESTRICTED" -> {
                IconButton(onClick = onRetry) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Retry", tint = MaterialTheme.colorScheme.error)
                }
            }
            "FLOOD_WAIT" -> Icon(Icons.Filled.HourglassBottom, contentDescription = "Rate limited", tint = MaterialTheme.colorScheme.error)
            else -> Icon(Icons.Filled.Schedule, contentDescription = "Queued", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun UploadItemRow(
    item: UploadQueueItem,
    onRetry: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = item.mediaItem.uri,
            contentDescription = item.mediaItem.displayName,
            modifier = Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.mediaItem.displayName,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = item.mediaItem.sizeBytes.formatFileSize(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (item.state is UploadState.Uploading) {
                val uploading = item.state as UploadState.Uploading
                Spacer(Modifier.height(4.dp))
                if (uploading.isIndeterminate) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(3.dp))
                } else {
                    LinearProgressIndicator(
                        progress = { uploading.fraction },
                        modifier = Modifier.fillMaxWidth().height(3.dp),
                    )
                }
            }
            if (item.state is UploadState.Failed) {
                Text(
                    text = (item.state as UploadState.Failed).reason,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        when (item.state) {
            is UploadState.Queued -> Icon(Icons.Filled.Schedule, contentDescription = "Queued", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            is UploadState.Uploading -> Box(Modifier.size(10.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
            is UploadState.Done -> Icon(Icons.Filled.CheckCircle, contentDescription = "Done", tint = MaterialTheme.colorScheme.secondary)
            is UploadState.Failed -> IconButton(onClick = onRetry) {
                Icon(Icons.Filled.Refresh, contentDescription = "Retry", tint = MaterialTheme.colorScheme.error)
            }
            is UploadState.Oversized -> Icon(Icons.Filled.Warning, contentDescription = "Too large", tint = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun FloodWaitBanner(state: FloodWaitState) {
    AnimatedVisibility(
        visible = state is FloodWaitState.Waiting,
        enter = expandVertically(),
        exit = shrinkVertically(),
    ) {
        if (state is FloodWaitState.Waiting) {
            val remainingSecs by produceState(initialValue = 0L, state) {
                while (isActive) {
                    val secs = ((state.resumesAt - System.currentTimeMillis()) / 1_000L).coerceAtLeast(0L)
                    value = secs
                    if (secs == 0L) break
                    delay(1_000L)
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.errorContainer)
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(Icons.Filled.HourglassBottom, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Upload paused — Telegram rate limit",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        fontWeight = FontWeight.SemiBold,
                    )
                    val resumeText = when {
                        remainingSecs >= 60L -> "Auto-resuming in ~${ceil(remainingSecs / 60.0).toLong()} min"
                        remainingSecs > 0L -> "Auto-resuming in ${remainingSecs}s"
                        else -> "Auto-resuming shortly…"
                    }
                    Text(
                        text = resumeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.8f),
                    )
                }
            }
        }
    }
}
