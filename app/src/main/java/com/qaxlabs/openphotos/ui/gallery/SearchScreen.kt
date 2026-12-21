package com.qaxlabs.openphotos.ui.gallery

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
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Screenshot
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.qaxlabs.openphotos.data.BackupStatus
import com.qaxlabs.openphotos.ui.components.BottomNavCapsule
import com.qaxlabs.openphotos.ui.components.NavDestination
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private enum class SearchPreset(val label: String, val icon: ImageVector) {
    VIDEOS("Videos", Icons.Filled.Videocam),
    PHOTOS("Photos", Icons.Filled.Photo),
    FAVORITES("Favorites", Icons.Filled.Favorite),
    SCREENSHOTS("Screenshots", Icons.Filled.Screenshot),
    CLOUD_ONLY("Cloud Only", Icons.Filled.Cloud),
    NOT_BACKED_UP("Not Backed Up", Icons.Filled.CloudOff),
    LARGE_FILES("Large Files (>25 MB)", Icons.Filled.Storage),
}

private val monthFormatter = DateTimeFormatter.ofPattern("MMMM yyyy")

/**
 * Non-AI Google Photos-style Search tab:
 * Search by filename, file type, month/year, or quick metadata categories.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalSharedTransitionApi::class)
@Composable
fun SearchScreen(
    onNavigateDestination: (NavDestination) -> Unit,
    onItemClick: (String) -> Unit,
    vm: GalleryViewModel = hiltViewModel(),
) {
    val allItems by vm.combinedItems.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    var activePreset by remember { mutableStateOf<SearchPreset?>(null) }
    var activeMonth by remember { mutableStateOf<YearMonth?>(null) }

    val availableMonths = remember(allItems) {
        allItems.mapNotNull { item ->
            val millis = normalizeEpochMillis(item.takenAt)
            if (millis > 0L) {
                YearMonth.from(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))
            } else null
        }.distinct().sortedDescending()
    }

    val results = remember(allItems, query, activePreset, activeMonth) {
        val hasCriteria = query.isNotBlank() || activePreset != null || activeMonth != null
        if (!hasCriteria) return@remember emptyList()

        allItems.filter { item ->
            val millis = normalizeEpochMillis(item.takenAt)
            val itemMonth = if (millis > 0L) {
                YearMonth.from(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))
            } else null
            val monthStr = itemMonth?.format(monthFormatter) ?: ""

            val matchesQuery = query.isBlank() ||
                item.displayName.contains(query, ignoreCase = true) ||
                item.mimeType.contains(query, ignoreCase = true) ||
                monthStr.contains(query, ignoreCase = true) ||
                (item.devicePath?.contains(query, ignoreCase = true) == true)

            val matchesPreset = when (activePreset) {
                null -> true
                SearchPreset.VIDEOS -> item.isVideo
                SearchPreset.PHOTOS -> !item.isVideo
                SearchPreset.FAVORITES -> item.favorite
                SearchPreset.SCREENSHOTS -> item.displayName.contains("screenshot", ignoreCase = true) ||
                    (item.devicePath?.contains("Screenshots", ignoreCase = true) == true)
                SearchPreset.CLOUD_ONLY -> item.backupStatus == BackupStatus.REMOTE_ONLY
                SearchPreset.NOT_BACKED_UP -> !item.hasCloudCopy
                SearchPreset.LARGE_FILES -> item.sizeBytes >= 25L * 1024L * 1024L
            }

            val matchesMonth = activeMonth == null || itemMonth == activeMonth
            matchesQuery && matchesPreset && matchesMonth
        }
    }

    val isShowingResults = query.isNotBlank() || activePreset != null || activeMonth != null

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            BottomNavCapsule(
                currentDestination = NavDestination.SEARCH,
                onNavigate = onNavigateDestination,
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(MaterialTheme.colorScheme.background),
        ) {
            // Pill Search Field
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search filename, type, or month…") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (isShowingResults) {
                        IconButton(onClick = {
                            query = ""
                            activePreset = null
                            activeMonth = null
                        }) {
                            Icon(Icons.Filled.Clear, contentDescription = "Clear")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(28.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            )

            if (activePreset != null || activeMonth != null) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    activePreset?.let { preset ->
                        InputChip(
                            selected = true,
                            onClick = { activePreset = null },
                            label = { Text(preset.label) },
                            trailingIcon = { Icon(Icons.Filled.Clear, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        )
                    }
                    activeMonth?.let { month ->
                        InputChip(
                            selected = true,
                            onClick = { activeMonth = null },
                            label = { Text(month.format(monthFormatter)) },
                            trailingIcon = { Icon(Icons.Filled.Clear, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        )
                    }
                }
            }

            if (isShowingResults) {
                if (results.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "No matching photos or videos",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    Text(
                        text = "${results.size} result${if (results.size == 1) "" else "s"}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(4),
                        contentPadding = PaddingValues(2.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(results, key = { it.indexId }) { item ->
                            GalleryItemCell(
                                item = item,
                                onClick = { onItemClick(item.indexId) },
                                onRequestThumbnail = { vm.requestThumbnail(item) },
                            )
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    item {
                        Text(
                            text = "Categories",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    items(SearchPreset.entries) { preset ->
                        ListItem(
                            headlineContent = { Text(preset.label) },
                            leadingContent = {
                                Icon(
                                    imageVector = preset.icon,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            },
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainer)
                                .clickable { activePreset = preset },
                        )
                    }

                    if (availableMonths.isNotEmpty()) {
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    text = "Browse by month",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(availableMonths, key = { it.toString() }) { month ->
                                        AssistChip(
                                            onClick = { activeMonth = month },
                                            label = { Text(month.format(monthFormatter)) },
                                            leadingIcon = {
                                                Icon(Icons.Filled.Schedule, contentDescription = null, modifier = Modifier.size(16.dp))
                                            },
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
