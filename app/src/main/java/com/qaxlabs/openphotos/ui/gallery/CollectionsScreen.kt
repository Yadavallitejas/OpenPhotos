package com.qaxlabs.openphotos.ui.gallery

import android.net.Uri
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhotoAlbum
import androidx.compose.material.icons.filled.RestoreFromTrash
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.*
import com.qaxlabs.openphotos.data.SyncState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.qaxlabs.openphotos.data.BackupStatus
import com.qaxlabs.openphotos.ui.components.BottomNavCapsule
import com.qaxlabs.openphotos.ui.components.NavDestination
import java.io.File

/**
 * Google Photos-style "Collections" tab:
 *  - Quick tiles: Favorites, Trash, Videos, Cloud Only
 *  - Photos on device (MediaStore folders)
 *  - User Albums (with cover thumbnails & counts)
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CollectionsScreen(
    onNavigateDestination: (NavDestination) -> Unit,
    onOpenAlbum: (albumId: String) -> Unit,
    onOpenDeviceFolder: (folderName: String) -> Unit,
    onOpenFavorites: () -> Unit,
    onOpenTrash: () -> Unit,
    onOpenVideos: () -> Unit,
    onOpenCloudOnly: () -> Unit,
    vm: GalleryViewModel = hiltViewModel(),
) {
    val allItems by vm.combinedItems.collectAsStateWithLifecycle()
    val favoriteItems by vm.favoriteItems.collectAsStateWithLifecycle()
    val trashedItems by vm.trashedItems.collectAsStateWithLifecycle()
    val albums by vm.allAlbums.collectAsStateWithLifecycle()
    val deviceFolders by vm.deviceFolders.collectAsStateWithLifecycle()
    val syncState by vm.syncState.collectAsStateWithLifecycle()
    val isRefreshing by vm.isRefreshing.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        vm.syncIfStale()
    }

    var showCreateDialog by remember { mutableStateOf(false) }
    var newAlbumTitle by remember { mutableStateOf("") }

    val videosCount = remember(allItems) { allItems.count { it.isVideo } }
    val cloudOnlyCount = remember(allItems) { allItems.count { it.backupStatus == BackupStatus.REMOTE_ONLY } }
    val itemById = remember(allItems) { allItems.associateBy { it.indexId } }

    if (showCreateDialog) {
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text("New album") },
            text = {
                OutlinedTextField(
                    value = newAlbumTitle,
                    onValueChange = { newAlbumTitle = it },
                    label = { Text("Album name") },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (newAlbumTitle.isNotBlank()) {
                            vm.createAlbum(newAlbumTitle)
                            newAlbumTitle = ""
                            showCreateDialog = false
                        }
                    },
                ) {
                    Text("Create")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Collections",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Medium,
                    )
                },
                actions = {
                    IconButton(
                        onClick = { vm.refreshLibrary() },
                        enabled = !isRefreshing && syncState !is SyncState.Syncing,
                    ) {
                        if (isRefreshing || syncState is SyncState.Syncing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Filled.Sync,
                                contentDescription = "Sync albums and cloud library",
                            )
                        }
                    }
                    TextButton(onClick = { showCreateDialog = true }) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("New album")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        bottomBar = {
            BottomNavCapsule(
                currentDestination = NavDestination.COLLECTIONS,
                onNavigate = onNavigateDestination,
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(MaterialTheme.colorScheme.background),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // ── Quick Collection Tiles (2x2) ────────────────────────────────
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        QuickCollectionTile(
                            icon = Icons.Filled.Favorite,
                            title = "Favorites",
                            subtitle = "${favoriteItems.size} items",
                            onClick = onOpenFavorites,
                            modifier = Modifier.weight(1f),
                        )
                        QuickCollectionTile(
                            icon = Icons.Filled.DeleteOutline,
                            title = "Trash",
                            subtitle = "${trashedItems.size} items",
                            onClick = onOpenTrash,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        QuickCollectionTile(
                            icon = Icons.Filled.Videocam,
                            title = "Videos",
                            subtitle = "$videosCount items",
                            onClick = onOpenVideos,
                            modifier = Modifier.weight(1f),
                        )
                        QuickCollectionTile(
                            icon = Icons.Filled.Cloud,
                            title = "Cloud Only",
                            subtitle = "$cloudOnlyCount items",
                            onClick = onOpenCloudOnly,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // ── Photos on device (Folders) ──────────────────────────────────
            if (deviceFolders.isNotEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "Photos on device",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(deviceFolders, key = { it.name }) { folder ->
                                DeviceFolderCard(
                                    folder = folder,
                                    onClick = { onOpenDeviceFolder(folder.name) },
                                )
                            }
                        }
                    }
                }
            }

            // ── Albums Header ───────────────────────────────────────────────
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Albums",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            if (albums.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showCreateDialog = true },
                    ) {
                        Row(
                            modifier = Modifier.padding(20.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.PhotoAlbum,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(32.dp),
                            )
                            Column {
                                Text(
                                    text = "Create your first album",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "Organize photos and sync album structure to Telegram.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            } else {
                val rows = albums.chunked(2)
                items(rows, key = { pair -> pair.joinToString("_") { it.albumId } }) { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        for (album in pair) {
                            val albumItems by vm.observeAlbumMedia(album.albumId).collectAsStateWithLifecycle(initialValue = emptyList())
                            val cover = album.coverMediaId?.let { itemById[it] } ?: albumItems.firstOrNull()
                            AlbumGridCard(
                                title = album.title,
                                count = albumItems.size,
                                coverItem = cover,
                                onClick = { onOpenAlbum(album.albumId) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (pair.size == 1) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickCollectionTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DeviceFolderCard(
    folder: DeviceFolder,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(126.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(126.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            CoverThumbnail(item = folder.coverItem, fallbackIcon = Icons.Filled.Folder)
        }
        Text(
            text = folder.name,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = "${folder.items.size} items",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun AlbumGridCard(
    title: String,
    count: Int,
    coverItem: VaultGalleryItem?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            CoverThumbnail(item = coverItem, fallbackIcon = Icons.Filled.PhotoAlbum)
        }
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = "$count item${if (count == 1) "" else "s"}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun CoverThumbnail(
    item: VaultGalleryItem?,
    fallbackIcon: ImageVector,
) {
    val model = remember(item?.thumbnailPath, item?.localUri, item?.devicePath) {
        when {
            item == null -> null
            !item.thumbnailPath.isNullOrBlank() && File(item.thumbnailPath).exists() -> File(item.thumbnailPath)
            !item.devicePath.isNullOrBlank() && File(item.devicePath).exists() -> File(item.devicePath)
            item.localUri.startsWith("content://") -> Uri.parse(item.localUri)
            item.localUri.startsWith("file://") -> File(item.localUri.removePrefix("file://"))
            else -> null
        }
    }

    if (model != null) {
        AsyncImage(
            model = ImageRequest.Builder(LocalContext.current)
                .data(model)
                .crossfade(true)
                .size(320)
                .build(),
            contentDescription = item?.displayName,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    } else {
        Icon(
            imageVector = fallbackIcon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(36.dp),
        )
    }
}

/**
 * Album detail grid with rename, delete album, and remove item options.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalSharedTransitionApi::class)
@Composable
fun AlbumDetailScreen(
    albumId: String,
    onBack: () -> Unit,
    onItemClick: (String) -> Unit,
    vm: GalleryViewModel = hiltViewModel(),
) {
    val albums by vm.allAlbums.collectAsStateWithLifecycle()
    val album = albums.firstOrNull { it.albumId == albumId }
    val albumItems by vm.observeAlbumMedia(albumId).collectAsStateWithLifecycle(initialValue = emptyList())

    var showMenu by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var renameText by remember(album?.title) { mutableStateOf(album?.title ?: "") }

    if (showRenameDialog && album != null) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("Rename album") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (renameText.isNotBlank()) {
                            vm.renameAlbum(albumId, renameText)
                            showRenameDialog = false
                        }
                    },
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) { Text("Cancel") }
            },
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(album?.title ?: "Album", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${albumItems.size} items",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    Box {
                        IconButton(onClick = { showMenu = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = "Album options")
                        }
                        DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("Rename album") },
                                leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                                onClick = {
                                    showMenu = false
                                    showRenameDialog = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Delete album", color = MaterialTheme.colorScheme.error) },
                                leadingIcon = { Icon(Icons.Filled.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                                onClick = {
                                    showMenu = false
                                    vm.deleteAlbum(albumId)
                                    onBack()
                                },
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        if (albumItems.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Long-press photos in the Photos tab to add them here.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(4),
                contentPadding = PaddingValues(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.fillMaxSize().padding(padding),
            ) {
                items(albumItems, key = { it.indexId }) { item ->
                    GalleryItemCell(
                        item = item,
                        onClick = { onItemClick(item.indexId) },
                        onRequestThumbnail = { vm.requestThumbnail(item) },
                    )
                }
            }
        }
    }
}

/**
 * Reusable sub-collection grid (Device Folder, Favorites, Videos, Cloud Only).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalSharedTransitionApi::class)
@Composable
fun SimpleCollectionGridScreen(
    title: String,
    items: List<VaultGalleryItem>,
    emptyMessage: String,
    onBack: () -> Unit,
    onItemClick: (String) -> Unit,
    onRequestThumbnail: (VaultGalleryItem) -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(title)
                        Text(
                            "${items.size} items",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        if (items.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = emptyMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(4),
                contentPadding = PaddingValues(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.fillMaxSize().padding(padding),
            ) {
                items(items, key = { it.indexId }) { item ->
                    GalleryItemCell(
                        item = item,
                        onClick = { onItemClick(item.indexId) },
                        onRequestThumbnail = { onRequestThumbnail(item) },
                    )
                }
            }
        }
    }
}

/**
 * Google Photos-style Trash screen with Restore and Permanent Delete actions.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalSharedTransitionApi::class)
@Composable
fun TrashScreen(
    onBack: () -> Unit,
    vm: GalleryViewModel = hiltViewModel(),
) {
    val trashedItems by vm.trashedItems.collectAsStateWithLifecycle()
    var selectedItem by remember { mutableStateOf<VaultGalleryItem?>(null) }

    if (selectedItem != null) {
        val item = selectedItem!!
        AlertDialog(
            onDismissRequest = { selectedItem = null },
            title = { Text(item.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = { Text("Restore this item back to your library or delete it permanently from both device and Telegram?") },
            confirmButton = {
                Button(
                    onClick = {
                        vm.restoreFromTrash(listOf(item.indexId))
                        selectedItem = null
                    },
                ) {
                    Icon(Icons.Filled.RestoreFromTrash, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Restore")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        vm.deleteEverywhere(item.indexId)
                        selectedItem = null
                    },
                ) {
                    Icon(Icons.Filled.DeleteForever, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Delete forever", color = MaterialTheme.colorScheme.error)
                }
            },
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Trash (${trashedItems.size})") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (trashedItems.isNotEmpty()) {
                        TextButton(onClick = { vm.restoreFromTrash(trashedItems.map { it.indexId }) }) {
                            Text("Restore all")
                        }
                    }
                },
            )
        },
    ) { padding ->
        if (trashedItems.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Trash is empty",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(4),
                contentPadding = PaddingValues(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.fillMaxSize().padding(padding),
            ) {
                items(trashedItems, key = { it.indexId }) { item ->
                    GalleryItemCell(
                        item = item,
                        onClick = { selectedItem = item },
                        onRequestThumbnail = { vm.requestThumbnail(item) },
                    )
                }
            }
        }
    }
}
