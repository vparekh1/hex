package ly.anoma.hex.speech

import ly.anoma.hex.diagnostics.RamblerTest
import ly.anoma.hex.diagnostics.lastDictationLines
import org.junit.Assert.*
import org.junit.Test

class DevPlusRamblerContextTest {
    private val opening = "Make the GIF keyboard use whatever the GBoard keyboard is using"
    private val target = "$opening for GIFs"
    private fun context() = RamblerContext { prefix, heard, term ->
        prefix == "$opening for" && heard == "gifts" && term == "GIFs"
    }

    @Test fun splitAtPauseUsesBothSectionsWithoutDuplicatingTheFirst() {
        for (period in listOf(false, true)) {
            val ctx = context()
            val out = StringBuilder()
            val stop = if (period) "." else ""
            ctx.append(out, opening, opening + stop, ctx.boundary(opening))
            val boundary = ctx.boundary("For gifts")
            assertTrue(boundary.join)
            assertEquals("For GIFs", ctx.resolve("For gifts", boundary, emptyList()))
            assertEquals("$target.", boundary.input("For GIFs."))
            assertEquals("for GIFs.", boundary.extract("For GIFs.", "$target."))
            ctx.append(out, "For gifts", "For GIFs$stop", boundary)
            assertEquals(target + stop, out.toString())

            // A final short section must also flush when batched with its opening.
            val batch = RamblerBatch()
            assertFalse(batch.add(opening, opening + stop, context().boundary(opening), 7000, true))
            assertTrue(batch.add("For gifts", "For GIFs", boundary, 2000, false))
            assertEquals(target, batch.text.toString())
        }
    }

    @Test fun overlapRewritesPreserveUnsentWordsAndRestorePunctuationOnlyWhenApproved() {
        fun check(prior: String, next: String, response: String, expected: String, earlier: String = "",
                  stop: String = "", approved: Boolean = true, revised: Boolean = true, finalPeriod: Boolean = true) {
            val ctx = context()
            val out = StringBuilder()
            if (earlier.isNotEmpty()) ctx.append(out, earlier, earlier, ctx.boundary(earlier))
            ctx.append(out, prior, prior + stop, ctx.boundary(prior))
            val b = ctx.boundary(next)
            val label = "response=$response stop=[$stop]"
            val checked = TranscriptGuard.checked(b.input(next), response, true)
            assertEquals(label, approved, checked != null)
            val span = if (checked == null) next else requireNotNull(b.extract(next, checked)) { label }
            assertEquals(label, revised, b.revised)
            if (revised) assertEquals(label, response, span)
            ctx.append(out, next, SpokenText.style(span, Style.Polished, endsWithPeriod = finalPeriod), b)
            assertEquals(label, expected, out.toString())
        }

        check("Ready.", "It's gonna run.", "Ready. It's going to run.", "Ready. It's going to run.", revised = false)
        val raw = "put it in the shared folder."
        val fixed = "Previous sentence. When the new version is ready, please $raw"
        for (stop in listOf("", ".")) {
            check("When the new version is ready please", raw, fixed, fixed, earlier = "Previous sentence.", stop = stop)
        }
        val rewrite = "Keep this. Please ask Mya for 22 copies and send them tomorrow."
        check("Please ask Maya for twenty two copies.", "Send them tomorrow?", rewrite, rewrite, earlier = "Keep this.")
        check("Do not send 4 copies.", "Wait until Friday.", "Send four copies. Wait until Friday.",
            "Do not send 4 copies. Wait until Friday.", approved = false, revised = false)
        val first = "Ask not what your country can do for you"
        val next = "Ask what you can do for your country"
        check(first, next, "$first. $next.", "$first. $next", revised = false, finalPeriod = false)

        // The visible window starts midway through a sentence. Formatting the
        // replacement in isolation must not capitalize that word in the output.
        val earlier = "We need " + "a little more time and ".repeat(7) + "two copies"
        val edited = RamblerContext.rollingTail(earlier).replace("two copies", "2 copies") + " before lunch."
        check(earlier, "before lunch.", edited, earlier.replace("two copies", "2 copies") + " before lunch.")
    }

    @Test fun rankingRequiresPriorTechnicalEvidenceOrOneUnprotectedAcousticTie() {
        fun check(text: String, expected: String = text, protected: List<String> = emptyList(),
                  tie: String? = null, approve: Boolean = true) {
            val ctx = RamblerContext { left, heard, other ->
                approve && (tie == null || (left == "This is much faster" && heard == "then" && other == "than"))
            }
            assertEquals("$text protected=$protected tie=$tie approve=$approve", expected,
                ctx.resolve(text, ctx.boundary(text), protected, tie))
        }
        check("$opening for gifts", target)
        for (text in listOf("I like gifts", "Send gifts and a GIF", "GIF. Buy gifts",
            "GIF with gifts@example.com", "GIF and a girl")) check(text)
        check("GIF with gifts", protected = listOf("gifts"))
        check("GIF and gifts", approve = false)
        val text = "This is much faster then before."
        check(text)
        check(text, protected = listOf("then"), tie = "then")
        check(text, "This is much faster than before.", tie = "then")
        check("$text And then?", tie = "then")
    }

    @Test fun boundariesAllowEditsAndRejectMissingNewText() {
        val ctx = context()
        val out = StringBuilder()
        ctx.append(out, "Done.", "Done", ctx.boundary("Done."))
        assertFalse(ctx.boundary("For tomorrow").join)
        val b = ctx.boundary("Send 4 GIFs")
        assertEquals("Done. Send 4 GIFs.", b.input("Send 4 GIFs."))
        assertEquals("Finished. Send 4 GIFs.", b.extract("Send 4 GIFs.", "Finished. Send 4 GIFs."))
        assertEquals("Send 5 GIFs.", b.extract("Send 4 GIFs.", "Done. Send 5 GIFs."))
        assertNull(b.extract("Send 4 GIFs.", "Done. "))
        ctx.append(out, "this is", "This is", ctx.boundary("this is"))
        for (text in listOf("For example", "Forbes", "India", "FOR", "Anderson", "In fact")) {
            assertFalse(text, ctx.boundary(text).join)
        }
    }

    @Test fun boundedSpokenHintsAreLocalToAnEnglishRecording() {
        val ctx = context()
        val out = StringBuilder()
        ctx.append(out, opening, opening, ctx.boundary(opening))
        val options = SpeechOptions(Style.Polished, DictationLanguage.English, true, false,
            npuEnglish = true, spokenTerms = ctx.terms)
        assertTrue(NpuHints.forSection(options).containsAll(listOf("GIF", "GIFs", "GBoard")))
        assertTrue("GIFs" in options.decoderHints)
        assertTrue(options.recognitionHints.isEmpty())
        assertTrue(options.copy(translate = true).decoderHints.isEmpty())
        assertTrue(NpuHints.forSection(options.copy(spoken = DictationLanguage.French)).isEmpty())
        val long = "the word ".repeat(100)
        ctx.append(out, long, long, ctx.boundary(long))
        assertTrue(ctx.boundary("Next").prefix.length <= RamblerContext.maxContext)
        ctx.reset()
        assertTrue(ctx.terms.isEmpty())
        assertEquals("", ctx.boundary("Next").prefix)

        // A fresh recording starts with a fresh word and sentence budget.
        out.clear()
        val first = "Frozen. Second sentence. Third sentence. Fourth sentence."
        ctx.append(out, first, first, ctx.boundary(first))
        assertEquals("Second sentence. Third sentence. Fourth sentence.", ctx.boundary("Next").prefix)
        assertEquals("Fourth sentence.", ctx.boundary("one two three", 5).prefix)
        assertEquals("", ctx.boundary("one two three", 3).prefix)
        assertEquals("New line.", RamblerContext.rollingTail("Old line.\nNew line."))
        val tail = RamblerContext.rollingTail("large ".repeat(250) + "enough")
        assertTrue(tail.length in 400..512)
        assertTrue(tail.startsWith("large "))
    }

    @Test fun batchDrainsOnceForDurationOrStopAndRetainsWordsForRecovery() {
        val batch = RamblerBatch()
        val first = "Ask not what your country can do for you"
        val next = "Ask what you can do for your country"
        assertFalse(batch.add(first, first, context().boundary(first), 8000, true))
        assertTrue(batch.add(next, next, RamblerContext.Boundary(first, false, false), 8000, true))
        assertEquals("$first. $next", batch.text.toString())
        batch.drain { words, _ -> assertEquals("$first. $next", words) }

        // The same batch can be reused after a successful flush. A failed
        // consumer must leave its partial contents available for one retry.
        for (retry in listOf(false, true)) {
            val text = "Keep this."
            assertFalse(batch.add(text, text, context().boundary(text), 7200, true))
            if (retry) assertThrows(IllegalStateException::class.java) {
                batch.drain { _, _ -> error("model unavailable") }
            }
            val seen = mutableListOf<String>()
            repeat(2) { batch.drain { words, _ -> seen.add(words) } }
            assertEquals("retry=$retry", listOf(text), seen)
            assertTrue(batch.text.isEmpty())
        }
    }

    @Test fun stopUsesOneDeadlineAcrossTheQueue() {
        val second = 1_000_000_000L
        assertFalse(cleanupExpired(0, 100 * second, true))
        assertTrue(cleanupExpired(second, second + 240_000_000L, true))
        assertFalse(cleanupExpired(second, second + 500_000_000L, false))
        assertTrue(cleanupExpired(second, second + 750_000_000L, false))
    }

    @Test fun phoneReportsFastInsertionSeparatelyFromModelCoverage() {
        val report = lastDictationLines(DictationTimes(DictationPlace.Keyboard, 31_000, 30_000,
            ModelAtTick.Loaded, 0, true, 80, 100, 300, 865, 0, null, RanOn.Npu,
            rambler = RamblerStats().apply { sections = 4; accepted = 3 }))
        assertTrue("text inserted 865 ms" in report)
        assertTrue("Rambler used S1-mini for 3 of 4 sections" in report)
    }

    @Test fun labClipUsesRealSectionReleaseTimesAndExactlyOneStop() {
        val events = mutableListOf<Pair<Long, Boolean>>()
        var streamed = 0
        val clip = ShortArray(11 * 16000) { 1000 }
        RamblerTest.split(clip) { samples, instant, more ->
            events += instant to more
            streamed += checkNotNull(samples).size
        }
        assertEquals(listOf(10_000_000_000L to true, 11_000_000_000L to false), events)
        assertEquals(clip.size, streamed)
    }

    @Test fun wholeDraftWaitsForStopUnlessItNeedsAnotherWindow() {
        val batch = RamblerBatch()
        val chunk = List(40) { "word" }.joinToString(" ")
        val edge = context().boundary(chunk)
        repeat(11) { assertFalse(batch.add(chunk, chunk, edge, 12000, true, whole = true)) }
        assertTrue(batch.add(chunk, chunk, edge, 12000, true, whole = true))
        batch.drain { text, _ -> assertEquals(480, text.split(' ').size) }
        assertFalse(batch.add("last", "last", edge, 9000, true, whole = true))
        assertTrue(batch.add("words", "words", edge, 1000, false, whole = true))
        assertEquals("last words", batch.text.toString())
    }

    @Test fun separateAcousticTiesRespectOffsetsPersonalPhrasesAndStop() {
        val ctx = RamblerContext { _, _, _ -> true }
        val text = "More then their sum"
        val edge = ctx.boundary(text)
        assertEquals("More than there some", ctx.resolve(text, edge, emptyList(), "then their sum"))
        assertEquals("More than their sum", ctx.resolve(text, edge, listOf("their sum"), "then their sum"))
        var budget = 1
        assertEquals("More than their sum", ctx.resolve(text, edge, emptyList(), "then their sum") { budget-- > 0 })
    }
}
