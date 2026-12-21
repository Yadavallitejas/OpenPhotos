package com.qaxlabs.openphotos.ui

import android.net.Uri
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.qaxlabs.openphotos.data.AuthState
import com.qaxlabs.openphotos.data.BackupStatus
import com.qaxlabs.openphotos.ui.auth.ApiCredentialsScreen
import com.qaxlabs.openphotos.ui.auth.AuthViewModel
import com.qaxlabs.openphotos.ui.auth.OtpScreen
import com.qaxlabs.openphotos.ui.auth.PasswordScreen
import com.qaxlabs.openphotos.ui.auth.PhoneScreen
import com.qaxlabs.openphotos.ui.auth.SplashScreen
import com.qaxlabs.openphotos.ui.components.NavDestination
import com.qaxlabs.openphotos.ui.gallery.AlbumDetailScreen
import com.qaxlabs.openphotos.ui.gallery.CollectionsScreen
import com.qaxlabs.openphotos.ui.gallery.GalleryDetailScreen
import com.qaxlabs.openphotos.ui.gallery.GalleryScreen
import com.qaxlabs.openphotos.ui.gallery.GalleryViewModel
import com.qaxlabs.openphotos.ui.gallery.SearchScreen
import com.qaxlabs.openphotos.ui.gallery.SimpleCollectionGridScreen
import com.qaxlabs.openphotos.ui.gallery.TrashScreen
import com.qaxlabs.openphotos.ui.media.MediaScreen
import com.qaxlabs.openphotos.ui.media.MediaViewModel
import com.qaxlabs.openphotos.ui.settings.SettingsScreen
import com.qaxlabs.openphotos.ui.settings.StorageDashboardScreen
import com.qaxlabs.openphotos.ui.upload.UploadScreen
import com.qaxlabs.openphotos.ui.upload.UploadViewModel

private object Routes {
    const val SPLASH = "splash"
    const val CREDENTIALS = "api_credentials"
    const val PHONE = "phone"
    const val OTP = "otp"
    const val PASSWORD = "password"

    const val PHOTOS = "photos"
    const val COLLECTIONS = "collections"
    const val SEARCH = "search"
    const val BACKUP_HUB = "backup_hub"

    const val MEDIA_PICKER = "media_picker"
    const val SETTINGS = "settings"
    const val UPLOAD_QUEUE = "upload_queue"
    const val FAVORITES = "favorites"
    const val TRASH = "trash"
    const val VIDEOS_COLLECTION = "videos_collection"
    const val CLOUD_ONLY_COLLECTION = "cloud_only_collection"

    const val GALLERY_DETAIL = "gallery_detail/{indexId}"
    const val ALBUM_DETAIL = "album_detail/{albumId}"
    const val DEVICE_FOLDER = "device_folder/{folderName}"

    fun galleryDetail(indexId: String) = "gallery_detail/${Uri.encode(indexId)}"
    fun albumDetail(albumId: String) = "album_detail/${Uri.encode(albumId)}"
    fun deviceFolder(folderName: String) = "device_folder/${Uri.encode(folderName)}"
}

/**
 * Root Navigation Graph styled after Google Photos:
 * Auth flow -> 4 main tabs (Photos, Collections, Search, Backup) + sub-destinations.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun AppNavGraph(
    navController: NavHostController = rememberNavController(),
) {
    val authVm: AuthViewModel = hiltViewModel()
    val authState by authVm.authState.collectAsStateWithLifecycle()

    LaunchedEffect(authState) {
        val currentRoute = navController.currentDestination?.route
        val dest = when (authState) {
            is AuthState.Initializing -> return@LaunchedEffect
            is AuthState.WaitingCredentials -> Routes.CREDENTIALS
            is AuthState.WaitingPhoneNumber -> Routes.PHONE
            is AuthState.WaitingCode -> Routes.OTP
            is AuthState.WaitingPassword -> Routes.PASSWORD
            is AuthState.Authenticated -> Routes.PHOTOS
            is AuthState.Error -> {
                if (currentRoute == null || currentRoute == Routes.SPLASH) Routes.CREDENTIALS else return@LaunchedEffect
            }
        }
        navController.navigate(dest) {
            popUpTo(0) { inclusive = true }
            launchSingleTop = true
        }
    }

    val navigateTab: (NavDestination) -> Unit = { dest ->
        val target = when (dest) {
            NavDestination.PHOTOS -> Routes.PHOTOS
            NavDestination.COLLECTIONS -> Routes.COLLECTIONS
            NavDestination.SEARCH -> Routes.SEARCH
            NavDestination.BACKUP -> Routes.BACKUP_HUB
        }
        navController.navigate(target) {
            popUpTo(Routes.PHOTOS) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    SharedTransitionLayout {
        NavHost(
            navController = navController,
            startDestination = Routes.SPLASH,
            enterTransition = { fadeIn(animationSpec = tween(180)) },
            exitTransition = { fadeOut(animationSpec = tween(140)) },
        ) {
            // ── Auth Flow ───────────────────────────────────────────────────
            composable(Routes.SPLASH) { SplashScreen() }
            composable(Routes.CREDENTIALS) { ApiCredentialsScreen(authVm) }
            composable(Routes.PHONE) { PhoneScreen(authVm) }
            composable(Routes.OTP) { OtpScreen(authVm) }
            composable(Routes.PASSWORD) { PasswordScreen(authVm) }

            // ── Photos Tab (Main Unified Timeline) ──────────────────────────
            composable(Routes.PHOTOS) {
                GalleryScreen(
                    onNavigateDestination = navigateTab,
                    onNavigateToSettings = { navController.navigate(Routes.SETTINGS) },
                    onNavigateToUploadQueue = { navController.navigate(Routes.UPLOAD_QUEUE) },
                    onItemClick = { indexId -> navController.navigate(Routes.galleryDetail(indexId)) },
                    sharedTransitionScope = this@SharedTransitionLayout,
                    animatedVisibilityScope = this@composable,
                )
            }

            // ── Collections Tab ─────────────────────────────────────────────
            composable(Routes.COLLECTIONS) {
                CollectionsScreen(
                    onNavigateDestination = navigateTab,
                    onOpenAlbum = { albumId -> navController.navigate(Routes.albumDetail(albumId)) },
                    onOpenDeviceFolder = { folder -> navController.navigate(Routes.deviceFolder(folder)) },
                    onOpenFavorites = { navController.navigate(Routes.FAVORITES) },
                    onOpenTrash = { navController.navigate(Routes.TRASH) },
                    onOpenVideos = { navController.navigate(Routes.VIDEOS_COLLECTION) },
                    onOpenCloudOnly = { navController.navigate(Routes.CLOUD_ONLY_COLLECTION) },
                )
            }

            // ── Search Tab (Metadata / Non-AI) ──────────────────────────────
            composable(Routes.SEARCH) {
                SearchScreen(
                    onNavigateDestination = navigateTab,
                    onItemClick = { indexId -> navController.navigate(Routes.galleryDetail(indexId)) },
                )
            }

            // ── Backup & Storage Tab ────────────────────────────────────────
            composable(Routes.BACKUP_HUB) {
                StorageDashboardScreen(
                    onNavigateDestination = navigateTab,
                    onOpenMediaPicker = { navController.navigate(Routes.MEDIA_PICKER) },
                    onOpenUploadQueue = { navController.navigate(Routes.UPLOAD_QUEUE) },
                    onOpenSettings = { navController.navigate(Routes.SETTINGS) },
                )
            }

            // ── Sub-Collections ─────────────────────────────────────────────
            composable(Routes.FAVORITES) {
                val vm: GalleryViewModel = hiltViewModel()
                val favorites by vm.favoriteItems.collectAsStateWithLifecycle()
                SimpleCollectionGridScreen(
                    title = "Favorites",
                    items = favorites,
                    emptyMessage = "Tap the heart icon on any photo or video to save it here.",
                    onBack = { navController.popBackStack() },
                    onItemClick = { id -> navController.navigate(Routes.galleryDetail(id)) },
                    onRequestThumbnail = { item -> vm.requestThumbnail(item) },
                )
            }

            composable(Routes.VIDEOS_COLLECTION) {
                val vm: GalleryViewModel = hiltViewModel()
                val allItems by vm.combinedItems.collectAsStateWithLifecycle()
                val videos = remember(allItems) { allItems.filter { it.isVideo } }
                SimpleCollectionGridScreen(
                    title = "Videos",
                    items = videos,
                    emptyMessage = "No videos found.",
                    onBack = { navController.popBackStack() },
                    onItemClick = { id -> navController.navigate(Routes.galleryDetail(id)) },
                    onRequestThumbnail = { item -> vm.requestThumbnail(item) },
                )
            }

            composable(Routes.CLOUD_ONLY_COLLECTION) {
                val vm: GalleryViewModel = hiltViewModel()
                val allItems by vm.combinedItems.collectAsStateWithLifecycle()
                val cloudOnly = remember(allItems) { allItems.filter { it.backupStatus == BackupStatus.REMOTE_ONLY } }
                SimpleCollectionGridScreen(
                    title = "Cloud Only",
                    items = cloudOnly,
                    emptyMessage = "No cloud-only items yet. Use Free up space to keep items in Telegram cloud only.",
                    onBack = { navController.popBackStack() },
                    onItemClick = { id -> navController.navigate(Routes.galleryDetail(id)) },
                    onRequestThumbnail = { item -> vm.requestThumbnail(item) },
                )
            }

            composable(Routes.TRASH) {
                TrashScreen(onBack = { navController.popBackStack() })
            }

            composable(
                route = Routes.ALBUM_DETAIL,
                arguments = listOf(navArgument("albumId") { type = NavType.StringType }),
            ) { backStackEntry ->
                val albumId = backStackEntry.arguments?.getString("albumId") ?: return@composable
                AlbumDetailScreen(
                    albumId = albumId,
                    onBack = { navController.popBackStack() },
                    onItemClick = { id -> navController.navigate(Routes.galleryDetail(id)) },
                )
            }

            composable(
                route = Routes.DEVICE_FOLDER,
                arguments = listOf(navArgument("folderName") { type = NavType.StringType }),
            ) { backStackEntry ->
                val folderName = backStackEntry.arguments?.getString("folderName") ?: return@composable
                val vm: GalleryViewModel = hiltViewModel()
                val folders by vm.deviceFolders.collectAsStateWithLifecycle()
                val folderItems = remember(folders, folderName) {
                    folders.firstOrNull { it.name == folderName }?.items ?: emptyList()
                }
                SimpleCollectionGridScreen(
                    title = folderName,
                    items = folderItems,
                    emptyMessage = "No items in this folder.",
                    onBack = { navController.popBackStack() },
                    onItemClick = { id -> navController.navigate(Routes.galleryDetail(id)) },
                    onRequestThumbnail = { item -> vm.requestThumbnail(item) },
                )
            }

            // ── Device Media Picker & Upload Queue ──────────────────────────
            composable(Routes.MEDIA_PICKER) {
                val mediaVm: MediaViewModel = hiltViewModel()
                val uploadVm: UploadViewModel = hiltViewModel()
                MediaScreen(
                    onBack = { navController.popBackStack() },
                    onNavigateToUpload = {
                        uploadVm.startUpload(mediaVm.selectedItems)
                        mediaVm.clearSelection()
                        navController.navigate(Routes.UPLOAD_QUEUE)
                    },
                    vm = mediaVm,
                    uploadVm = uploadVm,
                )
            }

            composable(Routes.UPLOAD_QUEUE) {
                UploadScreen(
                    onDone = { navController.popBackStack() },
                    onBack = { navController.popBackStack() },
                )
            }

            // ── Settings ────────────────────────────────────────────────────
            composable(Routes.SETTINGS) {
                SettingsScreen(
                    onBack = { navController.popBackStack() },
                    authVm = authVm,
                )
            }

            // ── Full-screen Detail Viewer ───────────────────────────────────
            composable(
                route = Routes.GALLERY_DETAIL,
                arguments = listOf(navArgument("indexId") { type = NavType.StringType }),
            ) { backStackEntry ->
                val indexId = backStackEntry.arguments?.getString("indexId") ?: return@composable
                GalleryDetailScreen(
                    initialIndexId = indexId,
                    onBack = { navController.popBackStack() },
                    sharedTransitionScope = this@SharedTransitionLayout,
                    animatedVisibilityScope = this@composable,
                )
            }
        }
    }
}
