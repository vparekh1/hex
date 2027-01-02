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
    private companion object {
        val model by lazy { TypingModel.file(File("src/main/assets/typing/en.hextm"), "en") }
        val assets = File("src/debug/assets/typing-lm")
        val tokens by lazy { File(assets, "tokens.bin").inputStream().use { TypingTokens(it) } }
        val grid = KeyGrid(listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").flatMapIndexed { row, letters ->
            letters.mapIndexed { i, c -> c to KeyPoint(40.0 * i + 20.0 * row, 56.0 * row) }
        }.toMap(), 40.0, 56.0)
    }
    private val decoder by lazy { SpatialDecoder(model) }

    private fun rail(offset: Double, scores: TypingScores?): String? {
        val taps = "rail".map {
            val p = grid.centres.getValue(it)
            decoder.score(grid, p.x + if (it == 'r') offset else 0.0, p.y)
        }
        return decoder.decide("rail", taps, model.context("its"), false, context = scores).replace
    }

    private fun tap(before: String, text: String, firstOffset: Double = 0.0) = TypingWord(decoder, spatial = true).also { word ->
        word.reset(before)
        for ((index, letter) in text.withIndex()) {
            val point = grid.centres.getValue(letter)
            word.letter(letter.toString(), point.x + if (index == 0) firstOffset else 0.0, point.y, grid)
        }
    }

    @Test fun stripRankingOffersAlternativesButKeepsTheSpaceDecision() {
        for ((typed, expected) in listOf("rail" to Suggestion("tail", Suggestion.Kind.Word),
            "jrllo" to Suggestion("hello", Suggestion.Kind.Fix))) {
            val word = tap(if (typed == "rail") "The dog wagged its " else "", typed)
            val next = word.predictions("The dog wagged its rail ")
            val fix = expected.text.takeIf { expected.kind == Suggestion.Kind.Fix }
            assertEquals(typed, fix, word.replacement())
            val scores = TypingScores { spelling, _ ->
                if (fix != null) { if (spelling == fix) 15.0 else 1.0 }
                else if (spelling == "tail") 1.0 else 12.0
            }
            val slots = word.strip(ranking = scores)
            assertEquals(typed, expected, Suggestion.place(slots)[1])
            if (fix == null) {
                assertEquals(3, slots.map { it.text.lowercase() }.distinct().size)
                assertTrue(slots.none { it.kind == Suggestion.Kind.Next })
                assertNull(word.replacement())
                assertEquals(next, word.predictions("The dog wagged its rail "))
            } else assertEquals(fix, word.finish()?.replacement)
        }
    }

    @Test fun androidRemovalRestoresCorrectionWithoutExposingOtherWords() {
        val typo = DictionaryEntry(17L, "Jrllo", "en_US")
        val apostrophe = DictionaryEntry(42L, "O'Neil", null)
        val personal = PersonalWords(model, listOf("jrllo", "O'Neil", "Zorbex"),
            mapOf("brb" to "be right back"), mapOf("jrllo" to typo, "o'neil" to apostrophe))
        assertEquals(typo, personal.removable("JRLLO"))
        assertEquals(apostrophe, personal.removable("O’Neil"))
        for (other in listOf("jrll", "jrllo!", "Zorbex", "hello", "brb", "be right back"))
            assertNull(other, personal.removable(other))
        decoder.personal = personal
        val word = tap("Say ", "jrllo")
        val scores = TypingScores { _, _ -> 3.0 }
        val slots = word.strip(ranking = scores)
        assertEquals(Suggestion("jrllo", Suggestion.Kind.Typed), slots.first())
        assertNull(word.replacement())
        decoder.personal = PersonalWords(model, emptyList(), emptyMap())
        assertEquals("hello", word.replacement())
    }

    @Test fun realWordNeedsBothTouchAndContextEvenWhenScoresArriveAfterTheStrip() {
        val scores = TypingScores { word, _ -> when (word) { "tail" -> 3.0; "rail" -> 13.0; else -> null } }
        assertNull(rail(19.0, null))
        assertNull(rail(0.0, scores))
        assertEquals("tail", rail(19.0, scores))
        assertNull(rail(19.0, TypingScores { word, _ -> if (word == "tail") 3.0 else 5.9 }))
        val word = tap("The dog wagged its ", "rail", firstOffset = 19.0)
        var row: TypingScores? = null
        word.contextScores = { before -> row?.takeIf { before == "The dog wagged its " } }
        word.suggestions()
        row = scores
        assertEquals("tail", word.finish()?.replacement)
        decoder.personal = PersonalWords(model, listOf("rail"), emptyMap())
        assertNull(rail(19.0, scores))
    }

    @Test fun misspellingRetainsTheBestDictionaryReadingAsAnAnchor() {
        val options = mutableListOf(SpatialDecoder.Reading("tail", 10.0, 0), SpatialDecoder.Reading("rail", 11.0, 0))
        val scores = TypingScores { word, _ -> if (word == "rail") 1.0 else 15.0 }
        NeuralRanking.taps(scores, model, -1, "taikx", false, null, options, 1.5)
        assertEquals(10.0, options[0].cost, 0.0)
        assertTrue(options[1].cost < options[0].cost)
    }

    @Test fun swipeContextRespectsStrengthGeometryAndPersonalWords() {
        for ((leader, rival) in listOf("their" to "there", "tammy" to "really")) {
            val rare = leader == "tammy"
            val cost = if (rare) 18.76 else 1.0
            val scores = TypingScores { word, _ -> when {
                word == rival -> if (rare) 3.73 else 0.01
                rare -> null
                else -> 17.0
            } }
            fun top(gap: Double, level: SwipeStrength = SwipeStrength.Balanced, row: TypingScores? = scores) =
                decoder.swipe.ranked(listOf(SwipeDecoder.Candidate(leader, cost), SwipeDecoder.Candidate(rival, cost + gap)),
                    if (rare) "not" else "over", row, level).first()
            val close = if (rare) 5.01 else 0.1
            assertEquals(rival, top(close))
            assertEquals(leader, top(if (rare) 10.0 else 6.0))
            if (rare) {
                assertEquals(leader, top(close, row = null))
                assertEquals(leader, top(close, row = TypingScores { _, _ -> null }))
                for ((strength, lastWin, firstLoss) in listOf(
                    Triple(SwipeStrength.Light, close, 6.0), Triple(SwipeStrength.Balanced, 6.0, 7.5),
                    Triple(SwipeStrength.Strong, 7.5, 10.0))) {
                    for (gap in setOf(close, lastWin, firstLoss, 10.0))
                        assertEquals("$strength gap $gap", if (gap <= lastWin) rival else leader, top(gap, strength))
                }
            }
            decoder.personal = PersonalWords(model, listOf(leader), emptyMap())
            assertEquals(leader, top(close))
            decoder.personal = null
        }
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

        // A contact spelling stays reachable when neural alternatives are deduplicated.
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
            NeuralRanking.alternatives(scores, model, pool) { names[it.lowercase()] == it })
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

    @Test fun eliteFastPathRequiresEligibleHardwareLanguageAndWorkload() {
        val profile = EnglishProfile(TypingBenchmark.wins(3.6, 4.2), TypingBenchmark.wins(14.0, 10.7))
        assertEquals(EnglishProfile(), profile)
        assertFalse(profile.parallel(1))
        assertFalse(profile.parallel(3))
        assertTrue(profile.parallel(4))
        assertTrue(profile.parallel(32))
        assertFalse(TypingBenchmark.wins(3.6, 3.5))
        assertTrue(TypingBenchmark.wins(3.6, 2.9))
        assertTrue(TypingNetwork.supportsElite("en", "SM8850-AC"))
        assertTrue(TypingNetwork.supportsElite("en", "Snapdragon 8 Elite Gen 5"))
        assertFalse(TypingNetwork.supportsElite("en", "SM8750"))
        assertFalse(TypingNetwork.supportsElite("fr", "SM8850"))
        assertFalse(TypingNetwork.supportsElite("en", "unknown"))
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

    @Test fun boundaryCacheServesObserversOnceAndIsScopedToLineAndLayout() {
        val count = AtomicInteger()
        val context = NeuralContext { NeuralContext.Predictor {
            count.incrementAndGet()
            TypingScores { _, _ -> 1.0 }
        } }.forLanguage("en")
        try {
            context.prefetch("previous line\n", alternatives = true)
            val first = CountDownLatch(1)
            context.atBoundary("") { _, _ -> first.countDown() }
            assertTrue(first.await(3, TimeUnit.SECONDS))
            assertNotNull(context.lookup("", alternatives = true))
            assertNull(context.lookup(""))
            context.clear()
            assertNull(context.lookup("", alternatives = true))

            val done = CountDownLatch(2)
            context.prefetch("Hello ")
            context.atBoundary("Hello ") { _, _ ->
                done.countDown()
                context.atBoundary("Hello ") { _, _ -> done.countDown() }
            }
            assertTrue(done.await(3, TimeUnit.SECONDS))
            assertEquals(2, count.get())
            assertEquals(1.0, context.lookup("Hello")?.cost("test", 0.0))
            assertNull(context.forLanguage("fr").lookup("Hello"))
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

    @Test fun speechWarmupReusesEnglishAndPreservesTypingAcrossLoadFailureAndLayoutChange() {
        val loads = mutableListOf<String>()
        val context = NeuralContext { language ->
            loads.add(language)
            if (loads.size == 1) throw UnsatisfiedLinkError("test")
            NeuralContext.Predictor { TypingScores { _, _ -> 1.0 } }
        }.forLanguage("en")
        try {
            fun prepare() = checkNotNull(context.prepareSpeech()).get(3, TimeUnit.SECONDS)
            val failure = runCatching { prepare() }.exceptionOrNull()
            assertTrue(failure?.cause is UnsatisfiedLinkError)
            for (language in listOf("en", "fr")) {
                context.forLanguage(language).prefetch("Hello")
                prepare()
                val row = checkNotNull(context.lookup("Hello"))
                prepare()
                assertSame(language, row, context.forLanguage(language).lookup("Hello"))
            }
            assertEquals(listOf("en", "en", "fr", "en"), loads)
        } finally { context.close() }
    }

    @Test fun releasedTokenizer() {
        assumeTrue(assets.isDirectory)
        assertArrayEquals(intArrayOf(0, 44, 2618, 328, 1010), tokens.encode("I want to go"))
        assertArrayEquals(tokens.encode("I'm café"), tokens.encode("I’m cafe\u0301"))
        assertEquals(32, tokens.encode("hello ".repeat(100)).size)
        assertFalse(tokens.encode("<|end_of_text|>").drop(1).any { it < 4 })
    }

    /** Host JNI smoke test. The APK's ARM64 library cannot run in the build host's JVM. */
    @Test fun releasedWeights() {
        val library = System.getProperty("hex.typing.library")
        assumeTrue(library != null)
        System.load(requireNotNull(library))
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
