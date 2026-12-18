package com.localvoice.ime

import com.localvoice.ime.data.AppConfig
import com.localvoice.ime.data.ClipboardEntry
import com.localvoice.ime.data.ClipboardHistoryRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardHistoryTest {

    @Test
    fun defaultAppConfig_disablesClipboardHistoryByDefault() {
        val cfg = AppConfig()
        assertTrue(cfg.disableClipboardHistory)
        assertFalse(cfg.isClipboardHistoryEnabled())
        assertTrue(cfg.enableSoundCues)
    }

    @Test
    fun normalizeClipboardText_trimsBlankAndCapsLength() {
        assertNull(ClipboardHistoryRepository.normalizeClipboardText(null))
        assertNull(ClipboardHistoryRepository.normalizeClipboardText("   \n\t "))
        assertEquals("hello", ClipboardHistoryRepository.normalizeClipboardText("  hello \n"))

        val oversized = "a".repeat(5000)
        val normalized = ClipboardHistoryRepository.normalizeClipboardText(oversized)
        assertEquals(ClipboardHistoryRepository.MAX_TEXT_LENGTH, normalized?.length)
    }

    @Test
    fun mergeEntry_deduplicatesAndKeepsPinnedFirst() {
        val now = 10_000_000L
        val initial = listOf(
            ClipboardEntry("1", "pinned-note", 100L, pinned = true),
            ClipboardEntry("2", "old-item", now - 2_000L, pinned = false),
            ClipboardEntry("3", "expired-item", now - ClipboardHistoryRepository.DEFAULT_TTL_MS - 1_000L, pinned = false)
        )
        val merged = ClipboardHistoryRepository.mergeEntry(initial, "old-item", now)
        assertEquals(2, merged.size)
        assertEquals("pinned-note", merged[0].text)
        assertEquals("old-item", merged[1].text)
        assertEquals(now, merged[1].timestampMs)
    }

    @Test
    fun pruneExpired_dropsOldNormalEntries_keepsPinnedAndFresh() {
        val now = 10_000_000L
        val entries = listOf(
            ClipboardEntry("1", "pinned-old", 1L, pinned = true),
            ClipboardEntry("2", "fresh", now - 60_000L, pinned = false),
            ClipboardEntry("3", "expired", now - ClipboardHistoryRepository.DEFAULT_TTL_MS - 5_000L, pinned = false)
        )
        val kept = ClipboardHistoryRepository.pruneExpired(entries, now)
        assertEquals(listOf("pinned-old", "fresh"), kept.map { it.text })
    }

    @Test
    fun isLikelySensitive_filtersOtpKeysAndMnemonics_allowsNormalText() {
        assertTrue(ClipboardHistoryRepository.isLikelySensitive("482910"))
        assertTrue(ClipboardHistoryRepository.isLikelySensitive("sk-proj-abc1234567890"))
        assertTrue(ClipboardHistoryRepository.isLikelySensitive("AIzaSyDummyKeyValue123456789"))
        assertTrue(ClipboardHistoryRepository.isLikelySensitive("xK9#mP2@qL8!vZ4\$rT7^wN5"))
        assertTrue(
            ClipboardHistoryRepository.isLikelySensitive(
                "witch collapse practice feed shame open despair creek road again ice least"
            )
        )

        assertFalse(ClipboardHistoryRepository.isLikelySensitive("今天下午三点咱们开个会确认方案"))
        assertFalse(ClipboardHistoryRepository.isLikelySensitive("https://github.com/k2-fsa/sherpa-onnx"))
        assertFalse(ClipboardHistoryRepository.isLikelySensitive("Meeting at 15:00 in room 402"))
    }
}
