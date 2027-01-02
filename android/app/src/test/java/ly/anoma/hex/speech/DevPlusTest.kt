package ly.anoma.hex.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DevPlusTest {
    private val english = SpeechOptions(Style.Polished, DictationLanguage.English, true, false)
    private val raw = "We can um ship today."

    @Test fun onlyEligibleEnglishUsesTheTaggerBeforeStylingAndFallsBackOnEmptyOutput() {
        for (options in listOf(english, english.copy(clean = false), english.copy(style = Style.Verbatim),
            english.copy(translate = true), english.copy(spoken = DictationLanguage.Spanish))) {
            val original = SpokenText.format(raw, options)
            val eligible = options == english
            val replies = if (eligible) listOf(null, " ", "ship tomorrow") else listOf("unexpected")
            for (reply in replies) {
                val label = "$options reply=[$reply]"
                var calls = 0
                val result = SpokenText.format(raw, options) { calls++; reply }
                assertEquals(label, if (eligible) 1 else 0, calls)
                if (eligible && !reply.isNullOrBlank()) assertTrue(label, result.startsWith("Ship tomorrow"))
                else assertEquals(label, original, result)
            }
        }
    }
}
