package com.qaxlabs.openphotos.ui.gallery

import com.qaxlabs.openphotos.data.BackupStatus
import com.qaxlabs.openphotos.ui.util.formatDuration
import com.qaxlabs.openphotos.ui.util.formatFileSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class GalleryFilterTest {

    @Test
    fun galleryFilterEntries_containAllOptions() {
        val entries = GalleryFilter.entries.map { it.name }
        assertTrue(entries.contains("ALL"))
        assertTrue(entries.contains("PHOTOS"))
        assertTrue(entries.contains("VIDEOS"))
        assertTrue(entries.contains("LOCAL_ONLY"))
        assertTrue(entries.contains("CLOUD_ONLY"))
        assertTrue(entries.contains("BACKED_UP"))
        assertTrue(entries.contains("PENDING_BACKUP"))
        assertEquals(7, entries.size)
    }

    @Test
    fun normalizeEpochMillis_convertsSecondsToMilliseconds() {
        val seconds = 1_700_000_000L
        assertEquals(1_700_000_000_000L, normalizeEpochMillis(seconds))
        assertEquals(1_700_000_000_000L, normalizeEpochMillis(1_700_000_000_000L))
        assertEquals(0L, normalizeEpochMillis(0L))
    }

    @Test
    fun vaultGalleryItem_remoteOnlyDoesNotClaimLocalCopy() {
        val remoteItem = VaultGalleryItem(
            indexId = "tg_123",
            localUri = "",
            displayName = "cloud_photo.jpg",
            sizeBytes = 1024L,
            mimeType = "image/jpeg",
            isUploading = false,
            isBackedUp = true,
            backupStatus = BackupStatus.REMOTE_ONLY,
            telegramChatId = -1001L,
            telegramMessageId = 55L,
        )
        assertFalse(remoteItem.hasLocalCopy)
        assertTrue(remoteItem.hasCloudCopy)
    }

    @Test
    fun vaultGalleryItem_backedUpHasBothLocalAndCloud() {
        val backedItem = VaultGalleryItem(
            indexId = "local_42",
            localUri = "content://media/external/images/media/42",
            displayName = "camera.jpg",
            sizeBytes = 2048L,
            mimeType = "image/jpeg",
            isUploading = false,
            isBackedUp = true,
            backupStatus = BackupStatus.BACKED_UP,
            telegramChatId = -1001L,
            telegramMessageId = 77L,
        )
        assertTrue(backedItem.hasLocalCopy)
        assertTrue(backedItem.hasCloudCopy)
    }

    @Test
    fun groupItemsByDate_sortsDescendingAndFormatsHeaders() {
        val todayMillis = LocalDate.now(ZoneId.systemDefault())
            .atStartOfDay(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli() + 3600_000L
        val yesterdayMillis = todayMillis - 86_400_000L

        val items = listOf(
            VaultGalleryItem(
                indexId = "old",
                localUri = "",
                displayName = "old.jpg",
                sizeBytes = 100L,
                mimeType = "image/jpeg",
                isUploading = false,
                isBackedUp = true,
                backupStatus = BackupStatus.REMOTE_ONLY,
                takenAt = yesterdayMillis,
            ),
            VaultGalleryItem(
                indexId = "new",
                localUri = "",
                displayName = "new.jpg",
                sizeBytes = 100L,
                mimeType = "image/jpeg",
                isUploading = false,
                isBackedUp = true,
                backupStatus = BackupStatus.REMOTE_ONLY,
                takenAt = todayMillis,
            ),
        )

        val groups = groupItemsByDate(items)
        assertEquals(2, groups.size)
        assertEquals("Today", groups[0].headerTitle)
        assertEquals("Yesterday", groups[1].headerTitle)
        assertEquals("new", groups[0].items[0].indexId)
    }

    @Test
    fun formatUtils_formatsSizesAndDurations() {
        assertEquals("512 B", 512L.formatFileSize())
        assertEquals("1 KB", 1_024L.formatFileSize())
        assertEquals("2.0 MB", (2L * 1_048_576L).formatFileSize())
        assertEquals("0:14", 14_000L.formatDuration())
        assertEquals("1:05:03", 3_903_000L.formatDuration())
        assertEquals("", 0L.formatDuration())
    }
}
