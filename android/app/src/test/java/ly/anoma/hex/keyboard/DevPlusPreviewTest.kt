package ly.anoma.hex.keyboard

import org.junit.Assert.*
import org.junit.Test

class DevPlusPreviewTest {
    @Test fun readOnlyVisibleLinesAndKeepTheFullClipboardPayload() {
        val text = "  \r\n first  \rsecond \n\n third\r\n" + "more lines\n".repeat(7000)
        val item = ClipboardItem(text, 1)
        assertEquals("first", JustCopied.label(item, false))
        assertEquals("first\nsecond\nthird\nmore lines", ClipboardRules.preview(text))
        assertEquals(text, item.pasteText)
        assertEquals("", JustCopied.label(" \n \r\t"))
        assertEquals("••••••", JustCopied.label(ClipboardItem.masked("secret", 1), false))
    }
}
