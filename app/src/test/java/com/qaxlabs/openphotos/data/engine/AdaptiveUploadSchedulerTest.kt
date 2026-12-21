package com.qaxlabs.openphotos.data.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for Telegram anti-spam / rate-limit detection and wait parsing.
 */
class AdaptiveUploadSchedulerTest {

    @Test
    fun parseWaitSeconds_extracts45SecondsFromFloodWaitMessage() {
        assertEquals(45L, AdaptiveUploadScheduler.extractFloodWaitSeconds("TDLib error 429: FLOOD_WAIT_45"))
    }

    @Test
    fun parseWaitSeconds_extractsSecondsFromSlowmodeAnd420() {
        assertEquals(120L, AdaptiveUploadScheduler.extractFloodWaitSeconds("FLOOD_WAIT_120"))
        assertEquals(30L, AdaptiveUploadScheduler.extractFloodWaitSeconds("SLOWMODE_WAIT_30"))
    }

    @Test
    fun parseWaitSeconds_fallbackDefaultWhenMissing() {
        assertEquals(60L, AdaptiveUploadScheduler.extractFloodWaitSeconds("TDLib error 429: FLOOD_WAIT"))
    }

    @Test
    fun isFloodWaitError_recognizes420And429AndFloodWaitMessages() {
        assertTrue(AdaptiveUploadScheduler.isFloodWaitError(420, "FLOOD_WAIT_30"))
        assertTrue(AdaptiveUploadScheduler.isFloodWaitError(429, "Too Many Requests: retry after 18"))
        assertTrue(AdaptiveUploadScheduler.isFloodWaitError(400, "SLOWMODE_WAIT_15"))
        assertFalse(AdaptiveUploadScheduler.isFloodWaitError(400, "FILE_PART_MISSING"))
    }

    @Test
    fun isAccountRestrictionError_recognizesAuthAndPeerFlood() {
        assertTrue(AdaptiveUploadScheduler.isAccountRestrictionError(401, "Unauthorized"))
        assertTrue(AdaptiveUploadScheduler.isAccountRestrictionError(403, "Forbidden"))
        assertTrue(AdaptiveUploadScheduler.isAccountRestrictionError(400, "PEER_FLOOD"))
        assertFalse(AdaptiveUploadScheduler.isAccountRestrictionError(420, "FLOOD_WAIT_20"))
    }
}
