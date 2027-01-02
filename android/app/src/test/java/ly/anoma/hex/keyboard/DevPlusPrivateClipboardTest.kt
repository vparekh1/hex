package ly.anoma.hex.keyboard

import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Test

class DevPlusPrivateClipboardTest {
    private val sample = " test 523184 https://example.org/\n"

    @Test fun privateTextRequiresOptInAndCannotBeRecoveredRetroactively() {
        fun rule(since: Long, sensitive: Boolean = false, own: Boolean = false, restricted: Boolean = false) =
            ClipboardRules.handling(100, since, sensitive, own, restricted)
        // Images are never admitted through the private text opt-in.
        assertTrue(ClipboardRules.allowed(false, false, false, false))
        assertFalse(ClipboardRules.allowed(true, false, false, false))
        assertFalse(ClipboardRules.allowed(false, true, false, false))
        assertFalse(ClipboardRules.allowed(false, false, true, false))
        assertFalse(ClipboardRules.allowed(false, false, false, true))
        for (since in listOf(0L, 100L, 101L)) {
            assertEquals("since=$since", ClipboardRules.Handling.Skip, rule(since, sensitive = true))
            assertEquals("since=$since", ClipboardRules.Handling.Skip, rule(since, own = true))
            assertEquals("since=$since", ClipboardRules.Handling.Skip, rule(since, restricted = true))
        }
        assertEquals(ClipboardRules.Handling.Normal, rule(0))
        assertEquals(ClipboardRules.Handling.Normal, rule(99, own = true))
        assertEquals(ClipboardRules.Handling.Masked, rule(99, sensitive = true, own = true))
        assertEquals(ClipboardRules.Handling.Masked, rule(99, restricted = true))

        fun recovered(at: Long, since: Long) = ClipboardRules.copyTime(at, 1000, 20, Long.MAX_VALUE, true, since)
        assertNull(recovered(600, 0))
        assertNull(recovered(600, 600))
        assertNull(recovered(0, 500))
        assertEquals(600L, recovered(600, 500))
    }

    @Test fun recopyKeepsAPinWithoutMergingIdenticalMaskedPreviews() {
        val plain = listOf(ClipboardItem("alpha", 90, pinned = true))
        val masked = ClipboardRules.add(plain, "alpha", 100, masked = true)
        val recopy = ClipboardRules.add(masked, "alpha", 110).single()
        assertTrue(recopy.sensitive)
        assertTrue(recopy.pinned)
        assertNotEquals("alpha", recopy.text)
        assertEquals("alpha", recopy.pasteText)
        assertEquals(110L, recopy.copiedAt)

        val a = recopy.copy(pinned = false)
        val b = ClipboardItem.masked("bravo", 111)
        assertEquals(a.text, b.text)
        val pinned = ClipboardRules.pin(listOf(a, b), a, true)
        assertTrue(pinned.first().pinned)
        assertFalse(pinned.last().pinned)
        assertEquals("bravo", ClipboardRules.delete(pinned, a).single().pasteText)
        assertEquals("alpha", ClipboardRules.current(pinned, 111 + ClipboardRules.LIFETIME_MS).single().pasteText)
    }

    @Test fun privateHistoryRoundTripsWithPinsAndFailsClosed() {
        val key = KeyGenerator.getInstance("AES").generateKey()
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
