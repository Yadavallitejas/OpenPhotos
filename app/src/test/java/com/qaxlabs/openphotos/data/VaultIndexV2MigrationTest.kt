package com.qaxlabs.openphotos.data

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * Unit tests for legacy VaultIndex V1 to VaultIndexV2 serialization and migration.
 */
class VaultIndexV2MigrationTest {

    @Test
    fun legacyIndexV1_upgradesToVaultIndexV2() {
        val entryV1 = VaultIndexEntry(
            id = "idx_v1_001",
            messageId = 12345L,
            filename = "photo.jpg",
            sizeBytes = 1048576L,
            checksum = "sha256:abc123def",
            takenAt = "2026-03-30T10:00:00Z",
            uploadedAt = "2026-03-30T10:05:00Z",
            mimeType = "image/jpeg",
            localUri = "content://media/101",
            chatId = -1009999L,
            thumbnailRemoteId = "thumb_v1",
        )

        val v1Index = VaultIndex(version = 1, files = listOf(entryV1))
        val v1Json = Json.encodeToString(v1Index)

        val parsedV1 = Json.decodeFromString<VaultIndex>(v1Json)
        assertEquals(1, parsedV1.version)
        assertEquals(1, parsedV1.files.size)

        // Upgrade to V2 entry
        val entryV2 = VaultIndexEntryV2(
            id = parsedV1.files[0].id,
            messageId = parsedV1.files[0].messageId,
            filename = parsedV1.files[0].filename,
            sizeBytes = parsedV1.files[0].sizeBytes,
            checksum = parsedV1.files[0].checksum,
            takenAt = parsedV1.files[0].takenAt,
            uploadedAt = parsedV1.files[0].uploadedAt,
            mimeType = parsedV1.files[0].mimeType,
            localUri = parsedV1.files[0].localUri,
            chatId = parsedV1.files[0].chatId,
            thumbnailRemoteId = parsedV1.files[0].thumbnailRemoteId,
            favorite = false,
            trashState = false,
        )

        val v2Snapshot = VaultIndexV2(
            version = 2,
            sequenceNumber = 1L,
            files = listOf(entryV2),
        )

        val v2Json = Json.encodeToString(v2Snapshot)
        val parsedV2 = Json.decodeFromString<VaultIndexV2>(v2Json)

        assertEquals(2, parsedV2.version)
        assertEquals(1L, parsedV2.sequenceNumber)
        assertEquals("idx_v1_001", parsedV2.files[0].id)
        assertNotNull(parsedV2.files[0].checksum)
    }

    @Test
    fun indexV2Entry_convertsToLegacyEntityWithResolvedId() {
        val entryV2 = VaultIndexEntryV2(
            id = "tg_100",
            messageId = 999L,
            filename = "sunset.jpg",
            sizeBytes = 3_500_000L,
            checksum = "sha256:abcdef",
            takenAt = "2026-12-10T18:30:00Z",
            uploadedAt = "2026-12-10T18:31:00Z",
            mimeType = "image/jpeg",
            localUri = "content://media/external/images/media/10",
            chatId = -100888L,
            thumbnailRemoteId = "thumb_999",
            favorite = true,
        )

        val entity = entryV2.toLegacyEntity(defaultChatId = -100111L, resolvedId = "local_10")
        assertEquals("local_10", entity.indexId)
        assertEquals(999L, entity.telegramMessageId)
        assertEquals(-100888L, entity.telegramChatId)
        assertEquals("sunset.jpg", entity.displayName)
    }

    @Test
    fun vaultIndexDelta_supportsAlbumsAndBackwardCompatibleDefaults() {
        val legacyJson = """
            {"version":2,"sequenceNumber":42,"timestamp":"2026-12-21T10:00:00Z"}
        """.trimIndent()
        val parsedLegacy = Json { ignoreUnknownKeys = true }.decodeFromString<VaultIndexDelta>(legacyJson)
        assertEquals(42L, parsedLegacy.sequenceNumber)
        assertEquals(0, parsedLegacy.albums.size)
        assertEquals(0, parsedLegacy.deletedAlbumIds.size)

        val deltaWithAlbums = VaultIndexDelta(
            sequenceNumber = 43L,
            albums = listOf(
                VaultIndexAlbumEntry(
                    id = "album_trip",
                    title = "Goa Trip",
                    createdAt = "2026-12-21T10:05:00Z",
                    coverIndexId = "local_10",
                )
            ),
            deletedAlbumIds = listOf("album_old"),
        )
        val encoded = Json.encodeToString(deltaWithAlbums)
        val decoded = Json.decodeFromString<VaultIndexDelta>(encoded)
        assertEquals(1, decoded.albums.size)
        assertEquals("Goa Trip", decoded.albums[0].title)
        assertEquals(listOf("album_old"), decoded.deletedAlbumIds)
    }
}
