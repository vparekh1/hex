package ly.anoma.hex.typing

import android.text.InputType
import android.view.inputmethod.EditorInfo
import java.io.File
import java.nio.channels.FileChannel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import ly.anoma.hex.keyboard.FieldTyping
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class DevPlusContextTest {
    private val model = TypingModel.file(File("src/main/assets/typing/en.hextm"), "en")
    private val decoder = SpatialDecoder(model)
    private val assets = File("src/debug/assets/typing-lm")
    private val grid = KeyGrid(listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").flatMapIndexed { row, letters ->
        letters.mapIndexed { i, c -> c to KeyPoint(40.0 * i + 20.0 * row, 56.0 * row) }
    }.toMap(), 40.0, 56.0)

    private fun rail(offset: Double, scores: TypingScores?): String? {
        val taps = "rail".map {
            val p = grid.centres.getValue(it)
            decoder.score(grid, p.x + if (it == 'r') offset else 0.0, p.y)
        }
        return decoder.decide("rail", taps, model.context("its"), false, context = scores).replace
    }

    private fun tap(before: String, text: String) = TypingWord(decoder, spatial = true).also { word ->
        word.reset(before)
        for (letter in text) {
            val point = grid.centres.getValue(letter)
            word.letter(letter.toString(), point.x, point.y, grid)
        }
    }

    @Test fun tapStripCanSuggestALosingReadingWithoutChangingSpaceOrNextWords() {
        val word = tap("The dog wagged its ", "rail")
        val next = word.predictions("The dog wagged its rail ")
        assertNull(word.replacement())
        val scores = TypingScores { spelling, _ -> if (spelling == "tail") 1.0 else 12.0 }
        val slots = word.strip(ranking = scores)
        assertEquals(3, slots.map { it.text.lowercase() }.distinct().size)
        assertEquals(Suggestion("tail", Suggestion.Kind.Word), Suggestion.place(slots)[1])
        assertTrue(slots.none { it.kind == Suggestion.Kind.Next })
        assertNull(word.replacement())
        assertEquals(next, word.predictions("The dog wagged its rail "))
    }

    @Test fun tapStripKeepsActualFixEvenWhenAnotherReadingScoresHigher() {
        val word = tap("", "jrllo")
        val scores = TypingScores { spelling, _ -> if (spelling == "hello") 15.0 else 1.0 }
        val slots = word.strip(ranking = scores)
        assertEquals(Suggestion("hello", Suggestion.Kind.Fix), Suggestion.place(slots)[1])
        assertEquals("hello", word.finish()?.replacement)
    }

    @Test fun swipeAlternativesAreDistinctAndKeepPersonalReadings() {
        val scores = TypingScores { word, _ -> when (word) {
            "really" -> 1.0
            "ready" -> 2.0
            "rally" -> 3.0
            else -> null
        } }
        val pool = listOf("rally", "Tammy", "ready", "really", "Really")
        assertEquals(listOf("really", "ready", "rally"),
            NeuralRanking.alternatives(scores, model, pool) { false })
        assertEquals(listOf("really", "Tammy", "ready"),
            NeuralRanking.alternatives(scores, model, pool) { it == "Tammy" })
    }

    @Test fun firstWordScoresAreOnlyUsedByTheStrip() {
        val context = NeuralContext { NeuralContext.Predictor { TypingScores { _, _ -> 2.0 } } }
        try {
            context.forLanguage("en").prefetch("previous line\n", alternatives = true)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (context.lookup("", alternatives = true) == null && System.nanoTime() < deadline) Thread.sleep(5)
            assertNotNull(context.lookup("", alternatives = true))
            assertNull(context.lookup(""))
            context.clear()
            assertNull(context.lookup("", alternatives = true))
        } finally { context.close() }
    }

    @Test fun onlyAndroidDictionaryWordsHaveARemovalAction() {
        val typo = DictionaryEntry(17L, "Jrllo", "en_US")
        val apostrophe = DictionaryEntry(42L, "O'Neil", null)
        val personal = PersonalWords(model, listOf("Jrllo", "O'Neil", "Zorbex"),
            mapOf("brb" to "be right back"), mapOf("jrllo" to typo, "o'neil" to apostrophe))
        assertEquals(typo, personal.removable("JRLLO"))
        assertEquals(apostrophe, personal.removable("O’Neil"))
        for (other in listOf("jrll", "jrllo!", "Zorbex", "hello", "brb", "be right back"))
            assertNull(personal.removable(other))
    }

    @Test fun savedTypoStaysReachableAndRemovalAllowsCorrectionAgain() {
        decoder.personal = PersonalWords(model, listOf("jrllo"), emptyMap(),
            mapOf("jrllo" to DictionaryEntry(42L, "jrllo", "en")))
        val word = tap("Say ", "jrllo")
        val scores = TypingScores { _, _ -> 3.0 }
        val slots = word.strip(ranking = scores)
        assertEquals(Suggestion("jrllo", Suggestion.Kind.Typed), slots.first())
        assertNull(word.replacement())
        decoder.personal = PersonalWords(model, emptyList(), emptyMap())
        assertEquals("hello", word.replacement())
    }

    @Test fun realWordNeedsBothTouchAndContext() {
        val scores = TypingScores { word, _ -> when (word) { "tail" -> 3.0; "rail" -> 13.0; else -> null } }
        assertNull(rail(19.0, null))
        assertNull(rail(0.0, scores))
        assertEquals("tail", rail(19.0, scores))
        assertNull(rail(19.0, TypingScores { word, _ -> if (word == "tail") 3.0 else 5.9 }))
        decoder.personal = PersonalWords(model, listOf("rail"), emptyMap())
        assertNull(rail(19.0, scores))
    }

    @Test fun lateScoreReachesSpaceAfterTheStripHasReadTheTaps() {
        val word = TypingWord(decoder, spatial = true)
        var row: TypingScores? = null
        word.reset("The dog wagged its ")
        word.contextScores = { before -> row?.takeIf { before == "The dog wagged its " } }
        for (c in "rail") {
            val p = grid.centres.getValue(c)
            word.letter(c.toString(), p.x + if (c == 'r') 19.0 else 0.0, p.y, grid)
        }
        word.suggestions()
        row = TypingScores { text, _ -> when (text) { "tail" -> 3.0; "rail" -> 13.0; else -> null } }
        assertEquals("tail", word.finish()?.replacement)
    }

    @Test fun misspellingRetainsTheBestDictionaryReadingAsAnAnchor() {
        val options = mutableListOf(SpatialDecoder.Reading("tail", 10.0, 0), SpatialDecoder.Reading("rail", 11.0, 0))
        val scores = TypingScores { word, _ -> if (word == "rail") 1.0 else 15.0 }
        NeuralRanking.taps(scores, model, -1, "taikx", false, null, options, 1.5)
        assertEquals(10.0, options[0].cost, 0.0)
        assertTrue(options[1].cost < options[0].cost)
    }

    @Test fun swipeBoostIsBoundedAndRespectsOwnWords() {
        val scores = TypingScores { word, _ -> if (word == "there") 0.01 else 17.0 }
        fun swipe(gap: Double) = decoder.swipe.ranked(listOf(SwipeDecoder.Candidate("their", 1.0),
            SwipeDecoder.Candidate("there", 1.0 + gap)), "over", scores).first()
        assertEquals("there", swipe(0.1))
        assertEquals("their", swipe(6.0))
        decoder.personal = PersonalWords(model, listOf("their"), emptyMap())
        assertEquals("their", swipe(0.1))
    }

    @Test fun strongContextCanRescueACloseSwipeAgainstAnUnscoredRareWord() {
        val scores = TypingScores { word, _ -> if (word == "really") 3.73 else null }
        fun top(gap: Double, row: TypingScores?, level: SwipeStrength = SwipeStrength.Balanced) = decoder.swipe.ranked(listOf(
            SwipeDecoder.Candidate("tammy", 18.76), SwipeDecoder.Candidate("really", 18.76 + gap)
        ), "not", row, level).first()
        assertEquals("tammy", top(5.01, null))
        assertEquals("really", top(5.01, scores))
        for (level in SwipeStrength.entries) {
            assertEquals("really", top(5.01, scores, level))
            assertEquals("tammy", top(10.0, scores, level))
        }
        assertEquals("tammy", top(6.0, scores, SwipeStrength.Light))
        assertEquals("really", top(6.0, scores, SwipeStrength.Balanced))
        assertEquals("tammy", top(7.5, scores, SwipeStrength.Balanced))
        assertEquals("really", top(7.5, scores, SwipeStrength.Strong))
        assertEquals("tammy", top(5.01, TypingScores { _, _ -> null }))
        decoder.personal = PersonalWords(model, listOf("tammy"), emptyMap())
        assertEquals("tammy", top(5.01, scores))
    }

    @Test fun contactCandidatesAreLimitedToPersonContextsAndKeepSpelling() {
        val contacts = SwipeContacts.from(sequenceOf(
            "Tammy" to "Bennett", "Zoë" to "O’Neil", "Mavika" to "Jones",
            "123-456" to null, "a@b.org" to null))
        val names = contacts.forText("I'll call ")
        assertEquals("Tammy", names["tammy"])
        assertEquals("Zoë", names["zoe"])
        assertEquals("O’Neil", names["oneil"])
        assertEquals(6, names.size)
        assertEquals(names, contacts.forText("Thanks, "))
        assertEquals(mapOf("oneil" to "O’Neil"), contacts.forText("I met Zoë "))
        for (text in listOf("It seems like it’s not ", "I really ", "recall ", "Call\n", "I met Zoë yesterday")) {
            assertTrue(text, contacts.forText(text).isEmpty())
        }
        fun read(name: String, reader: SwipeReader): List<String> {
            reader.prepare(false, "call")
            val xs = name.map { grid.centres.getValue(it).x }.toDoubleArray()
            val ys = name.map { grid.centres.getValue(it).y }.toDoubleArray()
            val matches = reader.decode(xs, ys, null, name.length, grid, "call", 16)
            return reader.ranked(matches.candidates, "call", null)
        }
        val reader = SwipeReader(decoder, names)
        assertEquals("Tammy", read("tamy", reader).first())
        assertEquals("Mavika", read("mavika", reader).first())
        assertFalse(read("mavika", decoder.swipe).contains("Mavika"))
    }

    @Test fun acceptsOnlyOrdinaryProse() {
        fun allowed(type: Int, options: Int = 0) = FieldTyping.of(type, options).allowsContext(type)
        val text = InputType.TYPE_CLASS_TEXT
        assertTrue(allowed(text))
        assertTrue(allowed(text or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE))
        assertFalse(allowed(text, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING))
        assertFalse(allowed(InputType.TYPE_NULL))
        assertFalse(allowed(InputType.TYPE_CLASS_NUMBER))
        for (flag in listOf(InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE))
            assertFalse(allowed(text or flag))
    }

    @Test fun newFieldCannotReuseEvenIdenticalInFlightText() {
        val loads = AtomicInteger()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val context = NeuralContext {
            val generation = loads.incrementAndGet()
            NeuralContext.Predictor {
                started.countDown()
                release.await(3, TimeUnit.SECONDS)
                TypingScores { _, _ -> generation.toDouble() }
            }
        }
        try {
            context.prefetch("line ")
            assertTrue(started.await(3, TimeUnit.SECONDS))
            context.clear()
            context.prefetch("previous\nline ")
            assertNull(context.lookup("line"))
            release.countDown()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (context.lookup("line") == null && System.nanoTime() < deadline) Thread.sleep(5)
            assertEquals(2.0, context.lookup("line")?.cost("test", 0.0))
            assertNull(context.lookup("other"))
            context.clear()
            assertNull(context.lookup("line"))
        } finally { release.countDown(); context.close() }
    }

    @Test fun findX9UltraUsesTheMeasuredWinnerForEachWorkload() {
        val profile = EnglishProfile(TypingBenchmark.wins(3.6, 4.2), TypingBenchmark.wins(14.0, 10.7))
        assertEquals(EnglishProfile(), profile)
        assertFalse(profile.parallel(1))
        assertFalse(profile.parallel(3))
        assertTrue(profile.parallel(4))
        assertTrue(profile.parallel(32))
        assertFalse(TypingBenchmark.wins(3.6, 3.5))
        assertTrue(TypingBenchmark.wins(3.6, 2.9))
    }

    @Test fun onlyEnglishOnEliteGenFiveUsesTheFastPath() {
        assertTrue(TypingNetwork.supportsElite("en", "SM8850-AC"))
        assertTrue(TypingNetwork.supportsElite("en", "Snapdragon 8 Elite Gen 5"))
        assertFalse(TypingNetwork.supportsElite("en", "SM8750"))
        assertFalse(TypingNetwork.supportsElite("fr", "SM8850"))
        assertFalse(TypingNetwork.supportsElite("en", "unknown"))
    }

    @Test fun layoutChangeDropsReadyScores() {
        val context = NeuralContext { language ->
            NeuralContext.Predictor { TypingScores { _, _ -> if (language == "en") 1.0 else 2.0 } }
        }
        try {
            context.forLanguage("en").prefetch("same")
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (context.lookup("same") == null && System.nanoTime() < deadline) Thread.sleep(5)
            assertEquals(1.0, context.lookup("same")?.cost("test", 0.0))
            assertNull(context.forLanguage("fr").lookup("same"))
        } finally { context.close() }
    }

    @Test fun liveReadsOnlySpatialEnglishAndProtectsPersonalWords() {
        val scores = TypingScores { spelling, _ -> if (spelling == "the") 0.1 else 16.0 }
        val word = tap("In ", "yhe")
        assertEquals("the", word.liveReading(scores))
        decoder.personal = PersonalWords(model, listOf("yhe"), emptyMap())
        assertNull(word.liveReading(scores))
        assertNull(tap("In ", "lol").liveReading(scores))
        assertNull(tap("In ", "the").liveReading(scores))
    }

    @Test fun repairUsesOwnTapsAndJointEvidence() {
        val word = tap("I saw a ", "rail")
        word.finish()
        word.reset("I saw a rail ")
        for (c in "wagging") {
            val point = grid.centres.getValue(c)
            word.letter(c.toString(), point.x, point.y, grid)
        }
        val repair = checkNotNull(word.repair())
        fun evidence(margin: Double) = NeuralContext.Predictor { prefix ->
            TypingScores { _, _ -> if (prefix.endsWith("rail")) 1.0 + margin else 1.0 }
        }
        assertNull(repair.choose(evidence(5.4)))
        // Only 'tail' gets sufficient evidence, never a free-form rewrite.
        assertEquals("tail", repair.choose(NeuralContext.Predictor { prefix ->
            TypingScores { _, _ -> if (prefix.endsWith("tail")) 1.0 else 19.0 }
        }))
    }

    @Test fun boundaryObserverDoesNotRunAnotherPredictionForACacheHit() {
        val count = AtomicInteger()
        val done = CountDownLatch(2)
        val context = NeuralContext { NeuralContext.Predictor {
            count.incrementAndGet()
            TypingScores { _, _ -> 3.0 }
        } }.forLanguage("en")
        try {
            context.prefetch("Hello ")
            context.atBoundary("Hello ") { _, _ ->
                done.countDown()
                context.atBoundary("Hello ") { _, _ -> done.countDown() }
            }
            assertTrue(done.await(3, TimeUnit.SECONDS))
            assertEquals(1, count.get())
        } finally { context.close() }
    }

    @Test fun speechWarmupRunsOffThreadOnceAndNeverPublishesASuggestion() {
        val caller = Thread.currentThread()
        val loads = AtomicInteger()
        val passes = AtomicInteger()
        val context = NeuralContext { language ->
            assertNotSame(caller, Thread.currentThread())
            assertEquals("en", language)
            loads.incrementAndGet()
            NeuralContext.Predictor { text ->
                assertEquals("I want to", text)
                passes.incrementAndGet()
                TypingScores { _, _ -> 1.0 }
            }
        }.forLanguage("en")
        try {
            repeat(2) { checkNotNull(context.prepareSpeech()).get(3, TimeUnit.SECONDS) }
            assertEquals(1, loads.get())
            assertEquals(1, passes.get())
            assertNull(context.lookup("I want to"))
            context.clear()
            checkNotNull(context.prepareSpeech()).get(3, TimeUnit.SECONDS)
            assertEquals(2, loads.get())
            assertEquals(2, passes.get())
        } finally { context.close() }
        assertNull(context.prepareSpeech())
    }

    @Test fun failedWarmupLeavesTypingAvailable() {
        val loads = AtomicInteger()
        val context = NeuralContext {
            if (loads.incrementAndGet() == 1) throw UnsatisfiedLinkError("test")
            NeuralContext.Predictor { TypingScores { _, _ -> 2.0 } }
        }.forLanguage("en")
        try {
            val first = checkNotNull(context.prepareSpeech())
            val failure = runCatching { first.get(3, TimeUnit.SECONDS) }.exceptionOrNull()
            assertTrue(failure?.cause is UnsatisfiedLinkError)
            context.prefetch("Hello")
            checkNotNull(context.prepareSpeech()).get(3, TimeUnit.SECONDS)
            assertNotNull(context.lookup("Hello"))
            assertEquals(2, loads.get())
        } finally { context.close() }
    }

    @Test fun speechReusesEnglishTypingWithoutChangingItsRowOrLayout() {
        val loads = mutableListOf<String>()
        val context = NeuralContext { language ->
            loads.add(language)
            NeuralContext.Predictor { TypingScores { _, _ -> 1.0 } }
        }
        try {
            for (language in listOf("en", "fr")) {
                context.forLanguage(language).prefetch("Hello")
                checkNotNull(context.prepareSpeech()).get(3, TimeUnit.SECONDS)
                val row = checkNotNull(context.lookup("Hello"))
                checkNotNull(context.prepareSpeech()).get(3, TimeUnit.SECONDS)
                assertSame(row, context.forLanguage(language).lookup("Hello"))
            }
            assertEquals(listOf("en", "fr", "en"), loads)
        } finally { context.close() }
    }

    @Test fun releasedTokenizer() {
        assumeTrue(assets.isDirectory)
        val tokenizer = TypingTokens(File(assets, "tokens.bin").inputStream())
        assertArrayEquals(intArrayOf(0, 44, 2618, 328, 1010), tokenizer.encode("I want to go"))
        assertArrayEquals(tokenizer.encode("I'm café"), tokenizer.encode("I’m cafe\u0301"))
        assertEquals(32, tokenizer.encode("hello ".repeat(100)).size)
        assertFalse(tokenizer.encode("<|end_of_text|>").drop(1).any { it < 4 })
    }

    /** Host JNI smoke test. The APK's ARM64 library cannot run in the build host's JVM. */
    @Test fun releasedWeights() {
        val library = System.getProperty("hex.typing.library")
        assumeTrue(library != null)
        System.load(library)
        val tokens = TypingTokens(File(assets, "tokens.bin").inputStream())
        val weights = File(assets, "weights.bin").inputStream().channel.use {
            it.map(FileChannel.MapMode.READ_ONLY, 0, it.size())
        }
        val cached = TypingNetwork(weights, tokens)
        val elite = TypingNetwork(weights, tokens, useElite = true)
        val prefix = "Make the GIF keyboard use whatever the GBoard keyboard is using for"
        assertTrue(elite.prefersSpelling(prefix, "gifts", "GIFs") { false })
        assertFalse(elite.prefersSpelling("I made a GIF and bought birthday", "gifts", "GIFs") { false })
        assertFalse(elite.prefersSpelling(prefix, "gifts", "GIFs") { true })
        assertTrue(elite.prefersSpelling("This is much faster", "then", "than") { false })
        assertFalse(elite.prefersSpelling("This is much faster", "than", "then") { false })
        val row = cached.predict("I want to")
        val next = row.nextWords(model, "to", false)
        assertTrue(next.toString(), next.size >= 3)
        assertTrue(next.all { model.index(it) >= 0 && row.cost(it, model.unigramCost(model.index(it))) != null })
        val word = tap("", "i")
        assertEquals(next.take(3), word.predictions("I want to ", false, next).map { it.lowercase() })
        assertEquals(word.predictions(""), word.predictions("", neural = next))
        // Replay an ambiguous gesture on an English QWERTY grid. A much
        // clearer path for the name must continue to win in the same context.
        val sentence = "It seems like it’s not"
        val strip = tap("$sentence ", "really").strip(ranking = cached.predict(sentence))
        assertEquals(3, strip.size)
        assertTrue(strip.toString(), strip.any { it.text == "ready" })
        val dog = tap("The dog wagged its ", "rail")
        assertEquals("tail", dog.strip(ranking = cached.predict("The dog wagged its")).first().text)
        assertNotNull(cached.predict("").cost("hello", 0.0))
        decoder.swipe.prepare(false)
        for (mix in listOf(0.8, 1.0)) {
            val xs = doubleArrayOf(3 + mix, 2 - mix, 0.5, 8.5 - mix, 5.0).map { it * 40 }.toDoubleArray()
            val ys = doubleArrayOf(0.0, mix * 0.5, 1.0, 1 + mix, 0.0).map { it * 56 }.toDoubleArray()
            val matches = decoder.swipe.decode(xs, ys, null, xs.size, grid, "not", 16).candidates
            assertEquals("tammy", matches.first().text)
            for (engine in listOf(cached, elite)) {
                val scores = engine.predict(sentence)
                for (level in SwipeStrength.entries) {
                    val ranked = decoder.swipe.ranked(matches, "not", scores, level)
                    assertEquals(level.name, if (mix == 0.8) "really" else "tammy", ranked.first())
                }
            }
        }
        for (key in listOf("I", "I want", "I want to", "I want to go", "I want", "The dog wagged its",
            "I will meet you over", "They live with", "hello ".repeat(40))) {
            val row = cached.predict(key)
            val fresh = TypingNetwork(weights, tokens).predict(key)
            val accelerated = elite.predict(key)
            assertTrue(elite.accelerated)
            for (word in listOf("the", "there", "their", "to", "tail", "rail")) {
                assertEquals(fresh.cost(word, 0.0)!!, row.cost(word, 0.0)!!, 0.001)
                assertEquals(fresh.cost(word, 0.0)!!, accelerated.cost(word, 0.0)!!, 0.1)
            }
            if (key == "The dog wagged its") {
                assertEquals("tail", rail(19.0, row))
                assertEquals("tail", rail(19.0, accelerated))
                assertNull(rail(0.0, accelerated))
            }
            if (key == "I will meet you over" || key == "They live with") {
                val choices = listOf(SwipeDecoder.Candidate("their", 1.0), SwipeDecoder.Candidate("there", 1.1))
                for (scores in listOf(row, accelerated)) {
                    assertEquals(if (key.endsWith("over")) "there" else "their",
                        decoder.swipe.ranked(choices, key.substringAfterLast(' '), scores).first())
                }
            }
        }
    }

}
