package ly.anoma.hex.typing

import android.content.SharedPreferences
import ly.anoma.hex.speech.DictationLanguage
import ly.anoma.hex.speech.NpuHints
import ly.anoma.hex.speech.NpuHintContext
import ly.anoma.hex.speech.SpeechOptions
import ly.anoma.hex.speech.Style
import java.lang.reflect.Proxy
import java.util.concurrent.Executor
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Test

class DevPlusRejectionsTest {
    private val data = mutableMapOf<String, Any>()
    private val secret = KeyGenerator.getInstance("AES").generateKey()
    private val editor = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { proxy, method, args ->
        when (method.name) {
            "putBoolean", "putInt", "putLong", "putString" -> { data[args[0] as String] = args[1]; proxy }
            "remove" -> { data.remove(args[0]); proxy }
            "apply" -> null
            else -> error(method.name)
        }
    } as SharedPreferences.Editor
    private val prefs = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
        when (method.name) {
            "getString", "getBoolean", "getInt", "getLong" -> data[args[0]] ?: args[1]
            "getAll" -> data.toMap()
            "edit" -> editor
            else -> error(method.name)
        }
    } as SharedPreferences
    private val store = RejectedCorrections(prefs, Executor { it.run() }) { secret }

    private fun style(dir: java.io.File? = null) = TypingJournal(prefs, Executor { it.run() }, dir) { secret }

    private fun TypingJournal.sample(phrase: String, weight: Int = 1): TypingJournal.Use {
        val words = phrase.split(' ')
        return TypingJournal.Use(words.dropLast(1), words.last(), weight, styleVersion).also { learn(it) }
    }

    @Test fun forgettingARepeatedSpellingAlsoWithdrawsItsVoiceHint() {
        val j = style()
        j.learnStyle = true
        repeat(4) { j.sample("Cloudflare") }
        assertTrue(j.familiar("cloudflare"))
        val voice = TypingVoiceHints({ true }, { false })
        voice.loadPhrases(j)
        assertTrue(voice.sources()!!.phrases.any { it.first == "Cloudflare" })
        j.forget("Cloudflare")
        assertFalse(j.familiar("cloudflare"))
        assertTrue(voice.sources()!!.phrases.isEmpty())
    }

    @Test fun styleIsIndependentEncryptedAndRemovableAcrossRestarts() {
        val dir = java.nio.file.Files.createTempDirectory("usage").toFile()
        try {
            val j = style(dir)
            j.sample("Jai Shri")
            assertTrue(j.choices("Jai ").isEmpty())
            j.learnStyle = true
            assertFalse(j.enabled)
            repeat(6) {
                j.sample("Jai Shri")
                j.sample("Jai Shri Krishna")
                j.sample("Meet Asha")
            }
            j.flushStyle()
            assertTrue(dir.listFiles()!!.isNotEmpty())
            assertFalse(dir.listFiles()!!.any { String(it.readBytes()).contains("Krishna", true) })
            assertFalse(data.toString().contains("Shri", true))
            val restored = style(dir)
            restored.warmStyle()
            assertEquals("Shri", restored.choices("Jai ").single().word)
            assertEquals("Krishna", restored.choices("typing Jai Shri ").single().word)
            var containing = emptyList<TypingJournal.Usage>()
            restored.review("shri", 0) { size, rows -> assertEquals(4, size); containing = rows }
            restored.forget(containing.single { it.prefix.isEmpty() }.phrase)
            assertTrue(restored.choices("Jai ").isEmpty())
            assertTrue(restored.choices("Jai Shri ").isEmpty())
            assertEquals("Asha", restored.choices("Meet ").single().word)
            restored.learnStyle = false
            assertTrue(dir.listFiles()!!.isEmpty())
            restored.learnStyle = true
            restored.warmStyle()
            assertTrue(restored.choices("Meet ").isEmpty())
        } finally { dir.deleteRecursively() }
    }

    @Test fun personalPredictionsCanSupplyMissingTokensAndForgetUndos() {
        val j = style()
        j.learnStyle = true
        val model = TypingModel.file(java.io.File("src/main/assets/typing/en.hextm"), "en")
        val word = TypingWord(SpatialDecoder(model), true)
        word.continuations = { j.choices(it) }
        val before = word.predictions("Jai ", false, listOf("delhi"))
        val use = j.sample("Jai Shri")
        assertEquals(before, word.predictions("Jai ", false, listOf("delhi")))
        j.sample("Jai Shri")
        assertTrue("Shri" in word.predictions("Jai ", false, listOf("delhi")))
        j.learn(use, undo = true)
        assertEquals(before, word.predictions("Jai ", false, listOf("delhi")))
        repeat(8) { j.sample("Jai Shri Krishna") }
        assertEquals("Krishna", word.predictions("Jai Shri ", false, listOf("vid")).first())
        assertEquals(3, word.predictions("Jai Shri ", false, listOf("vid")).size)
        assertTrue(j.choices("Jai Shri ", Int.MAX_VALUE).isEmpty())
        assertTrue(j.choices("hello ").isEmpty())
        assertTrue(j.choices("hello@Jai ").isEmpty())
        val direct = j.sample("please contact Cloudflare", 2)
        assertTrue(j.choices("please contact ").isNotEmpty())
        j.learn(direct, undo = true)
        assertTrue(j.choices("please contact ").isEmpty())
    }

    @Test fun lateStyleWritesAndVoiceHintsCannotSurviveClear() {
        val work = mutableListOf<Runnable>()
        val j = TypingJournal(prefs, Executor { work.add(it) }) { secret }
        fun drain() { while (work.isNotEmpty()) work.removeAt(0).run() }
        j.learnStyle = true
        repeat(3) { j.sample("Do not retain") }
        j.resetStyle()
        drain()
        assertTrue(j.choices("Do not ").isEmpty())
        repeat(4) { j.sample("Jai Shri Krishna") }
        repeat(4) { j.sample("pin 123456") }
        val voice = TypingVoiceHints({ true }, { false })
        voice.loadPhrases(j)
        drain()
        val options = SpeechOptions(Style.Polished, DictationLanguage.English, true, false,
            fastEnglish = true, npuEnglish = true, typingHints = voice)
        assertTrue(NpuHints.forSection(options).any { it.equals("Jai Shri Krishna", true) })
        assertFalse(NpuHints.forSection(options).any { it.contains("123456") })
        assertTrue(options.decoderHints.isEmpty())
        j.learnStyle = false
        assertTrue(NpuHints.forSection(options).isEmpty())
    }

    @Test fun historyResolvesCloseTapsAndSwipesWithoutOverridingStrongGeometry() {
        val j = style()
        j.learnStyle = true
        repeat(6) { j.sample("over there") }
        val choices = j.choices("over ")
        val model = TypingModel.file(java.io.File("src/main/assets/typing/en.hextm"), "en")
        val reader = SwipeReader(SpatialDecoder(model), history = choices)
        fun top(gap: Double) = reader.ranked(listOf(SwipeDecoder.Candidate("their", 1.0),
            SwipeDecoder.Candidate("there", 1.0 + gap)), "over").first()
        assertEquals("there", top(0.3))
        assertEquals("their", top(5.0))
        val readings = mutableListOf(SpatialDecoder.Reading("there", 2.1, 4))
        NeuralRanking.familiarTaps(choices, "their", true, readings, 1.0)
        assertEquals(2.1, readings.single().cost, 0.001)
        NeuralRanking.familiarTaps(choices, "therr", false, readings, 1.0)
        assertTrue(readings.single().cost < 2)
    }

    @Test fun disablingHistoryResetsPrivateCopyConsent() {
        val typing = TypingPreferences(prefs)
        typing.privateCopiesSince = 50
        typing.clipboardHistory = true
        assertEquals(0L, typing.privateCopiesSince)
        typing.privateCopiesSince = 100
        assertEquals(100L, TypingPreferences(prefs).privateCopiesSince)
        typing.clipboardHistory = false
        typing.clipboardHistory = true
        assertEquals(0L, typing.privateCopiesSince)
    }

    @Test fun missedClipboardCallbacksCannotCrossAPrivateEditorOrImeRestart() {
        val typing = TypingPreferences(prefs)
        assertEquals(0L, typing.clipboardResume(false, 1L))
        typing.clipboardHistory = true
        val now = System.currentTimeMillis() + 50L
        assertTrue(typing.clipboardResume(false, now) in 1L..now)
        assertEquals(Long.MAX_VALUE, typing.clipboardResume(true, now))
        val restarted = TypingPreferences(prefs)
        assertEquals(now + 100, restarted.clipboardResume(false, now + 100))
        assertEquals(now + 100, restarted.clipboardResume(false, now + 200))
        restarted.clipboardHistory = false
        assertEquals(0L, restarted.clipboardResume(false, now + 300))
    }

    @Test fun journalLearnsConsistentSlipsAndForgetsWithoutRetainingPlaintext() {
        fun open() = TypingJournal(prefs, Executor { it.run() }) { secret }
        val journal = open()
        journal.record("Ciry", "City")
        assertTrue(data.isEmpty())
        journal.enabled = true
        journal.record("Sunda", "Saturday")
        journal.record("exam", "example")
        journal.record("my text", "my test")
        assertTrue(journal.entries().isEmpty())
        journal.record("Ciry", "City")
        assertNull(journal.suggestion("ciry"))
        journal.record("ciry", "city")
        assertEquals("city", journal.suggestion("Ciry"))
        assertFalse(data.toString().lowercase().contains("city"))
        val loaded = open().also { it.warm() }
        assertEquals(journal.entries(), loaded.entries())
        loaded.record("ciry", "airy")
        assertNull(loaded.suggestion("ciry"))
        loaded.remove(loaded.entries().first { it.to == "airy" })
        loaded.edit(loaded.entries().single(), "curl")
        assertEquals("curl", loaded.suggestion("ciry"))
        loaded.record("ciry", "curl", reject = true)
        assertNull(loaded.suggestion("ciry"))
        loaded.enabled = false
        assertTrue(data.values.none { it is String })
    }

    @Test fun journalDisableInvalidatesQueuedWork() {
        val pending = mutableListOf<Runnable>()
        val journal = TypingJournal(prefs, Executor { pending.add(it) }) { secret }
        journal.enabled = true
        journal.record("teh", "the")
        journal.enabled = false
        journal.enabled = true
        pending.forEach { it.run() }
        assertTrue(journal.entries().isEmpty())
        assertTrue(data.values.none { it is String })
    }

    @Test fun voiceHintsDoNotRewriteTextAndSwitchOffImmediately() {
        val direct = Executor { it.run() }
        val journal = TypingJournal(prefs, direct) { secret }
        journal.enabled = true
        repeat(2) { journal.record("krishma", "krishna") }
        val model = TypingModel.file(java.io.File("src/main/assets/typing/en.hextm"), "en")
        val personal = PersonalWords(model, listOf("Cloudflare", "ImportedOnly"), mapOf("addr" to "My Address"),
            mapOf("cloudflare" to DictionaryEntry(87, "Cloudflare", "en_US")))
        var enabled = false
        var reads = 0
        val hints = TypingVoiceHints({ enabled }, { journal.enabled })
        fun capture() = hints.load(direct, journal, { reads++; personal }) { _, _ -> false }
        capture()
        assertEquals(0, reads)
        enabled = true
        capture()
        val options = ly.anoma.hex.speech.SpeechOptions(ly.anoma.hex.speech.Style.Polished,
            ly.anoma.hex.speech.DictationLanguage.English, true, false,
            vocabulary = listOf("Hex"), fieldHints = listOf("Acme"), typingHints = hints)
        assertEquals(listOf("Hex", "Acme", "krishna", "Cloudflare"), options.decoderHints)
        assertEquals(listOf("Hex", "Acme"), options.recognitionHints)
        assertEquals(listOf("Hex"), options.vocabulary)
        assertTrue(options.replacements.isEmpty())
        assertEquals(listOf("Hex"), options.copy(translate = true).decoderHints)
        journal.enabled = false
        assertEquals(listOf("Hex", "Acme", "Cloudflare"), options.decoderHints)
        enabled = false
        assertEquals(options.recognitionHints, options.decoderHints)
    }

    @Test fun largerNpuBudgetRespectsVoiceAndJournalPrivacyAndKeepsCpuBound() {
        val direct = Executor { it.run() }
        val journal = TypingJournal(prefs, direct) { secret }
        journal.enabled = true
        repeat(4) { journal.record("krishma", "krishna") }
        repeat(2) { journal.record("ciry", "city") }
        val model = TypingModel.file(java.io.File("src/main/assets/typing/en.hextm"), "en")
        val entries = (1..350).map {
            DictionaryEntry(it.toLong(), "Custom" + ('a' + it / 26) + ('a' + it % 26), "en")
        } + DictionaryEntry(0, "Jai Shri Krishna", "en")
        val dictionary = PersonalWords(model, emptyList(), emptyMap(), entries.associateBy { it.spelling.lowercase() })
        var enabled = true
        val voice = TypingVoiceHints({ enabled }, { journal.enabled })
        voice.load(direct, journal, { dictionary }) { _, target -> target == "city" }
        val context = NpuHintContext(listOf("krishna" to 4), { enabled })
        val options = SpeechOptions(Style.Polished, DictationLanguage.English, true, false,
            fastEnglish = true, npuEnglish = true, npuContext = context, typingHints = voice)
        val terms = NpuHints.forSection(options)
        assertEquals(256, terms.size)
        assertTrue("Jai Shri Krishna" in terms)
        assertFalse("city" in terms)
        assertFalse("krishma" in terms)
        assertTrue(options.decoderHints.size <= 16)
        assertTrue(options.decoderHints.sumOf { it.length + 2 } <= 192)
        journal.enabled = false
        assertFalse("krishna" in voice.sources()!!.repeated.map { it.first })
        enabled = false
        assertTrue(NpuHints.forSection(options).isEmpty())
        assertFalse(TypingPreferences(prefs).voiceContacts)
    }

    @Test fun oldCountsAreVisibleAndRestorableWithoutAnySpellings() {
        store.undo("en", "Jrllo", "Hello")
        assertEquals(1, store.entries().single().count)
        assertFalse(store.blocked("en", "jrllo", "hello"))
        store.undo("en", "jrllo", "hello")
        assertTrue(store.blocked("en", "jrllo", "hello"))
        assertNull(store.entries().single().words)
        store.restore(RejectedCorrections.id("en", "jrllo", "hello"))
        assertTrue(store.entries().isEmpty())
        assertFalse(store.blocked("en", "jrllo", "hello"))
    }

    @Test fun encryptedLabelsCanBeReviewedAndRestoredIndividually() {
        store.saveWords = true
        store.undo("en", "jrllo", "hello")
        store.undo("en", "jrllo", "hello")
        store.undo("en", "teh", "the")
        assertFalse(data.toString().contains("jrllo"))
        assertFalse(data.toString().contains("hello"))
        val item = store.entries().single { it.count == 2 }
        assertEquals("jrllo", item.words?.original)
        assertEquals("hello", item.words?.replacement)
        store.restore(item.id)
        assertFalse(store.blocked("en", "jrllo", "hello"))
        assertEquals("teh", store.entries().single().words?.original)
        store.saveWords = false
        assertNull(store.entries().single().words)
        data["unrelated"] = 2
        store.clear()
        assertEquals(2, data["unrelated"])
        assertTrue(store.entries().isEmpty())
    }

    @Test fun lateWriteCannotBringBackARestoredCorrection() {
        var pending: Runnable? = null
        val async = RejectedCorrections(prefs, Executor { pending = it }) { secret }
        async.saveWords = true
        async.undo("en", "cant", "can’t")
        assertEquals(RejectedCorrections.id("en", "cant", "can't"), async.entries().single().id)
        async.restore(async.entries().single().id)
        pending!!.run()
        assertTrue(async.entries().isEmpty())
        assertEquals(1, data.size)
    }

    @Test fun unavailableKeyLeavesOnlyCounts() {
        val unavailable = RejectedCorrections(prefs, Executor { it.run() }) { error("Key missing") }
        unavailable.saveWords = true
        unavailable.undo("en", "jrllo", "hello")
        assertEquals(2, data.size)
        assertNull(unavailable.entries().single().words)
    }
}
