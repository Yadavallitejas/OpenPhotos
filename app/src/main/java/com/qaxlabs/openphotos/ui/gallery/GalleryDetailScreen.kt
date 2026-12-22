package com.qaxlabs.openphotos.ui.gallery

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.ImageNotSupported
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem as Media3MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.qaxlabs.openphotos.data.BackupStatus
import com.qaxlabs.openphotos.data.ViewerFileState
import com.qaxlabs.openphotos.ui.util.formatDuration
import com.qaxlabs.openphotos.ui.util.formatFileSize
import kotlinx.coroutines.delay
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private const val MAX_ZOOM = 5f
private const val MIN_ZOOM = 1f

private val detailDateFormatter = DateTimeFormatter
    .ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
    .withZone(ZoneId.systemDefault())

/**
 * Full-screen Google Photos-style media viewer.
 */
@OptIn(ExperimentalSharedTransitionApi::class, ExperimentalMaterial3Api::class)
@Composable
fun GalleryDetailScreen(
    initialIndexId: String,
    onBack: () -> Unit,
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    vm: GalleryViewModel = hiltViewModel(),
) {
    val items by vm.combinedItems.collectAsStateWithLifecycle()
    val viewerStateMap by vm.viewerStateMap.collectAsStateWithLifecycle()
    val albums by vm.allAlbums.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    var showInfoSheet by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showAlbumSheet by remember { mutableStateOf(false) }
    var pendingDeleteIds by remember { mutableStateOf<List<String>>(emptyList()) }

    val deleteConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && pendingDeleteIds.isNotEmpty()) {
            vm.confirmDeviceCopiesDeleted(pendingDeleteIds)
        }
        pendingDeleteIds = emptyList()
    }

    LaunchedEffect(Unit) {
        vm.downloadResult.collect { result ->
            when (result) {
                is DownloadResult.Success -> snackbarHostState.showSnackbar("Saved to device gallery")
                is DownloadResult.Failure -> snackbarHostState.showSnackbar("Download failed: ${result.reason}")
            }
        }
    }

    LaunchedEffect(Unit) {
        vm.events.collect { event ->
            when (event) {
                is GalleryActionEvent.Message -> snackbarHostState.showSnackbar(event.text)
                is GalleryActionEvent.ShareMedia -> {
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = event.mimeType.ifBlank { "*/*" }
                        putExtra(Intent.EXTRA_STREAM, event.uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(shareIntent, "Share via"))
                }
                is GalleryActionEvent.RequestDeviceDeleteConsent -> {
                    pendingDeleteIds = event.mediaIds
                    deleteConsentLauncher.launch(IntentSenderRequest.Builder(event.intentSender).build())
                }
            }
        }
    }

    val targetPage = remember(items, initialIndexId) {
        items.indexOfFirst { it.indexId == initialIndexId }
    }

    if (items.isEmpty() || targetPage < 0) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(color = Color.White)
        }
        return
    }

    val pagerState = rememberPagerState(initialPage = targetPage) { items.size }
    val currentItem = items.getOrNull(pagerState.currentPage)
    var controlsVisible by remember { mutableStateOf(true) }
    var isCurrentPageZoomed by remember { mutableStateOf(false) }

    // Fetch full-resolution image immediately on page change
    LaunchedEffect(pagerState.currentPage, items.size) {
        val current = items.getOrNull(pagerState.currentPage) ?: return@LaunchedEffect
        isCurrentPageZoomed = false
        if (!current.isVideo) {
            vm.fetchFullResolution(current.indexId)
        }
    }

    // Auto-hide controls after 4 s when not inspecting sheets
    LaunchedEffect(controlsVisible, showInfoSheet, showDeleteDialog, showAlbumSheet) {
        if (controlsVisible && !showInfoSheet && !showDeleteDialog && !showAlbumSheet) {
            delay(4_000)
            controlsVisible = false
        }
    }

    val currentViewerState = currentItem?.indexId?.let { viewerStateMap[it] } ?: ViewerFileState.Idle

    Scaffold(
        containerColor = Color.Black,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(Color.Black),
        ) {
            HorizontalPager(
                state = pagerState,
                userScrollEnabled = !isCurrentPageZoomed,
                modifier = Modifier.fillMaxSize(),
                key = { items.getOrNull(it)?.indexId ?: it },
            ) { page ->
                val item = items.getOrNull(page) ?: return@HorizontalPager
                val fileState = viewerStateMap[item.indexId] ?: ViewerFileState.Idle
                if (item.isVideo) {
                    VideoPage(
                        item = item,
                        isCurrentPage = pagerState.settledPage == page,
                        fileState = fileState,
                        onFetchRequested = { vm.fetchFullResolution(item.indexId, forceRetry = true) },
                        onTap = { controlsVisible = !controlsVisible },
                    )
                } else {
                    ImagePage(
                        item = item,
                        fileState = fileState,
                        onRetry = { vm.fetchFullResolution(item.indexId, forceRetry = true) },
                        sharedTransitionScope = sharedTransitionScope,
                        animatedVisibilityScope = animatedVisibilityScope,
                        onZoomChanged = { zoomed ->
                            if (pagerState.currentPage == page) {
                                isCurrentPageZoomed = zoomed
                            }
                        },
                        onTap = { controlsVisible = !controlsVisible },
                    )
                }
            }

            // ── Top Google Photos Bar ───────────────────────────────────────
            AnimatedVisibility(
                visible = controlsVisible,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent)
                            )
                        )
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                                tint = Color.White,
                            )
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            val formattedDate = remember(currentItem?.takenAt) {
                                val millis = normalizeEpochMillis(currentItem?.takenAt ?: 0L)
                                if (millis > 0L) {
                                    runCatching { detailDateFormatter.format(Instant.ofEpochMilli(millis)) }.getOrDefault("")
                                } else ""
                            }
                            Text(
                                text = formattedDate.ifBlank { currentItem?.displayName ?: "" },
                                style = MaterialTheme.typography.titleSmall,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${pagerState.currentPage + 1} of ${items.size}",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.72f),
                            )
                        }

                        if (currentItem != null) {
                            // Favorite toggle
                            IconButton(onClick = { vm.toggleFavorite(currentItem.indexId) }) {
                                Icon(
                                    imageVector = if (currentItem.favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                                    contentDescription = "Favorite",
                                    tint = if (currentItem.favorite) Color(0xFFFF6B81) else Color.White,
                                )
                            }

                            // Backup status / Back up now action
                            when {
                                currentItem.hasCloudCopy -> {
                                    IconButton(onClick = { showInfoSheet = true }) {
                                        Icon(
                                            imageVector = Icons.Filled.CloudDone,
                                            contentDescription = "Backed up in Telegram",
                                            tint = Color(0xFF6DD58C),
                                        )
                                    }
                                }
                                currentItem.backupStatus == BackupStatus.UPLOADING -> {
                                    Box(
                                        modifier = Modifier.size(48.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        CircularProgressIndicator(
                                            color = Color.White,
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                                currentItem.backupStatus == BackupStatus.PENDING_BACKUP -> {
                                    IconButton(onClick = { vm.backupItem(currentItem.indexId) }) {
                                        Icon(
                                            imageVector = Icons.Filled.CloudUpload,
                                            contentDescription = "Queued — tap to upload next",
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                                else -> {
                                    IconButton(onClick = { vm.backupItem(currentItem.indexId) }) {
                                        Icon(
                                            imageVector = Icons.Filled.CloudUpload,
                                            contentDescription = "Back up to Telegram",
                                            tint = Color.White,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // ── Download Progress Overlay ───────────────────────────────────
            if (currentViewerState is ViewerFileState.Loading && currentItem?.isVideo == false) {
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(top = 64.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Surface(
                        color = Color.Black.copy(alpha = 0.68f),
                        shape = RoundedCornerShape(20.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(
                                progress = { currentViewerState.progress.coerceAtLeast(0.05f) },
                                color = Color.White,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(14.dp),
                            )
                            val pct = (currentViewerState.progress * 100).toInt()
                            Text(
                                text = if (pct > 0) "Loading original… $pct%" else "Loading original…",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                            )
                        }
                    }
                }
            }

            // ── Bottom Google Photos Action Bar ─────────────────────────────
            AnimatedVisibility(
                visible = controlsVisible && currentItem != null,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                currentItem?.let { item ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f))
                                )
                            )
                            .navigationBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            DetailActionButton(
                                icon = Icons.Filled.Share,
                                label = "Share",
                                onClick = { vm.shareItem(item.indexId) },
                            )
                            DetailActionButton(
                                icon = Icons.Filled.Download,
                                label = if (item.hasLocalCopy) "On device" else "Download",
                                enabled = !item.hasLocalCopy && item.hasCloudCopy,
                                onClick = { vm.downloadToGallery(item.indexId) },
                            )
                            DetailActionButton(
                                icon = Icons.Filled.LibraryAdd,
                                label = "Album",
                                onClick = { showAlbumSheet = true },
                            )
                            DetailActionButton(
                                icon = Icons.Filled.Info,
                                label = "Details",
                                onClick = { showInfoSheet = true },
                            )
                            DetailActionButton(
                                icon = Icons.Filled.DeleteOutline,
                                label = "Delete",
                                onClick = { showDeleteDialog = true },
                            )
                        }
                    }
                }
            }
        }
    }

    // ── Details Bottom Sheet ────────────────────────────────────────────────
    if (showInfoSheet && currentItem != null) {
        ModalBottomSheet(
            onDismissRequest = { showInfoSheet = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Details",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )

                val millis = normalizeEpochMillis(currentItem.takenAt)
                val dateText = if (millis > 0L) {
                    runCatching { detailDateFormatter.format(Instant.ofEpochMilli(millis)) }.getOrDefault("Unknown")
                } else "Unknown"

                DetailMetaRow("Filename", currentItem.displayName)
                DetailMetaRow("Date", dateText)
                if (currentItem.width > 0 && currentItem.height > 0) {
                    DetailMetaRow("Resolution", "${currentItem.width} × ${currentItem.height}")
                }
                if (currentItem.isVideo && currentItem.durationMs > 0L) {
                    DetailMetaRow("Duration", currentItem.durationMs.formatDuration())
                }
                DetailMetaRow("Size & Type", "${currentItem.sizeBytes.formatFileSize()} • ${currentItem.mimeType}")
                DetailMetaRow(
                    "Storage",
                    when {
                        currentItem.hasLocalCopy && currentItem.hasCloudCopy -> "Backed up (On device + Telegram Vault)"
                        currentItem.hasCloudCopy -> "Cloud only (Telegram Vault)"
                        else -> "On device only (Not backed up)"
                    }
                )
                if (!currentItem.devicePath.isNullOrBlank()) {
                    DetailMetaRow("Device Path", currentItem.devicePath)
                }
                if (currentItem.hasCloudCopy) {
                    DetailMetaRow("Telegram Message ID", "#${currentItem.telegramMessageId}")
                }

                if (currentItem.hasLocalCopy && currentItem.hasCloudCopy) {
                    OutlinedButton(
                        onClick = {
                            showInfoSheet = false
                            vm.deleteDeviceCopy(currentItem.indexId)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Delete device copy (keep in cloud)")
                    }
                }
            }
        }
    }

    // ── Add to Album Sheet ──────────────────────────────────────────────────
    if (showAlbumSheet && currentItem != null) {
        ModalBottomSheet(
            onDismissRequest = { showAlbumSheet = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 28.dp),
            ) {
                Text(
                    text = "Add to album",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(8.dp),
                )
                if (albums.isEmpty()) {
                    Text(
                        text = "No albums yet. Create one in Collections.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(8.dp),
                    )
                } else {
                    albums.forEach { album ->
                        ListItem(
                            headlineContent = { Text(album.title) },
                            leadingContent = { Icon(Icons.Filled.PhotoLibrary, contentDescription = null) },
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    vm.addItemToAlbum(album.albumId, currentItem.indexId)
                                    showAlbumSheet = false
                                },
                        )
                    }
                }
            }
        }
    }

    // ── Google Photos Delete Options Dialog ─────────────────────────────────
    if (showDeleteDialog && currentItem != null) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text("Delete photo or video?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = when {
                            currentItem.hasLocalCopy && currentItem.hasCloudCopy ->
                                "Choose whether to move to Trash, remove only the device copy, or delete from Telegram cloud."
                            currentItem.hasCloudCopy ->
                                "This item is stored in your Telegram Vault."
                            else ->
                                "This item exists only on your device."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )

                    TextButton(
                        onClick = {
                            showDeleteDialog = false
                            vm.moveToTrash(currentItem.indexId)
                            onBack()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Move to Trash")
                    }

                    if (currentItem.hasLocalCopy && currentItem.hasCloudCopy) {
                        TextButton(
                            onClick = {
                                showDeleteDialog = false
                                vm.deleteDeviceCopy(currentItem.indexId)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Delete from device only (keep cloud copy)")
                        }
                    }

                    if (currentItem.hasCloudCopy) {
                        TextButton(
                            onClick = {
                                showDeleteDialog = false
                                vm.deleteCloudCopy(currentItem.indexId)
                                if (!currentItem.hasLocalCopy) onBack()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Delete from Telegram cloud", color = MaterialTheme.colorScheme.error)
                        }
                    }

                    TextButton(
                        onClick = {
                            showDeleteDialog = false
                            vm.deleteEverywhere(currentItem.indexId)
                            onBack()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Delete permanently everywhere", color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun DetailActionButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val alpha = if (enabled) 1f else 0.42f
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = Color.White.copy(alpha = alpha),
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = alpha),
        )
    }
}

@Composable
private fun DetailMetaRow(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun ImagePage(
    item: VaultGalleryItem,
    fileState: ViewerFileState,
    onRetry: () -> Unit,
    sharedTransitionScope: SharedTransitionScope?,
    animatedVisibilityScope: AnimatedVisibilityScope?,
    onZoomChanged: (Boolean) -> Unit,
    onTap: () -> Unit,
) {
    var scale by remember(item.indexId) { mutableFloatStateOf(1f) }
    var offset by remember(item.indexId) { mutableStateOf(Offset.Zero) }

    LaunchedEffect(scale) {
        onZoomChanged(scale > 1.05f)
    }

    val imageSource = remember(item.indexId, fileState, item.thumbnailPath, item.localUri, item.devicePath) {
        when {
            fileState is ViewerFileState.Ready -> {
                val p = fileState.localPath
                if (p.startsWith("content://")) Uri.parse(p) else File(p)
            }
            item.localUri.startsWith("content://") -> Uri.parse(item.localUri)
            item.localUri.startsWith("file://") -> File(item.localUri.removePrefix("file://"))
            !item.devicePath.isNullOrBlank() -> File(item.devicePath)
            !item.thumbnailPath.isNullOrBlank() -> File(item.thumbnailPath)
            else -> null
        }
    }

    var imageState by remember(item.indexId, imageSource) {
        mutableStateOf<AsyncImagePainter.State>(AsyncImagePainter.State.Empty)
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
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(item.indexId) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = {
                        if (scale > 1.5f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.5f
                        }
                    },
                )
            }
            .pointerInput(item.indexId) {
                detectTransformGestures { _, pan, zoom, _ ->
                    if (zoom != 1f || scale > 1.05f) {
                        val newScale = (scale * zoom).coerceIn(MIN_ZOOM, MAX_ZOOM)
                        scale = newScale
                        offset = if (newScale > 1.05f) {
                            Offset(offset.x + pan.x, offset.y + pan.y)
                        } else {
                            Offset.Zero
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (imageSource != null) {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current)
                    .data(imageSource)
                    .crossfade(true)
                    .build(),
                contentDescription = item.displayName,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    }
                    .then(sharedModifier),
                onState = { imageState = it },
            )
        }

        val showError = (fileState is ViewerFileState.Error && (imageSource == null || imageState is AsyncImagePainter.State.Error)) ||
            (imageState is AsyncImagePainter.State.Error && fileState is ViewerFileState.Ready) ||
            (!item.hasCloudCopy && imageSource == null)

        if (showError) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.ImageNotSupported,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.6f),
                    modifier = Modifier.size(56.dp),
                )
                Text(
                    text = (fileState as? ViewerFileState.Error)?.message ?: "Couldn't load photo",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.7f),
                )
                if (item.hasCloudCopy) {
                    Button(onClick = onRetry) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Retry")
                    }
                }
            }
        } else if (imageSource == null && (fileState is ViewerFileState.Loading || (item.hasCloudCopy && fileState is ViewerFileState.Idle))) {
            CircularProgressIndicator(color = Color.White)
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun VideoPlayerView(
    videoUri: Uri,
    isCurrentPage: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val exoPlayer = remember(videoUri) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(Media3MediaItem.fromUri(videoUri))
            prepare()
            playWhenReady = isCurrentPage
        }
    }

    LaunchedEffect(isCurrentPage) {
        if (!isCurrentPage && exoPlayer.isPlaying) {
            exoPlayer.pause()
        }
    }

    DisposableEffect(lifecycleOwner, exoPlayer) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                exoPlayer.pause()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            exoPlayer.release()
        }
    }

    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                player = exoPlayer
                useController = true
            }
        },
        modifier = modifier,
    )
}

@Composable
private fun VideoPage(
    item: VaultGalleryItem,
    isCurrentPage: Boolean,
    fileState: ViewerFileState,
    onFetchRequested: () -> Unit,
    onTap: () -> Unit,
) {
    var isPlayingInApp by remember(item.indexId) { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(isCurrentPage) {
        if (!isCurrentPage) {
            isPlayingInApp = false
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                isPlayingInApp = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val localVideoUri = remember(item.localUri, item.devicePath) {
        when {
            !item.devicePath.isNullOrBlank() && File(item.devicePath).exists() ->
                Uri.fromFile(File(item.devicePath))
            item.localUri.startsWith("content://") -> Uri.parse(item.localUri)
            item.localUri.startsWith("file://") -> {
                val f = File(item.localUri.removePrefix("file://"))
                if (f.exists() && f.length() > 0) Uri.fromFile(f) else null
            }
            else -> null
        }
    }

    val readyVideoUri = remember(fileState) {
        if (fileState is ViewerFileState.Ready) {
            val p = fileState.localPath
            if (p.startsWith("content://")) Uri.parse(p)
            else {
                val f = File(p)
                if (f.exists() && f.length() > 0) Uri.fromFile(f) else null
            }
        } else null
    }

    val playUri = readyVideoUri ?: localVideoUri

    // Auto-start video once cloud download completes after user pressed play
    LaunchedEffect(readyVideoUri) {
        if (readyVideoUri != null && isCurrentPage) {
            isPlayingInApp = true
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable { onTap() },
        contentAlignment = Alignment.Center,
    ) {
        if (isPlayingInApp && playUri != null) {
            VideoPlayerView(
                videoUri = playUri,
                isCurrentPage = isCurrentPage,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            val thumbnailSource = remember(item.thumbnailPath, item.localUri, item.devicePath) {
                when {
                    !item.thumbnailPath.isNullOrBlank() && File(item.thumbnailPath).exists() -> File(item.thumbnailPath)
                    !item.devicePath.isNullOrBlank() && File(item.devicePath).exists() -> File(item.devicePath)
                    item.localUri.startsWith("content://") -> Uri.parse(item.localUri)
                    item.localUri.startsWith("file://") -> File(item.localUri.removePrefix("file://"))
                    else -> null
                }
            }

            if (thumbnailSource != null) {
                AsyncImage(
                    model = ImageRequest.Builder(LocalContext.current)
                        .data(thumbnailSource)
                        .crossfade(true)
                        .build(),
                    contentDescription = item.displayName,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = 0.72f },
                )
            }

            when {
                fileState is ViewerFileState.Loading -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(
                            progress = { fileState.progress.coerceAtLeast(0.05f) },
                            color = Color.White,
                            modifier = Modifier.size(56.dp),
                        )
                        val pct = (fileState.progress * 100).toInt()
                        Text(
                            text = if (pct > 0) "Downloading video… $pct%" else "Downloading video…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White,
                        )
                    }
                }
                playUri != null -> {
                    Surface(
                        shape = CircleShape,
                        color = Color.Black.copy(alpha = 0.55f),
                        modifier = Modifier.size(72.dp),
                    ) {
                        IconButton(onClick = { isPlayingInApp = true }) {
                            Icon(
                                imageVector = Icons.Filled.PlayArrow,
                                contentDescription = "Play video",
                                tint = Color.White,
                                modifier = Modifier.size(44.dp),
                            )
                        }
                    }
                }
                fileState is ViewerFileState.Error -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ImageNotSupported,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.6f),
                            modifier = Modifier.size(56.dp),
                        )
                        Text(
                            text = fileState.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.75f),
                        )
                        Button(onClick = onFetchRequested) {
                            Text("Retry Download")
                        }
                    }
                }
                else -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = Color.Black.copy(alpha = 0.55f),
                            modifier = Modifier.size(72.dp),
                        ) {
                            IconButton(onClick = onFetchRequested) {
                                Icon(
                                    imageVector = Icons.Filled.PlayArrow,
                                    contentDescription = "Download & Play Video",
                                    tint = Color.White,
                                    modifier = Modifier.size(44.dp),
                                )
                            }
                        }
                        Text(
                            text = "Tap to download & play (${item.sizeBytes.formatFileSize()})",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White.copy(alpha = 0.85f),
                        )
                    }
                }
            }
        }
    }
}
