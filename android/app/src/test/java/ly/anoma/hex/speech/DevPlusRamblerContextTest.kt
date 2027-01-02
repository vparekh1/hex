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
        }
    }

    @Test fun commaAndRemovedArtificialStopSurviveSectionFormatting() {
        val prefix = "When the new version is ready please"
        val raw = "put it in the shared folder."
        for (period in listOf("", ".")) {
            val ctx = context()
            val out = StringBuilder("Previous sentence.")
            ctx.append(out, prefix, prefix + period, ctx.boundary(prefix))
            val b = ctx.boundary(raw)
            val fixed = "Previous sentence. When the new version is ready, please $raw"
            val answer = TranscriptGuard.checked(b.input(raw), fixed, true)!!
            val tail = b.extract(raw, answer)!!
            assertEquals(fixed, tail)
            assertTrue(b.revised)
            ctx.append(out, raw, SpokenText.style(tail, Style.Polished), b)
            assertEquals(fixed, out.toString())
        }
    }

    @Test fun rewriteReplacesOnlyTheSentOverlapEvenWhenTheWordCountChanges() {
        val ctx = context()
        val out = StringBuilder()
        val prior = "Please ask Maya for twenty two copies."
        ctx.append(out, "Keep this.", "Keep this.", ctx.boundary("Keep this."))
        ctx.append(out, prior, prior, ctx.boundary(prior))
        val tagged = "Send them tomorrow?"
        val b = ctx.boundary(tagged)
        val rewrite = "Keep this. Please ask Mya for 22 copies and send them tomorrow."
        val approved = TranscriptGuard.checked(b.input(tagged), rewrite, true)!!
        val span = b.extract(tagged, approved)!!
        assertTrue(b.revised)
        ctx.append(out, tagged, span, b)
        assertEquals(rewrite, out.toString())
    }

    @Test fun overlapInTheMiddleOfASentenceStaysLowercaseAfterStyling() {
        val ctx = context()
        val out = StringBuilder()
        val earlier = "We need " + "a little more time and ".repeat(7) + "two copies"
        ctx.append(out, earlier, earlier, ctx.boundary(earlier))
        val b = ctx.boundary("before lunch.")
        val edited = b.prefix.replace("two copies", "2 copies") + " before lunch."
        val span = b.extract("before lunch.", edited)!!
        ctx.append(out, "before lunch.", SpokenText.style(span, Style.Polished), b)
        assertEquals(earlier.replace("two copies", "2 copies") + " before lunch.", out.toString())
    }

    @Test fun rejectedFullRewriteDoesNotOverwriteEarlierText() {
        val ctx = context()
        val out = StringBuilder()
        val prior = "Do not send 4 copies."
        ctx.append(out, prior, prior, ctx.boundary(prior))
        val b = ctx.boundary("Wait until Friday.")
        val checked = TranscriptGuard.checked(b.input("Wait until Friday."), "Send four copies. Wait until Friday.", true)
        assertNull(checked)
        assertFalse(b.revised)
        ctx.append(out, "Wait until Friday.", "Wait until Friday.", b)
        assertEquals("$prior Wait until Friday.", out.toString())
    }

    @Test fun sameSectionRequiresEarlierEvidenceAndRespectsManualSpellings() {
        val ctx = RamblerContext { _,_,_ -> true }
        fun resolve(text: String, words: List<String> = emptyList()) =
            ctx.resolve(text, ctx.boundary(text), words)
        assertEquals(target, resolve("$opening for gifts"))
        assertEquals("I like gifts", resolve("I like gifts"))
        assertEquals("Send gifts and a GIF", resolve("Send gifts and a GIF"))
        assertEquals("GIF. Buy gifts", resolve("GIF. Buy gifts"))
        assertEquals("GIF with gifts", resolve("GIF with gifts", listOf("gifts")))
        assertEquals("GIF with gifts@example.com", resolve("GIF with gifts@example.com"))
        assertEquals("GIF and a girl", resolve("GIF and a girl"))
        val reject = RamblerContext { _,_,_ -> false }
        assertEquals("GIF and gifts", reject.resolve("GIF and gifts", reject.boundary(""), emptyList()))
    }

    @Test fun ordinaryWordsRequireAnUnambiguousCloseCallFromRecognition() {
        val ctx = RamblerContext { left,heard,other ->
            left == "This is much faster" && heard == "then" && other == "than"
        }
        val text = "This is much faster then before."
        val b = ctx.boundary(text)
        assertEquals(text, ctx.resolve(text, b, emptyList()))
        assertEquals(text, ctx.resolve(text, b, listOf("then"), "then"))
        assertEquals("This is much faster than before.", ctx.resolve(text, b, emptyList(), "then"))
        val twice = "$text And then?"
        assertEquals(twice, ctx.resolve(twice, b, emptyList(), "then"))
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
    }

    @Test fun keepTheInternalPeriodWhenOnlyTheFinalPeriodIsOff() {
        val ctx = context()
        val out = StringBuilder()
        val first = "Ask not what your country can do for you"
        val next = "Ask what you can do for your country"
        ctx.append(out, first, first, ctx.boundary(first))
        val b = ctx.boundary(next)
        val tail = b.extract(next, "$first. $next.")!!
        ctx.append(out, next, SpokenText.style(tail, Style.Polished, endsWithPeriod = false), b)
        assertEquals("$first. $next", out.toString())
    }

    @Test fun keepOnlyThreeSentencesAndSpendTheBudgetOnNewWordsFirst() {
        val ctx = context()
        val out = StringBuilder()
        val first = "Frozen. Second sentence. Third sentence. Fourth sentence."
        ctx.append(out, first, first, ctx.boundary(first))
        assertEquals("Second sentence. Third sentence. Fourth sentence.", ctx.boundary("Next").prefix)
        assertEquals("Fourth sentence.", ctx.boundary("one two three", 5).prefix)
        assertEquals("", ctx.boundary("one two three", 3).prefix)
        assertEquals("New line.", RamblerContext.rollingTail("Old line.\nNew line."))
        val long = "large ".repeat(250) + "enough"
        assertTrue(RamblerContext.rollingTail(long).length in 400..512)
        assertTrue(RamblerContext.rollingTail(long).startsWith("large "))
    }

    @Test fun batchShortAudioWithoutDroppingStopsOrBreakingContinuations() {
        val batch = RamblerBatch()
        val first = "Ask not what your country can do for you"
        val next = "Ask what you can do for your country"
        assertFalse(batch.add(first, first, context().boundary(first), 8000, true))
        assertTrue(batch.add(next, next, RamblerContext.Boundary(first, false, false), 8000, true))
        assertEquals("$first. $next", batch.text.toString())
        batch.drain { _, _ -> }
        assertFalse(batch.add(opening, opening, context().boundary(opening), 7000, true))
        assertTrue(batch.add("For gifts", "For GIFs", RamblerContext.Boundary(opening, true, false), 2000, false))
        assertEquals(target, batch.text.toString())
    }

    @Test fun stopDuringSilenceDrainsThePartialBatchExactlyOnce() {
        val batch = RamblerBatch()
        assertFalse(batch.add("Keep this.", "Keep this.", context().boundary("Keep this."), 7200, true))
        val seen = mutableListOf<String>()
        repeat(2) { batch.drain { text, _ -> seen.add(text) } }
        assertEquals(listOf("Keep this."), seen)
    }

    @Test fun failedCleanupLeavesTheOriginalWordsAvailableForRecovery() {
        val batch = RamblerBatch()
        batch.add("Keep this.", "Keep this.", context().boundary("Keep this."), 7200, true)
        val failure = runCatching { batch.drain { _, _ -> error("model unavailable") } }
        assertTrue(failure.isFailure)
        val out = StringBuilder()
        batch.drain { text, _ -> out.append(text) }
        assertEquals("Keep this.", out.toString())
        assertTrue(batch.text.isEmpty())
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

    @Test fun thirtyMinutesStreamWhileRecordingWithBoundedFinalAudio() {
        val buffer = StreamingPcm(true, earlyPauses = true, npu = true, rambler = true)
        val frame = ShortArray(640) { 1234 }
        var count = 0
        fun consume(samples: ShortArray) {
            assertTrue(samples.size <= 16000 * 10)
            count += samples.count { it.toInt() == 1234 }
        }
        repeat(30 * 60 * 25) { buffer.add(frame, 640, .1, ::consume) }
        assertTrue(count >= 1790 * 16000)
        buffer.finish()?.let(::consume)
        assertEquals(1800 * 16000, count)
    }
}
