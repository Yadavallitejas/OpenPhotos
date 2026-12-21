package com.qaxlabs.openphotos.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.Photo
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

enum class NavDestination {
    PHOTOS, COLLECTIONS, SEARCH, BACKUP
}

/**
 * Google Photos-style Material 3 bottom NavigationBar with 4 tabs:
 * Photos, Collections, Search, Backup.
 */
@Composable
fun BottomNavCapsule(
    currentDestination: NavDestination,
    onNavigate: (NavDestination) -> Unit,
    modifier: Modifier = Modifier,
) {
    NavigationBar(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 0.dp,
    ) {
        val itemColors = NavigationBarItemDefaults.colors(
            selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
            selectedTextColor = MaterialTheme.colorScheme.onSurface,
            indicatorColor = MaterialTheme.colorScheme.primaryContainer,
            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        NavigationBarItem(
            selected = currentDestination == NavDestination.PHOTOS,
            onClick = { onNavigate(NavDestination.PHOTOS) },
            icon = {
                Icon(
                    imageVector = if (currentDestination == NavDestination.PHOTOS) Icons.Filled.Photo else Icons.Outlined.Photo,
                    contentDescription = "Photos",
                )
            },
            label = {
                Text(
                    text = "Photos",
                    fontWeight = if (currentDestination == NavDestination.PHOTOS) FontWeight.SemiBold else FontWeight.Normal,
                )
            },
            colors = itemColors,
        )

        NavigationBarItem(
            selected = currentDestination == NavDestination.COLLECTIONS,
            onClick = { onNavigate(NavDestination.COLLECTIONS) },
            icon = {
                Icon(
                    imageVector = if (currentDestination == NavDestination.COLLECTIONS) Icons.Filled.CollectionsBookmark else Icons.Outlined.CollectionsBookmark,
                    contentDescription = "Collections",
                )
            },
            label = {
                Text(
                    text = "Collections",
                    fontWeight = if (currentDestination == NavDestination.COLLECTIONS) FontWeight.SemiBold else FontWeight.Normal,
                )
            },
            colors = itemColors,
        )

        NavigationBarItem(
            selected = currentDestination == NavDestination.SEARCH,
            onClick = { onNavigate(NavDestination.SEARCH) },
            icon = {
                Icon(
                    imageVector = if (currentDestination == NavDestination.SEARCH) Icons.Filled.Search else Icons.Outlined.Search,
                    contentDescription = "Search",
                )
            },
            label = {
                Text(
                    text = "Search",
                    fontWeight = if (currentDestination == NavDestination.SEARCH) FontWeight.SemiBold else FontWeight.Normal,
                )
            },
            colors = itemColors,
        )

        NavigationBarItem(
            selected = currentDestination == NavDestination.BACKUP,
            onClick = { onNavigate(NavDestination.BACKUP) },
            icon = {
                Icon(
                    imageVector = if (currentDestination == NavDestination.BACKUP) Icons.Filled.CloudDone else Icons.Outlined.CloudQueue,
                    contentDescription = "Backup",
                )
            },
            label = {
                Text(
                    text = "Backup",
                    fontWeight = if (currentDestination == NavDestination.BACKUP) FontWeight.SemiBold else FontWeight.Normal,
                )
            },
            colors = itemColors,
        )
    }
}
