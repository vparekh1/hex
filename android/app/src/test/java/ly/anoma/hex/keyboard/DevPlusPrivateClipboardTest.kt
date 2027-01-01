package ly.anoma.hex.keyboard

import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Test

class DevPlusPrivateClipboardTest {
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private val sample = " test 523184 https://example.org/\n"

    @Test fun privateTextRequiresOptInAndCannotBeRecoveredRetroactively() {
        fun rule(since: Long, sensitive: Boolean = false, own: Boolean = false, restricted: Boolean = false) =
            ClipboardRules.handling(100, since, sensitive, own, restricted)
        for (since in listOf(0L, 100L, 101L)) {
            assertEquals(ClipboardRules.Handling.Skip, rule(since, sensitive = true))
            assertEquals(ClipboardRules.Handling.Skip, rule(since, own = true))
            assertEquals(ClipboardRules.Handling.Skip, rule(since, restricted = true))
        }
        assertEquals(ClipboardRules.Handling.Normal, rule(0))
        assertEquals(ClipboardRules.Handling.Normal, rule(99, own = true))
        assertEquals(ClipboardRules.Handling.Masked, rule(99, sensitive = true, own = true))
        assertEquals(ClipboardRules.Handling.Masked, rule(99, restricted = true))
    }

    @Test fun missedPrivateCopyRequiresANewTimestampAndConsent() {
        fun recovered(at: Long, since: Long) = ClipboardRules.copyTime(at, 1000, 20, Long.MAX_VALUE, true, since)
        assertNull(recovered(600, 0))
        assertNull(recovered(600, 600))
        assertNull(recovered(0, 500))
        assertEquals(600L, recovered(600, 500))
        assertTrue(ClipboardRules.validText("Hex diagnostics\n" + "x".repeat(12000), true))
    }

    @Test fun tileAndChipUseDotsAndNeverOfferExtractedParts() {
        val item = ClipboardRules.add(emptyList(), sample, 100, masked = true).single()
        val chip = JustCopied.fresh(listOf(item), 105, 0)!!
        assertEquals("•".repeat(sample.length), ClipboardRules.preview(item.text))
        assertEquals(item.text, JustCopied.label(chip.text))
        assertFalse(item.toString().contains("523184"))
        assertNull(JustCopied.part(chip))
        assertEquals(sample, chip.pasteText)
        val long = ClipboardItem.masked("x".repeat(2000), 101)
        assertEquals(1024, long.text.length)
        assertEquals(2000, long.pasteText.length)
    }

    @Test fun passwordEditorOffersOneMaskedChipOnlyAfterOptIn() {
        val ordinary = ClipboardItem(sample, 100)
        fun offer(enabled: Boolean, item: ClipboardItem) = JustCopied.offer(true, true, true, false,
            secure = { true }, privateCopies = enabled) { item }
        assertNull(offer(false, ordinary))
        val chip = offer(true, ordinary)!!
        assertEquals("•".repeat(sample.length), JustCopied.label(chip, true))
        assertNull(JustCopied.part(chip, true))
        assertEquals(sample, chip.pasteText)
        assertNull(offer(true, ClipboardItem("", 101, image = ClipImage.create("image/png"))))
        val sensitive = ClipboardItem.masked(sample, 100)
        assertNull(JustCopied.offer(true, true, true, false, { false }) { sensitive })
        assertEquals("•".repeat(sample.length), JustCopied.label(sensitive, false))
    }

    @Test fun identicalDotPreviewsHaveIndependentPinDeleteAndExpiry() {
        val a = ClipboardItem.masked("alpha", 100)
        val b = ClipboardItem.masked("bravo", 101)
        assertEquals(a.text, b.text)
        val pinned = ClipboardRules.pin(listOf(a, b), a, true)
        assertTrue(pinned.first().pinned)
        assertFalse(pinned.last().pinned)
        assertEquals("bravo", ClipboardRules.delete(pinned, a).single().pasteText)
        assertEquals("alpha", ClipboardRules.current(pinned, 101 + ClipboardRules.LIFETIME_MS).single().pasteText)
    }

    @Test fun sensitivitySurvivesRecopyAndReplacementOfAPinnedPlainCopy() {
        val ordinary = listOf(ClipboardItem(sample, 90, pinned = true))
        val masked = ClipboardRules.add(ordinary, sample, 100, masked = true)
        val item = ClipboardRules.add(masked, sample, 110).single()
        assertTrue(item.sensitive)
        assertTrue(item.pinned)
        assertNotEquals(sample, item.text)
        assertEquals(sample, item.pasteText)
        assertEquals(110L, item.copiedAt)
    }

    @Test fun privateHistoryRoundTripsWithPinsAndFailsClosed() {
        val rows = listOf(ClipboardItem.masked(sample, 100, true), ClipboardItem.masked("🔑".repeat(20000), 110))
        val payload = PrivateClipboard.encode(rows, key)
        assertNotEquals(payload, PrivateClipboard.encode(rows, key))
        val restored = PrivateClipboard.decode(payload, key)
        assertEquals(rows.map { it.pasteText }, restored.map { it.pasteText })
        assertEquals(rows.map { it.text }, restored.map { it.text })
        assertEquals(rows.map { it.pinned }, restored.map { it.pinned })
        assertEquals(rows.map { it.copiedAt }, restored.map { it.copiedAt })
        assertTrue(runCatching { PrivateClipboard.decode(payload, KeyGenerator.getInstance("AES").generateKey()) }.isFailure)
        assertTrue(runCatching { PrivateClipboard.encode(listOf(ClipboardItem(sample, 100)), key) }.isFailure)
    }
}
