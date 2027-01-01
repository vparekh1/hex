package ly.anoma.hex.typing

import ly.anoma.hex.speech.DictationLanguage
import ly.anoma.hex.speech.SpeechOptions
import ly.anoma.hex.speech.Style
import ly.anoma.hex.speech.whisperPrompt
import org.junit.Assert.*
import org.junit.Test

class DevPlusVoiceHintsTest {
    @Test fun repeatedOnlyUnambiguousPreferredSpelling() {
        val rows = listOf(
            TypingJournal.PairCount("jrllo", "hello", 1, false),
            TypingJournal.PairCount("ciru", "city", 4, false),
            TypingJournal.PairCount("ciru", "city", 1, true),
            TypingJournal.PairCount("speek", "speak", 4, false),
            TypingJournal.PairCount("speek", "speed", 2, false),
            TypingJournal.PairCount("krishma", "krishna", 2, false),
            TypingJournal.PairCount("clodflare", "cloudflare", 5, false),
            TypingJournal.PairCount("nme", "name", 3, false)
        )
        assertEquals(listOf("cloudflare", "krishna"), TypingVoiceHints.repeated(rows) { _, target -> target == "name" })
    }

    @Test fun personalDictionaryIsEnglishOrGlobalAndFiltered() {
        val entries = listOf(
            DictionaryEntry(1, "Cloudflare", "en_US"), DictionaryEntry(2, "Jai Shri Krishna", null),
            DictionaryEntry(3, "Bhagvad Gita", "en-IN"), DictionaryEntry(4, "bonjour", "fr"),
            DictionaryEntry(5, "user@example.com", "en"), DictionaryEntry(6, "OTP123", "en"),
            DictionaryEntry(7, "https://site", null), DictionaryEntry(8, "one\ntwo", "en")
        )
        assertEquals(listOf("Bhagvad Gita", "Jai Shri Krishna", "Cloudflare"), TypingVoiceHints.dictionary(entries))
    }

    @Test fun respectManualHintsAndBothLimits() {
        val base = listOf("Hex", "MYAPP")
        val many = ('a'..'z').map { "longpersonalword$it" }
        val hints = TypingVoiceHints.combine(base, listOf("myapp", "cloudflare"), listOf("Cloudflare", "HEX") + many)
        assertEquals(base + "Cloudflare", hints.take(3))
        assertTrue(hints.drop(2).sumOf { it.length + 2 } <= 192)
        val short = ('a'..'z').map { "app$it" }
        assertEquals(16, TypingVoiceHints.combine(emptyList(), short, short.reversed()).size)
        assertEquals(hints.size, hints.distinctBy { it.lowercase() }.size)
    }

    @Test fun onlyEnglishDictationUsesTheNewHints() {
        val en = SpeechOptions(Style.Polished, DictationLanguage.English, true, false, vocabulary = listOf("Hex"))
        assertTrue(en.acceptsTypingHints)
        assertTrue(en.copy(fastEnglish = true).acceptsTypingHints)
        assertFalse(en.copy(translate = true).acceptsTypingHints)
        assertFalse(en.copy(spoken = DictationLanguage.Spanish).acceptsTypingHints)
        assertFalse(en.copy(candidates = listOf(DictationLanguage.English, DictationLanguage.Spanish)).acceptsTypingHints)
        assertEquals("Hex", whisperPrompt(en.decoderHints))
    }
}
