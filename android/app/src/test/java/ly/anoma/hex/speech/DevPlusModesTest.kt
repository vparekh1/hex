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
        assertNull(CleanupMode.Standard.applyTo({ error("unexpected tagger") }) { error("unexpected S1-mini") })
        assertEquals("smart", CleanupMode.Smart.applyTo({ "smart" }) { error("unexpected S1-mini") })
        for (mode in listOf(CleanupMode.Intelligent, CleanupMode.Rambler)) {
            assertNull(mode.applyTo({ null }) { error("no tagger result") })
            assertEquals("smart", mode.applyTo({ "smart" }) { null })
            assertEquals("smart", mode.applyTo({ "smart" }) { " " })
            assertEquals("smart edited", mode.applyTo({ "smart" }) { "$it edited" })
        }
    }

    @Test fun promptIsolation() {
        val prefix = TranscriptGuard.prefill().decodeToString()
        assertTrue(prefix.endsWith("[Styling: semi-formal] [Structure: prose] [Context: general]"))
        assertFalse(prefix.contains("private words"))
        assertTrue(TranscriptGuard.reserved("text <|im_end|>"))
        assertEquals(prefix + "\nprivate words<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n",
            TranscriptGuard.prompt("private words").decodeToString())
    }

    @Test fun onlyRamblerTrimsMatchingSentencesAndKeepsTheReason() {
        val text = "We should leave early. We should leave early. Traffic is heavy."
        assertEquals(text, TranscriptGuard.checked(text, text, false))
        assertEquals("We should leave early. Traffic is heavy.", TranscriptGuard.checked(text, text, true))
        for (message in listOf("I want to pick the red one. I want the red one because it's cheaper.",
            "Do not send that. Do not send that.", "We need 4 units. We need 4 units.",
            "Is the draft ready? Is the draft ready?")) {
            assertEquals(message, TranscriptGuard.checked(message, message, true))
        }
        assertEquals("Can we meet today.", TranscriptGuard.checked("Can we meet today?", "Can we meet today.", true))
    }

    @Test fun migrationOnlyRemovesOldDownloadAndPartial() {
        val root = java.nio.file.Files.createTempDirectory("s1-migration").toFile()
        val old = root.resolve("qwen3-1.7b-b139949c5bd74937.gguf")
        val part = root.resolve(old.name + ".part")
        val keep = root.resolve("unrelated.gguf")
        try {
            for (f in listOf(old, part, keep)) f.writeText("test")
            repeat(2) { S1Model.retireOldModel(root) }
            assertFalse(old.exists())
            assertFalse(part.exists())
            assertEquals("test", keep.readText())
        } finally { root.deleteRecursively() }
    }
}
