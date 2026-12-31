package ly.anoma.hex.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DevPlusTest {
    private val english = SpeechOptions(Style.Polished, DictationLanguage.English, true, false)
    private val raw = "We can um ship today."

    @Test fun cleanupBeforeStyle() {
        var calls = 0
        val result = SpokenText.format(raw, english) { calls++; "ship tomorrow" }
        assertEquals(1, calls)
        assertTrue(result.startsWith("Ship tomorrow"))
    }

    @Test fun originalFormatterOnFailure() {
        val original = SpokenText.format(raw, english)
        assertEquals(original, SpokenText.format(raw, english) { null })
        assertEquals(original, SpokenText.format(raw, english) { " " })
    }

    @Test fun skipTagger() {
        for (options in listOf(english.copy(clean = false), english.copy(style = Style.Verbatim),
            english.copy(translate = true), english.copy(spoken = DictationLanguage.Spanish))) {
            assertEquals(SpokenText.format(raw, options),
                SpokenText.format(raw, options) { error("Unexpected tagger call") })
        }
    }
}
