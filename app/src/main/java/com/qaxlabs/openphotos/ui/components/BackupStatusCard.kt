package com.qaxlabs.openphotos.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qaxlabs.openphotos.data.db.BackupSessionEntity
import com.qaxlabs.openphotos.ui.util.formatFileSize

/**
 * Compact Google Photos-Style Backup Status Card.
 */
@Composable
fun BackupStatusCard(
    session: BackupSessionEntity,
    currentFileName: String? = null,
    currentBytesUploaded: Long = 0L,
    currentTotalBytes: Long = 0L,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onOpenDetails: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val effectiveUploaded = (session.uploadedBytes + currentBytesUploaded).coerceAtMost(session.totalBytes.coerceAtLeast(1L))
    val progressFraction = if (session.totalBytes > 0L) {
        (effectiveUploaded.toFloat() / session.totalBytes.toFloat()).coerceIn(0f, 1f)
    } else 0f

    val percentage = (progressFraction * 100).toInt()
    val remaining = (session.totalItems - session.completedItems - session.failedItems).coerceAtLeast(0)
    if (remaining <= 0 || session.status == "COMPLETED") return

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 2.dp,
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenDetails),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.CloudUpload,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(26.dp),
            )

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = if (session.status == "PAUSED") {
                            "Backup paused"
                        } else {
                            "Backing up • $remaining left"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "$percentage%",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }

                if (!currentFileName.isNullOrEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    val detailText = if (currentTotalBytes > 0L) {
                        "$currentFileName • ${currentBytesUploaded.formatFileSize()} / ${currentTotalBytes.formatFileSize()}"
                    } else {
                        currentFileName
                    }
                    Text(
                        text = detailText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { progressFraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp)),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                )
            }

            IconButton(
                onClick = {
                    if (session.status == "PAUSED") onResume() else onPause()
                },
            ) {
                Icon(
                    imageVector = if (session.status == "PAUSED") Icons.Filled.PlayArrow else Icons.Filled.Pause,
                    contentDescription = if (session.status == "PAUSED") "Resume Backup" else "Pause Backup",
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}
