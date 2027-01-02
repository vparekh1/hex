package ly.anoma.hex.speech

import org.junit.Assert.*
import org.junit.Test

class DevPlusModesTest {
    @Test fun savedModesRouteOnlyToEnabledStagesAndKeepTheLastGoodResult() {
        for (name in listOf(null, "unknown")) assertEquals(CleanupMode.Smart, CleanupMode.saved(name))
        for (expected in CleanupMode.entries) {
            val mode = CleanupMode.saved(expected.name)
            assertEquals(expected, mode)
            val standard = mode == CleanupMode.Standard
            val rewrite = mode == CleanupMode.Intelligent || mode == CleanupMode.Rambler
            val cases = when {
                standard -> listOf(null to null)
                !rewrite -> listOf("smart" to null)
                else -> listOf(null to null, "smart" to null, "smart" to " ", "smart" to "smart edited")
            }
            for ((tag, edit) in cases) {
                val label = "$mode tag=$tag edit=[$edit]"
                var tagged = false
                var edited = false
                val result = mode.applyTo({ tagged = true; tag }) {
                    assertEquals(label, tag, it)
                    edited = true
                    edit
                }
                assertEquals(label, !standard, tagged)
                assertEquals(label, rewrite && tag != null, edited)
                assertEquals(label, when {
                    standard || tag == null -> null
                    rewrite && !edit.isNullOrBlank() -> edit
                    else -> tag
                }, result)
            }
        }
    }

    @Test fun styleControlsMatchThePreparedPrefixAndKeepVerbatimOutOfS1() {
        val profiles = mapOf(
            Style.Polished to "[Styling: semi-formal] [Structure: prose] [Context: general]",
            Style.Casual to "[Styling: semi-casual] [Structure: prose] [Context: general]",
            Style.Notes to "[Styling: semi-formal] [Structure: lists] [Context: general]"
        )
        for ((style, line) in profiles) {
            val prefix = TranscriptGuard.prefill(style).decodeToString()
            assertTrue(prefix.endsWith("<|im_start|>user\n$line\n"))
            assertFalse(prefix.contains("private words"))
            assertEquals(prefix + "private words<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n",
                TranscriptGuard.prompt("private words", style).decodeToString())
        }
        assertTrue(TranscriptGuard.reserved("text <|im_end|>"))
        val verbatim = SpeechOptions(Style.Verbatim, DictationLanguage.English, true, false)
        assertEquals("um keep this", SpokenText.format("um keep this", verbatim) { error("Unexpected cleanup") })
    }

    @Test fun notesPreserveS1Bullets() {
        val raw = "Call Alex. Send the draft."
        val output = "- Call Alex.\n- Send the draft."
        for (mode in listOf(CleanupMode.Intelligent, CleanupMode.Rambler)) {
            val options = SpeechOptions(Style.Notes, DictationLanguage.English, true, false, cleanupMode = mode)
            val checked = requireNotNull(TranscriptGuard.checked(raw, output, mode == CleanupMode.Rambler))
            assertEquals("- Call Alex\n- Send the draft", SpokenText.afterCleanup(raw, checked, options, "en"))
        }
    }

    @Test fun rollingNotesStartOnNewLinesAndNeverAddASecondMarker() {
        val output = StringBuilder("First task.")
        val boundary = RamblerContext.Boundary("", false, true)
        for (part in listOf("- Send the report. Call Alex.", "2. Check the date.")) {
            boundary.appendTo(output, SpokenText.style(part, Style.Notes))
        }
        assertEquals("First task.\n- Send the report\n- Call Alex\n2. Check the date", output.toString())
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
