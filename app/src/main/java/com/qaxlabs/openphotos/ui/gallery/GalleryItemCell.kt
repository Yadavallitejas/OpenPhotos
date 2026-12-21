package com.qaxlabs.openphotos.ui.gallery

import android.net.Uri
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PlayCircleFilled
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.qaxlabs.openphotos.data.BackupStatus
import com.qaxlabs.openphotos.ui.util.formatDuration
import java.io.File

/**
 * Google Photos-style square media tile with smooth scale selection,
 * video duration badge, favorite indicator, subtle backup status badge,
 * and on-demand cloud thumbnail loading.
 */
@OptIn(ExperimentalSharedTransitionApi::class, ExperimentalFoundationApi::class)
@Composable
fun GalleryItemCell(
    item: VaultGalleryItem,
    isSelected: Boolean = false,
    isMultiSelect: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
    onRequestThumbnail: () -> Unit = {},
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    modifier: Modifier = Modifier,
) {
    // Reset image state when a new thumbnailPath arrives so AsyncImage reloads cleanly
    var imageState by remember(item.indexId, item.thumbnailPath) {
        mutableStateOf<AsyncImagePainter.State>(AsyncImagePainter.State.Empty)
    }

    // Trigger on-demand cloud thumbnail download if this item needs a remote preview
    LaunchedEffect(item.indexId, item.thumbnailPath, item.localUri) {
        if (item.thumbnailPath.isNullOrBlank() && item.localUri.isBlank() && item.hasCloudCopy) {
            onRequestThumbnail()
        }
    }

    // If local URI failed to decode in Coil (e.g., stale URI), fall back to cloud thumbnail
    LaunchedEffect(imageState, item.indexId) {
        if (imageState is AsyncImagePainter.State.Error && item.hasCloudCopy) {
            onRequestThumbnail()
        }
    }

    val tileScale by animateFloatAsState(
        targetValue = if (isSelected) 0.86f else 1f,
        label = "tileScale",
    )

    val imageModel = remember(item.thumbnailPath, item.localUri, item.devicePath) {
        when {
            !item.thumbnailPath.isNullOrBlank() -> File(item.thumbnailPath)
            item.localUri.startsWith("content://") -> Uri.parse(item.localUri)
            item.localUri.startsWith("file://") -> File(item.localUri.removePrefix("file://"))
            item.localUri.startsWith("/") -> File(item.localUri)
            !item.devicePath.isNullOrBlank() -> File(item.devicePath)
            else -> null
        }
    }

    val sharedModifier = if (sharedTransitionScope != null && animatedVisibilityScope != null) {
        with(sharedTransitionScope) {
            Modifier.sharedElement(
                rememberSharedContentState(key = "photo_${item.indexId}"),
                animatedVisibilityScope = animatedVisibilityScope,
            )
        }
    } else Modifier

    Box(
        modifier = modifier
            .aspectRatio(1f)
            .background(
                if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                else MaterialTheme.colorScheme.surfaceContainerHigh
            )
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = tileScale
                    scaleY = tileScale
                }
                .clip(if (isSelected) RoundedCornerShape(8.dp) else RoundedCornerShape(0.dp)),
        ) {
            if (imageModel != null && imageState !is AsyncImagePainter.State.Error) {
                AsyncImage(
                    model = ImageRequest.Builder(LocalContext.current)
                        .data(imageModel)
                        .crossfade(true)
                        .size(280)
                        .build(),
                    contentDescription = item.displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .then(sharedModifier),
                    onState = { imageState = it },
                )
            } else {
                // Subtle placeholder while cloud thumbnail fetches or if local/remote preview failed
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    contentAlignment = Alignment.Center,
                ) {
                    if (item.hasCloudCopy && imageState !is AsyncImagePainter.State.Error) {
                        CircularProgressIndicator(
                            strokeWidth = 1.5.dp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                            modifier = Modifier.size(18.dp),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Cloud,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }

            // Subtle bottom gradient when badges are present for readability
            if (item.favorite || item.backupStatus != BackupStatus.BACKED_UP) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(28.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.35f))
                            )
                        ),
                )
            }

            // Video duration + play indicator (top-right, Google Photos style)
            if (item.isVideo) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .background(Color.Black.copy(alpha = 0.48f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    val dur = item.durationMs.formatDuration()
                    if (dur.isNotEmpty()) {
                        Text(
                            text = dur,
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    Icon(
                        imageVector = Icons.Filled.PlayCircleFilled,
                        contentDescription = "Video",
                        tint = Color.White,
                        modifier = Modifier.size(13.dp),
                    )
                }
            }

            // Favorite heart (bottom-left)
            if (item.favorite) {
                Icon(
                    imageVector = Icons.Filled.Favorite,
                    contentDescription = "Favorite",
                    tint = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp)
                        .size(15.dp),
                )
            }

            // Subtle backup status badge (bottom-right)
            when (item.backupStatus) {
                BackupStatus.UPLOADING -> {
                    CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 1.8.dp,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp)
                            .size(14.dp),
                    )
                }
                BackupStatus.PENDING_BACKUP -> {
                    Icon(
                        imageVector = Icons.Filled.Schedule,
                        contentDescription = "Queued for backup",
                        tint = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp)
                            .size(14.dp),
                    )
                }
                BackupStatus.LOCAL_ONLY -> {
                    Icon(
                        imageVector = Icons.Filled.CloudOff,
                        contentDescription = "Not backed up",
                        tint = Color.White.copy(alpha = 0.78f),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp)
                            .size(14.dp),
                    )
                }
                BackupStatus.REMOTE_ONLY -> {
                    Icon(
                        imageVector = Icons.Filled.Cloud,
                        contentDescription = "Stored in Telegram cloud",
                        tint = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp)
                            .size(14.dp),
                    )
                }
                BackupStatus.FAILED, BackupStatus.OVERSIZED -> {
                    Icon(
                        imageVector = Icons.Filled.ErrorOutline,
                        contentDescription = "Backup issue",
                        tint = Color(0xFFFFB4AB),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp)
                            .size(15.dp),
                    )
                }
                BackupStatus.BACKED_UP -> {
                    // Clean tile, just like Google Photos!
                }
            }
        }

        // Selection circle (top-left)
        if (isMultiSelect || isSelected) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(
                        if (isSelected) MaterialTheme.colorScheme.primary
                        else Color.Black.copy(alpha = 0.35f)
                    )
                    .border(
                        width = if (isSelected) 0.dp else 1.5.dp,
                        color = if (isSelected) Color.Transparent else Color.White,
                        shape = CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (isSelected) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = "Selected",
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
    }
}
