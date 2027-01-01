package ly.anoma.hex.speech

import ly.anoma.hex.typing.SwipeContacts
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class DevPlusParakeetHintsTest {
    private val english = SpeechOptions(Style.Polished, DictationLanguage.English, true, false,
        fastEnglish = true, npuEnglish = true)
    private val pieces = tdtVocabulary(File("src/debug/assets/parakeet.tokens").readLines()).map(ParakeetBias::normalize)
    private val fake = MutableList(8193) { "" }.apply {
        listOf(" jai", " sh", "ri", " kr", "ish", "na", " free", "hello", " cloud", "flare", " ",
            "shri", "krishna", " fall", "rain", "cruise", " ja", "i").forEachIndexed { i, piece -> this[274 + i] = piece }
    }

    private fun pick(bias: ParakeetBias, raw: Int, other: Int = 0, gap: Float = .3f): Int {
        val scores = FloatArray(8198) { -50f }
        scores[raw] = 1f
        if (other != 0) scores[other] = 1f - gap
        return bias.choose(scores, raw)
    }

    @Test fun actualVocabularyCanFollowAlternativePiecesAndSurviveBlanks() {
        val bias = ParakeetBias(pieces, listOf("Jai Shri Krishna"))
        for (letter in " jai shri krishn") {
            val id = pieces.indexOf(letter.toString())
            assertTrue("missing $letter", id >= 274)
            assertEquals(id, pick(bias, id))
            assertEquals(8192, pick(bias, 8192, pieces.indexOf("a")))
        }
        val a = pieces.indexOf("a")
        assertEquals(a, pick(bias, pieces.indexOf("e"), a, 1f))
    }

    @Test fun splitWordsAndSpacesFavorPhraseOnlyAfterMatchingPrefix() {
        val bias = ParakeetBias(fake, listOf("Jai Shri Krishna", "Cloudflare"))
        assertEquals(280, pick(bias, 280, 275, .4f))
        pick(bias, 274)
        assertEquals(275, pick(bias, 280, 275, .4f))
        assertEquals(276, pick(bias, 281, 276, .5f))
        pick(bias, 284)
        assertEquals(286, pick(bias, 289, 286, 1f))
        pick(bias, 282)
        assertEquals(283, pick(bias, 281, 283, .5f))
        pick(bias, 282)
        assertEquals(281, pick(bias, 281, 283, 2f))
        assertEquals(281, pick(bias, 281, 283, .1f))
    }

    @Test fun completedAcronymBiasesLaterAudioButOnlyForCloseCalls() {
        val original = fake.toMutableList().apply {
            this[274] = " GI"
            this[275] = "F"
            this[276] = " keyboard"
            this[277] = " gifts"
            this[278] = " gifs"
        }
        val normalized = original.map(ParakeetBias::normalize)
        val bias = ParakeetBias(normalized, emptyList(), original)
        pick(bias, 274)
        pick(bias, 275)
        pick(bias, 276)
        assertEquals(278, pick(bias, 277, 278))
        assertEquals(277, pick(bias, 277, 278, 3f))
        assertEquals(277, pick(ParakeetBias(normalized, emptyList()), 277, 278))
    }

    @Test fun ordinaryWordsMustBeCloseAndCompleteInTheRealVocabulary() {
        val original = tdtVocabulary(File("src/debug/assets/parakeet.tokens").readLines())
        val bias = ParakeetBias(pieces, emptyList(), original)
        val then = original.indexOf(" then")
        val than = original.indexOf(" than")
        assertEquals(then, pick(bias, then, than, 2f))
        assertNull(bias.closeCall())
        pick(bias, then, than)
        pick(bias, original.indexOf("s"))
        assertNull(bias.closeCall())
        pick(bias, then, than)
        pick(bias, 8192)
        pick(bias, original.indexOf(" the"))
        assertEquals("then", bias.closeCall())
    }

    @Test fun finalSlotWorksAndRankMatters() {
        val last = ParakeetBias(fake, List(255) { "other $it" } + "Jai")
        assertEquals(274, pick(last, 280, 274, .15f))
        assertEquals(280, pick(last, 280, 274, .35f))
        assertEquals(274, pick(ParakeetBias(fake, listOf("Jai")), 280, 274, .35f))
        assertEquals(280, pick(ParakeetBias(fake, List(256) { "other $it" } + "Jai"), 280, 274, .1f))
    }

    @Test fun sourcesAreIndependentAndRecheckedForEachSection() {
        var field = true
        var typing = true
        var allowContacts = true
        val contacts = SwipeContacts.from(sequenceOf("Krishna" to "Patel", "Asha" to "Shah"))
        val context = NpuHintContext(listOf("cloudflare" to 3), { typing },
            { contacts.takeIf { allowContacts } }, { field })
        val options = english.copy(npuContext = context)
        context.draft("Ask Asha about OpenCode")
        val terms = NpuHints.forSection(options)
        assertTrue(terms.indexOf("Asha Shah") in 0 until terms.indexOf("Krishna Patel"))
        assertTrue("OpenCode" in terms && "cloudflare" in terms)
        context.previousSection("We should talk to Krishna about JetBrains.")
        assertTrue("JetBrains" in NpuHints.forSection(options))
        context.previousSection("Other words.")
        assertFalse("JetBrains" in NpuHints.forSection(options))
        typing = false
        field = false
        assertFalse(NpuHints.forSection(options).any { it == "OpenCode" || it == "cloudflare" })
        allowContacts = false
        assertTrue(NpuHints.forSection(options).isEmpty())
        assertTrue(options.decoderHints.isEmpty())
    }

    @Test fun contextCanRescueLateContactAndCorrectionsAreRankedByFrequency() {
        val rows = List(350) { "Name" + ('a' + it / 26) + ('a' + it % 26) to "Surname" }
        val contacts = SwipeContacts.from((rows + ("Zahra" to "Patel")).asSequence())
        val fixes = listOf(DictationFix("typo", "correct", 2, 0), DictationFix("wrong", "often", 9, 0))
        val terms = NpuHints.rank(english.copy(manualTerms = listOf("Cloudflare", "CLOUDFLARE"),
            learnFixes = true, fixes = fixes), recent = listOf("zahra" to 2), contacts = contacts)
        assertEquals(256, terms.size)
        assertEquals(terms.size, terms.distinctBy { it.lowercase() }.size)
        assertEquals("Cloudflare", terms.first())
        assertTrue("Zahra Patel" in terms)
        assertTrue(terms.indexOf("often") in 0 until terms.indexOf("correct"))
        assertFalse("typo" in terms)
    }

    @Test fun retainCompoundNamesAndAdjacentDraftTerms() {
        val contacts = SwipeContacts.from(sequenceOf("Mary Anne" to "Van Dyke"))
        val context = NpuHintContext(contacts = { contacts }, field = { true })
        context.draft("Please say Jai Shri Krishna, and Bhagvad Gita.")
        val terms = NpuHints.forSection(english.copy(npuContext = context))
        assertTrue("Mary Anne Van Dyke" in terms)
        assertFalse("Anne Dyke" in terms || "Mary Van" in terms)
        assertTrue("Jai Shri Krishna" in terms && "Bhagvad Gita" in terms)
        assertFalse(terms.any { it.contains("Krishna Bhagvad") })
    }

    @Test fun recentWordsAreBoundedDetachedAndForgettable() {
        val words = RecentVoiceWords()
        words.record("dropped")
        repeat(64) { words.record("word" + ('a' + it / 26) + ('a' + it % 26)) }
        words.record("WordAa")
        words.record("123456")
        val copy = words.snapshot()
        assertEquals(64, copy.size)
        assertEquals("wordaa" to 2, copy.first())
        assertFalse(copy.any { it.first == "dropped" })
        words.forget("WORDAA")
        assertEquals(63, words.snapshot().size)
        words.clear()
        assertTrue(words.snapshot().isEmpty())
        assertEquals(64, copy.size)
    }

    @Test fun carryPhraseEndAcrossStreamingBoundaryOnlyWithFieldConsent() {
        var allowed = true
        val context = NpuHintContext(field = { allowed })
        val options = english.copy(npuContext = context, manualTerms = listOf("Jai Shri Krishna"))
        assertFalse("Krishna" in NpuHints.forSection(options))
        context.previousSection("They say jai shri.")
        assertTrue("Krishna" in NpuHints.forSection(options))
        allowed = false
        assertFalse("Krishna" in NpuHints.forSection(options))
        allowed = true
        context.previousSection("I need something else.")
        assertFalse("Krishna" in NpuHints.forSection(options))
    }

    @Test fun noHintsForCpuTranslationOrMixedLanguages() {
        val options = english.copy(manualTerms = listOf("Cloudflare"))
        assertTrue(NpuHints.forSection(options.copy(npuEnglish = false)).isEmpty())
        assertTrue(NpuHints.forSection(options.copy(translate = true)).isEmpty())
        assertTrue(NpuHints.forSection(options.copy(candidates =
            listOf(DictationLanguage.English, DictationLanguage.French))).isEmpty())
    }
}
