package ly.anoma.hex.keyboard

import org.junit.Assert.*
import org.junit.Test

class DevPlusPreviewTest {
    @Test fun tilesAndChipsShowOnlyPermittedTextAndKeepThePastePayload() {
        val text = "  \r\n first  \rsecond \n\n third\r\n" + "more lines\n".repeat(7000)
        val item = ClipboardItem(text, 1)
        assertEquals("first", JustCopied.label(item, false))
        assertEquals("first\nsecond\nthird\nmore lines", ClipboardRules.preview(text))
        assertEquals(text, item.pasteText)
        assertEquals("", JustCopied.label(" \n \r\t"))
        assertEquals("••••••", JustCopied.label(ClipboardItem.masked("secret", 1), false))
        assertTrue(ClipboardRules.validText("Hex diagnostics\n" + "x".repeat(12000), true))

        val sample = " test 523184 https://example.org/\n"
        val ordinary = ClipboardItem(sample, 100)
        val masked = ClipboardRules.add(emptyList(), sample, 100, masked = true).single()
        assertEquals("•".repeat(sample.length), ClipboardRules.preview(masked.text))
        assertEquals(masked.text, JustCopied.label(masked.text))
        assertFalse(masked.toString().contains("523184"))
        val long = ClipboardItem.masked("x".repeat(2000), 101)
        assertEquals(1024, long.text.length)
        assertEquals(2000, long.pasteText.length)

        // A private copy in a normal field and an ordinary copy in a password field both need consent.
        for (secure in listOf(false, true)) {
            val copy = if (secure) ordinary else masked
            fun offer(enabled: Boolean) = JustCopied.offer(true, true, true, false,
                secure = { secure }, privateCopies = enabled) { JustCopied.fresh(listOf(copy), 105, 0) }
            assertNull("no consent, secure=$secure", offer(false))
            val chip = checkNotNull(offer(true)) { "missing chip, secure=$secure" }
            assertEquals("secure=$secure", "•".repeat(sample.length), JustCopied.label(chip, secure))
            assertNull("extracted part, secure=$secure", JustCopied.part(chip, secure))
            assertEquals("paste payload, secure=$secure", sample, chip.pasteText)
        }
        val photo = ClipboardItem("", 101, image = ClipImage.create("image/png"))
        assertNull(JustCopied.offer(true, true, true, false, { true }, privateCopies = true) { photo })
    }
}
