package ly.anoma.hex.speech

import org.junit.Assert.*
import org.junit.Test

class DevPlusModesTest {
    @Test fun savedMode() {
        assertEquals(CleanupMode.Smart, CleanupMode.saved(null))
        assertEquals(CleanupMode.Smart, CleanupMode.saved("unknown"))
        for (mode in CleanupMode.entries) assertEquals(mode, CleanupMode.saved(mode.name))
    }

    @Test fun routingAndFallbacks() {
        assertNull(CleanupMode.Standard.applyTo({ error("unexpected tagger") }) { error("unexpected Qwen") })
        assertEquals("smart", CleanupMode.Smart.applyTo({ "smart" }) { error("unexpected Qwen") })
        for (mode in listOf(CleanupMode.Intelligent, CleanupMode.Rambler)) {
            assertNull(mode.applyTo({ null }) { error("no tagger result") })
            assertEquals("smart", mode.applyTo({ "smart" }) { null })
            assertEquals("smart", mode.applyTo({ "smart" }) { " " })
            assertEquals("smart edited", mode.applyTo({ "smart" }) { "$it edited" })
        }
    }

    @Test fun promptIsolation() {
        for (ramble in listOf(false, true)) {
            val prefix = TranscriptGuard.prefix(ramble)
            assertTrue(TranscriptGuard.prompt("private words", ramble).decodeToString()
                .startsWith(prefix + "\nprivate words<|im_end|>"))
            assertFalse(prefix.contains("private words"))
        }
        assertTrue(TranscriptGuard.reserved("text <|im_end|>"))
        val prompt = TranscriptGuard.prompt("test", false).decodeToString()
        assertTrue(prompt.contains(TranscriptGuard.intelligent))
        assertTrue(prompt.endsWith("<think>\n\n</think>\n\n"))
        assertFalse(TranscriptGuard.prompt("test", true).decodeToString().contains(TranscriptGuard.intelligent))
    }
}
