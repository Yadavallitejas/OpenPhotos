package com.qaxlabs.openphotos.ui.gallery

import android.app.Activity
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import com.qaxlabs.openphotos.ui.components.OpenPhotosMark
import com.qaxlabs.openphotos.ui.components.OpenPhotosTopBarBrand
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.PermMedia
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.qaxlabs.openphotos.data.SyncState
import com.qaxlabs.openphotos.data.util.ScanProgress
import com.qaxlabs.openphotos.ui.components.BackupStatusCard
import com.qaxlabs.openphotos.ui.components.BottomNavCapsule
import com.qaxlabs.openphotos.ui.components.NavDestination
import kotlinx.coroutines.launch

/**
 * Main Google Photos-style unified timeline screen ("Photos" tab).
 */
@OptIn(ExperimentalSharedTransitionApi::class, ExperimentalMaterial3Api::class)
@Composable
fun GalleryScreen(
    onNavigateDestination: (NavDestination) -> Unit,
    onNavigateToSettings: () -> Unit = {},
    onNavigateToUploadQueue: () -> Unit = {},
    onItemClick: (indexId: String) -> Unit,
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    vm: GalleryViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val items by vm.filteredCombinedItems.collectAsStateWithLifecycle()
    val allItems by vm.combinedItems.collectAsStateWithLifecycle()
    val dateGroupList by vm.dateGroupList.collectAsStateWithLifecycle()
    val isInitialLoading by vm.isInitialLoading.collectAsStateWithLifecycle()
    val isRefreshing by vm.isRefreshing.collectAsStateWithLifecycle()
    val scanProgress by vm.scanProgress.collectAsStateWithLifecycle()
    val syncState by vm.syncState.collectAsStateWithLifecycle()
    val activeFilter by vm.activeFilter.collectAsStateWithLifecycle()
    val selectedIds by vm.selectedItemIds.collectAsStateWithLifecycle()
    val isMultiSelect by vm.isMultiSelectMode.collectAsStateWithLifecycle()
    val activeSession by vm.activeSession.collectAsStateWithLifecycle()
    val activeUploadProgress by vm.activeUploadProgress.collectAsStateWithLifecycle()
    val backupWaitingReason by vm.backupWaitingReason.collectAsStateWithLifecycle()
    val albums by vm.allAlbums.collectAsStateWithLifecycle()

    val gridState = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var showAccountSheet by remember { mutableStateOf(false) }
    var showAlbumPickerSheet by remember { mutableStateOf(false) }
    var showCreateAlbumDialog by remember { mutableStateOf(false) }
    var newAlbumName by remember { mutableStateOf("") }
    var showDatePickerMenu by remember { mutableStateOf(false) }

    var hasPermissions by remember { mutableStateOf(vm.hasMediaPermissions()) }
    var isDraggingDateThumb by remember { mutableStateOf(false) }
    var containerHeightPx by remember { mutableFloatStateOf(1f) }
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

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        val isGranted = vm.hasMediaPermissions()
        hasPermissions = isGranted
        if (isGranted) {
            vm.onPermissionsUpdated()
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val granted = vm.hasMediaPermissions()
                if (granted != hasPermissions || granted) {
                    hasPermissions = granted
                    if (granted) {
                        vm.onPermissionsUpdated()
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        if (!hasPermissions) {
            val permissionsToRequest = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
                    android.Manifest.permission.READ_MEDIA_IMAGES,
                    android.Manifest.permission.READ_MEDIA_VIDEO,
                    android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
                    android.Manifest.permission.POST_NOTIFICATIONS,
                )
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
                    android.Manifest.permission.READ_MEDIA_IMAGES,
                    android.Manifest.permission.READ_MEDIA_VIDEO,
                    android.Manifest.permission.POST_NOTIFICATIONS,
                )
                else -> arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            permissionLauncher.launch(permissionsToRequest)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.POST_NOTIFICATIONS,
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            permissionLauncher.launch(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS))
        }
    }

    val unbackedCount = remember(allItems) { allItems.count { !it.hasCloudCopy } }

    val totalGridCount = remember(dateGroupList) { dateGroupList.sumOf { 1 + it.items.size } }
    val scrollFraction by remember(dateGroupList) {
        derivedStateOf {
            if (totalGridCount > 1) {
                (gridState.firstVisibleItemIndex.toFloat() / (totalGridCount - 1)).coerceIn(0f, 1f)
            } else 0f
        }
    }
    val thumbYOffsetPx by remember(dateGroupList) {
        derivedStateOf {
            val maxOffset = (containerHeightPx - 100f).coerceAtLeast(0f)
            (scrollFraction * maxOffset).toInt()
        }
    }
    val activeScrollDateText by remember {
        derivedStateOf {
            if (dateGroupList.isEmpty()) return@derivedStateOf ""
            var count = 0
            for (group in dateGroupList) {
                count += 1 + group.items.size
                if (gridState.firstVisibleItemIndex < count) {
                    return@derivedStateOf group.headerTitle
                }
            }
            dateGroupList.lastOrNull()?.headerTitle ?: ""
        }
    }
    val dateHeaderIndices by remember(dateGroupList) {
        derivedStateOf {
            val map = LinkedHashMap<String, Int>()
            var count = 0
            for (group in dateGroupList) {
                map[group.headerTitle] = count
                count += 1 + group.items.size
            }
            map
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            if (isMultiSelect) {
                TopAppBar(
                    title = {
                        Text(
                            text = "${selectedIds.size} selected",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Medium,
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = { vm.clearSelection() }) {
                            Icon(Icons.Filled.Close, contentDescription = "Clear selection")
                        }
                    },
                    actions = {
                        IconButton(onClick = { vm.selectAll() }) {
                            Icon(Icons.Filled.SelectAll, contentDescription = "Select all")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                )
            } else {
                TopAppBar(
                    title = {
                        OpenPhotosTopBarBrand(
                            markSize = 26.dp,
                            wordmarkStyle = MaterialTheme.typography.titleLarge,
                        )
                    },
                    actions = {
                        IconButton(
                            onClick = { vm.refreshLibrary() },
                            enabled = !isRefreshing,
                        ) {
                            if (isRefreshing || syncState is SyncState.Syncing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Filled.Sync,
                                    contentDescription = "Sync with Telegram Vault",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        // Google Photos-style Backup/Account Status badge
                        IconButton(onClick = { showAccountSheet = true }) {
                            Box(contentAlignment = Alignment.Center) {
                                val isUploading = activeSession != null && activeSession?.status == "ACTIVE"
                                Surface(
                                    shape = CircleShape,
                                    color = when {
                                        isUploading -> MaterialTheme.colorScheme.primaryContainer
                                        unbackedCount == 0 && allItems.isNotEmpty() -> MaterialTheme.colorScheme.secondaryContainer
                                        else -> MaterialTheme.colorScheme.surfaceContainerHigh
                                    },
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = when {
                                                isUploading -> Icons.Filled.CloudSync
                                                unbackedCount == 0 && allItems.isNotEmpty() -> Icons.Filled.CloudDone
                                                else -> Icons.Filled.CloudOff
                                            },
                                            contentDescription = "Backup status",
                                            tint = when {
                                                isUploading -> MaterialTheme.colorScheme.onPrimaryContainer
                                                unbackedCount == 0 && allItems.isNotEmpty() -> MaterialTheme.colorScheme.onSecondaryContainer
                                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                    ),
                )
            }
        },
        bottomBar = {
            if (isMultiSelect) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    tonalElevation = 4.dp,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { vm.backupSelected() }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Filled.CloudUpload, contentDescription = "Back up", tint = MaterialTheme.colorScheme.primary)
                            Text("Back up", style = MaterialTheme.typography.labelSmall)
                        }
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { showAlbumPickerSheet = true }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Filled.LibraryAdd, contentDescription = "Add to album")
                            Text("Add to", style = MaterialTheme.typography.labelSmall)
                        }
                        if (selectedIds.size == 1) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        vm.shareItem(selectedIds.first())
                                        vm.clearSelection()
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Icon(Icons.Filled.Share, contentDescription = "Share")
                                Text("Share", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { vm.moveSelectedToTrash() }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Filled.DeleteOutline, contentDescription = "Move to trash", tint = MaterialTheme.colorScheme.error)
                            Text("Trash", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            } else {
                BottomNavCapsule(
                    currentDestination = NavDestination.PHOTOS,
                    onNavigate = onNavigateDestination,
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(MaterialTheme.colorScheme.background),
        ) {
            // ── Google Photos-style Filter Chips Bar ────────────────────────
            FilterChipRow(
                activeFilter = activeFilter,
                onSelectFilter = { filter ->
                    vm.setFilter(filter)
                    scope.launch { gridState.scrollToItem(0) }
                },
            )

            // ── Active Backup Progress Card (if uploading/paused) ───────────
            val session = activeSession
            if (session != null && session.status in listOf("ACTIVE", "PAUSED")) {
                BackupStatusCard(
                    session = session,
                    currentFileName = activeUploadProgress?.filename ?: backupWaitingReason,
                    currentBytesUploaded = activeUploadProgress?.bytesUploaded ?: 0L,
                    currentTotalBytes = activeUploadProgress?.totalBytes ?: 0L,
                    onPause = { vm.pauseBackup() },
                    onResume = { vm.resumeBackup() },
                    onOpenDetails = onNavigateToUploadQueue,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
            } else if (backupWaitingReason != null && unbackedCount > 0) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${backupWaitingReason} • $unbackedCount item(s) waiting",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { vm.backupAllPending() }) {
                            Text("Back up now")
                        }
                    }
                }
            }

            // ── Device scan / permission banner ─────────────────────────────
            if (!hasPermissions && allItems.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Allow photo access to view & back up device media",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = {
                                val perms = when {
                                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
                                        android.Manifest.permission.READ_MEDIA_IMAGES,
                                        android.Manifest.permission.READ_MEDIA_VIDEO,
                                        android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
                                    )
                                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
                                        android.Manifest.permission.READ_MEDIA_IMAGES,
                                        android.Manifest.permission.READ_MEDIA_VIDEO,
                                    )
                                    else -> arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                                }
                                permissionLauncher.launch(perms)
                            },
                        ) {
                            Text("Allow")
                        }
                    }
                }
            }

            AnimatedVisibility(visible = scanProgress is ScanProgress.Scanning) {
                val progress = scanProgress as? ScanProgress.Scanning
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = MaterialTheme.colorScheme.primary,
                )
                if (progress != null && progress.totalEstimate > 0) {
                    Text(
                        text = "Scanning device photos: ${progress.scannedCount} / ${progress.totalEstimate}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }

            // ── Main Content Grid with Pull-to-Refresh ──────────────────────
            PullToRefreshBox(
                isRefreshing = isRefreshing,
                onRefresh = { vm.refreshLibrary() },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                when {
                    !hasPermissions && allItems.isEmpty() -> {
                        PermissionRequestEmptyState(
                            onGrantClick = {
                                val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    arrayOf(
                                        android.Manifest.permission.READ_MEDIA_IMAGES,
                                        android.Manifest.permission.READ_MEDIA_VIDEO,
                                    )
                                } else {
                                    arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                                }
                                permissionLauncher.launch(perms)
                            }
                        )
                    }
                    isInitialLoading && items.isEmpty() -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    items.isEmpty() -> {
                        EmptyGalleryState(
                            activeFilter = activeFilter,
                            onResetFilter = { vm.setFilter(GalleryFilter.ALL) },
                            onSyncNow = { vm.refreshLibrary() },
                        )
                    }
                    else -> {
                        Box(modifier = Modifier.fillMaxSize()) {
                            LazyVerticalGrid(
                                state = gridState,
                                columns = GridCells.Fixed(4),
                                contentPadding = PaddingValues(bottom = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                dateGroupList.forEach { group ->
                                    item(
                                        key = "header_${group.headerTitle}_${group.dateKey}",
                                        span = { GridItemSpan(maxLineSpan) },
                                    ) {
                                        Text(
                                            text = group.headerTitle,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onBackground,
                                            modifier = Modifier.padding(start = 14.dp, top = 16.dp, bottom = 8.dp),
                                        )
                                    }

                                    items(
                                        items = group.items,
                                        key = { it.indexId },
                                    ) { item ->
                                        val isSelected = selectedIds.contains(item.indexId)
                                        GalleryItemCell(
                                            item = item,
                                            isSelected = isSelected,
                                            isMultiSelect = isMultiSelect,
                                            onClick = {
                                                if (isMultiSelect) {
                                                    vm.toggleItemSelection(item.indexId)
                                                } else {
                                                    onItemClick(item.indexId)
                                                }
                                            },
                                            onLongClick = {
                                                vm.toggleItemSelection(item.indexId)
                                            },
                                            onRequestThumbnail = {
                                                vm.requestThumbnail(item)
                                            },
                                            sharedTransitionScope = sharedTransitionScope,
                                            animatedVisibilityScope = animatedVisibilityScope,
                                        )
                                    }
                                }
                            }

                            // Right-edge fast-scroll scrubber
                            Box(
                                modifier = Modifier
                                    .align(Alignment.CenterEnd)
                                    .fillMaxHeight()
                                    .width(36.dp)
                                    .padding(vertical = 12.dp, horizontal = 6.dp)
                                    .onGloballyPositioned { coords ->
                                        containerHeightPx = coords.size.height.toFloat().coerceAtLeast(1f)
                                    }
                                    .pointerInput(dateGroupList) {
                                        detectVerticalDragGestures(
                                            onDragStart = { isDraggingDateThumb = true },
                                            onDragEnd = { isDraggingDateThumb = false },
                                            onDragCancel = { isDraggingDateThumb = false },
                                            onVerticalDrag = { change, _ ->
                                                change.consume()
                                                if (totalGridCount > 0) {
                                                    val currentY = change.position.y.coerceIn(0f, containerHeightPx)
                                                    val fraction = (currentY / containerHeightPx).coerceIn(0f, 1f)
                                                    val targetIndex = (fraction * (totalGridCount - 1)).toInt()
                                                    scope.launch { gridState.scrollToItem(targetIndex) }
                                                }
                                            }
                                        )
                                    }
                            )

                            androidx.compose.animation.AnimatedVisibility(
                                visible = (gridState.isScrollInProgress || isDraggingDateThumb || showDatePickerMenu) && activeScrollDateText.isNotBlank(),
                                enter = fadeIn() + scaleIn(),
                                exit = fadeOut() + scaleOut(),
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(end = 12.dp)
                                    .offset { IntOffset(0, thumbYOffsetPx) },
                            ) {
                                Box {
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        contentColor = MaterialTheme.colorScheme.onSurface,
                                        shape = RoundedCornerShape(20.dp),
                                        shadowElevation = 6.dp,
                                        modifier = Modifier.clickable { showDatePickerMenu = true },
                                    ) {
                                        Text(
                                            text = activeScrollDateText,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                        )
                                    }

                                    DropdownMenu(
                                        expanded = showDatePickerMenu,
                                        onDismissRequest = { showDatePickerMenu = false },
                                        modifier = Modifier.width(220.dp),
                                    ) {
                                        dateHeaderIndices.forEach { (headerTitle, targetIndex) ->
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        text = headerTitle,
                                                        fontWeight = if (headerTitle == activeScrollDateText) FontWeight.Bold else FontWeight.Normal,
                                                    )
                                                },
                                                onClick = {
                                                    showDatePickerMenu = false
                                                    scope.launch { gridState.animateScrollToItem(targetIndex) }
                                                },
                                                leadingIcon = {
                                                    if (headerTitle == activeScrollDateText) {
                                                        Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                                    }
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // ── Google Photos Account & Backup Status Sheet ─────────────────────────
    if (showAccountSheet) {
        ModalBottomSheet(
            onDismissRequest = { showAccountSheet = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OpenPhotosMark(size = 28.dp)
                    Column {
                        Text(
                            text = "OpenPhotos",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Telegram Cloud Vault",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val cloudCount = allItems.count { it.hasCloudCopy }
                        Text(
                            text = if (unbackedCount == 0 && allItems.isNotEmpty()) {
                                "Backup complete"
                            } else if (unbackedCount > 0) {
                                "$unbackedCount item(s) waiting for backup"
                            } else {
                                "Telegram Vault connected"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "$cloudCount backed up • ${allItems.size} total items",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (unbackedCount > 0) {
                            Button(
                                onClick = {
                                    vm.backupAllPending()
                                    showAccountSheet = false
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Filled.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Back up $unbackedCount item(s) now")
                            }
                        }
                    }
                }

                ListItem(
                    headlineContent = { Text("Sync Telegram cloud library") },
                    supportingContent = { Text("Pull latest cloud photos, albums & metadata") },
                    leadingContent = { Icon(Icons.Filled.Sync, contentDescription = null) },
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            vm.refreshLibrary()
                            showAccountSheet = false
                        },
                )

                ListItem(
                    headlineContent = { Text("Backup queue & storage") },
                    leadingContent = { Icon(Icons.Filled.CloudUpload, contentDescription = null) },
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            showAccountSheet = false
                            onNavigateToUploadQueue()
                        },
                )

                ListItem(
                    headlineContent = { Text("Photos settings") },
                    leadingContent = { Icon(Icons.Filled.Settings, contentDescription = null) },
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            showAccountSheet = false
                            onNavigateToSettings()
                        },
                )
            }
        }
    }

    // ── Add to Album Picker Sheet ───────────────────────────────────────────
    if (showAlbumPickerSheet) {
        ModalBottomSheet(
            onDismissRequest = { showAlbumPickerSheet = false },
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
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                )
                ListItem(
                    headlineContent = { Text("New album", fontWeight = FontWeight.Medium) },
                    leadingContent = {
                        Icon(Icons.Filled.CreateNewFolder, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    },
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            showAlbumPickerSheet = false
                            showCreateAlbumDialog = true
                        },
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                albums.forEach { album ->
                    ListItem(
                        headlineContent = { Text(album.title) },
                        leadingContent = { Icon(Icons.Filled.PhotoLibrary, contentDescription = null) },
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                vm.addSelectedToAlbum(album.albumId)
                                showAlbumPickerSheet = false
                            },
                    )
                }
            }
        }
    }

    if (showCreateAlbumDialog) {
        AlertDialog(
            onDismissRequest = { showCreateAlbumDialog = false },
            title = { Text("New album") },
            text = {
                OutlinedTextField(
                    value = newAlbumName,
                    onValueChange = { newAlbumName = it },
                    label = { Text("Album title") },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (newAlbumName.isNotBlank()) {
                            vm.createAlbum(newAlbumName)
                            newAlbumName = ""
                            showCreateAlbumDialog = false
                        }
                    },
                ) {
                    Text("Create")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateAlbumDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun FilterChipRow(
    activeFilter: GalleryFilter,
    onSelectFilter: (GalleryFilter) -> Unit,
) {
    val filters = remember {
        listOf(
            GalleryFilter.ALL to "All",
            GalleryFilter.PHOTOS to "Photos",
            GalleryFilter.VIDEOS to "Videos",
            GalleryFilter.BACKED_UP to "In Cloud",
            GalleryFilter.CLOUD_ONLY to "Cloud Only",
            GalleryFilter.LOCAL_ONLY to "Not Backed Up",
            GalleryFilter.PENDING_BACKUP to "Uploading",
        )
    }
    LazyRow(
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(filters, key = { it.first.name }) { (filter, label) ->
            FilterChip(
                selected = activeFilter == filter,
                onClick = { onSelectFilter(filter) },
                label = { Text(label) },
                leadingIcon = if (activeFilter == filter) {
                    {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                } else null,
            )
        }
    }
}

@Composable
private fun PermissionRequestEmptyState(onGrantClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.padding(24.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.PermMedia,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(44.dp),
                )
                Text(
                    text = "Allow access to device photos",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "OpenPhotos displays your device camera roll alongside your Telegram cloud vault.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = onGrantClick) {
                    Text("Allow access")
                }
            }
        }
    }
}

@Composable
private fun EmptyGalleryState(
    activeFilter: GalleryFilter,
    onResetFilter: () -> Unit,
    onSyncNow: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.PhotoLibrary,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(52.dp),
            )
            Text(
                text = if (activeFilter == GalleryFilter.ALL) "No photos or videos yet" else "No matching items",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = if (activeFilter == GalleryFilter.ALL) {
                    "Pull down to sync your Telegram Vault or take a photo."
                } else {
                    "Try switching back to All to view all local and cloud media."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (activeFilter != GalleryFilter.ALL) {
                    OutlinedButton(onClick = onResetFilter) {
                        Text("Show All")
                    }
                }
                Button(onClick = onSyncNow) {
                    Text("Sync Vault")
                }
            }
        }
    }
}
