package ly.anoma.hex.speech

import ly.anoma.hex.diagnostics.RamblerLengths
import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest
import java.util.concurrent.CancellationException

class DevPlusRamblerLengthsTest {
    @Test fun pinnedTokenCountsApplyOnlyToTheseExactPrompts() {
        val hashes = mapOf(
            2 to "90646df53824319fc7e03679efa38bfb658f5588283f6f70122551ccc64b593e",
            3 to "0cadcd94b4175c6f350d740a97878050d90f978f7bfb5cd7136cb193e35900d2",
            5 to "5993fe3f681eda8f131eddd4c411440c41dc58ba9670954f7cdbd094e3aefd67"
        )
        assertEquals(mapOf(2 to 387, 3 to 536, 5 to 835), RamblerLengths.promptTokens)
        for ((minutes, hash) in hashes) {
            val text = RamblerLengths.transcript(minutes)
            assertEquals(minutes * 140, text.split(' ').size)
            val bytes = MessageDigest.getInstance("SHA-256").digest(TranscriptGuard.prompt(text))
            assertEquals(hash, bytes.joinToString("") { "%02x".format(it.toInt() and 255) })
            assertFalse(RamblerLengths.quality(minutes, text).passed)
            val clean = TranscriptGuard.checked(text, text, true)!!
            assertTrue(RamblerLengths.quality(minutes, clean).passed)
            assertFalse(RamblerLengths.quality(minutes, clean.replace("Anika", "Anna")).passed)
            assertFalse(RamblerLengths.quality(minutes, clean.replace("Let me know today.", "")).passed)
            assertFalse(RamblerLengths.quality(minutes, clean.replace("do not send", "send")).passed)
            assertFalse(RamblerLengths.quality(minutes, clean.replace(S1Benchmark.samples[1].text, "Friday")).passed)
        }
    }

    private fun input(bytes: ByteArray) = bytes.decodeToString()
        .substringAfter("[Context: general]\n").substringBefore("<|im_end|>")

    @Test fun streamedWorkOverlapsSpeechWhileWholeWaitsForStop() {
        var clock = 0L
        var calls = 0
        val result = RamblerLengths.compare({ false }, {}, { clock }) { bytes, prepare ->
            clock += if (prepare) 10 else 200
            if (!prepare && ++calls > 20) {
                val minutes = listOf(2, 3, 5)[calls - 21]
                assertEquals(RamblerLengths.transcript(minutes), input(bytes))
                clock += minutes * 200
            }
            S1Rewrite.Attempt(if (prepare) "1" else input(bytes))
        }
        assertEquals(23, calls)
        assertEquals(listOf(8, 12, 20), result.streaming.map { it.parts })
        assertTrue(result.streaming.all { it.waitMs == 200L && it.workMs == it.parts * 210L })
        assertEquals(listOf(600L, 800L, 1200L), result.whole.map { it.waitMs })
        assertTrue((result.streaming + result.whole).all { it.passed })
        val report = result.report("CPU")
        assertTrue(report.contains("Largest whole input passing checks · 5 min (700 words)"))
        assertTrue(report.contains("Whole · 3 min (420 words)"))
    }

    @Test fun backlogAndFallbacksAreNeverCountedAsFastSuccess() {
        var clock = 0L
        val result = RamblerLengths.compare({ false }, {}, { clock }) { bytes, prepare ->
            val text = input(bytes)
            when {
                prepare -> {
                    clock += 5000
                    S1Rewrite.Attempt("1")
                }
                text == RamblerLengths.transcript(2) -> S1Rewrite.Attempt("Bad rewrite")
                text == RamblerLengths.transcript(3) -> S1Rewrite.Attempt()
                text == RamblerLengths.transcript(5) -> {
                    clock += 12_000
                    S1Rewrite.Attempt(issue = "CPU timed out after 12 s.")
                }
                else -> {
                    clock += 11000
                    if (clock == 16000L) S1Rewrite.Attempt() else S1Rewrite.Attempt(text)
                }
            }
        }
        assertEquals(18_000L, result.streaming.first().waitMs)
        assertTrue(result.streaming.all { it.failures == 1 && !it.passed })
        assertEquals(listOf("rewrite rejected", "no complete model output", "timed out"), result.whole.map { it.issues.keys.single() })
        assertTrue(result.report("CPU").contains("Largest whole input passing checks · none"))
    }

    @Test fun editingACommittedPrefixIsReportedSeparately() {
        var calls = 0
        val result = RamblerLengths.compare({ false }, {}, { 0L }) { bytes, prepare ->
            val text = input(bytes)
            S1Rewrite.Attempt(when {
                prepare -> "1"
                ++calls == 2 -> text.replace("yesterday but. I", "yesterday, but I")
                calls == 6 -> text.replaceFirstChar { if (it.isLowerCase()) it.uppercaseChar() else it.lowercaseChar() }
                calls == 19 -> null
                else -> text
            })
        }
        assertEquals(2, result.streaming.first().overlapEdits)
        assertEquals(0, result.streaming.first().failures)
        assertEquals(1, result.streaming.last().failures)
        assertTrue(result.report("CPU").contains("2 edits to earlier text"))
        assertTrue(result.report("CPU").contains("1 no complete model output"))
    }

    @Test fun windowReportTimesAllFiveSizesAndRejectsFastDetailLoss() {
        var clock = 0L
        val counts = mutableListOf<Int>()
        val report = RamblerLengths.windows("NPU", { false }, {}, { clock }) { bytes, prepare ->
            if (prepare) {
                clock += 100
                S1Rewrite.Attempt("1")
            } else {
                val text = input(bytes)
                val n = text.split(' ').size
                counts.add(n)
                clock += n * 4
                S1Rewrite.Attempt(if (n == 105) text.replace("Anika", "Anna") else text)
            }
        }
        assertEquals(listOf(35, 70, 105, 140, 210).flatMap { List(3) { _ -> it } }, counts)
        assertTrue(report, "Median 140 ms" in report && "detail missed" in report)
        assertTrue(report, "Longest passing all three under 450 ms · 30 s" in report)
    }

    @Test fun windowsDoNotCreditIncompleteRuns() {
        val report = RamblerLengths.windows("CPU", { false }, {}, { 0L }) { _, prepare ->
            if (prepare) S1Rewrite.Attempt("1") else S1Rewrite.Attempt(issue = "CPU timed out")
        }
        assertTrue("timed out" in report && "Median" !in report && "450 ms · none" in report)
    }

    @Test(expected = CancellationException::class)
    fun cancellationStopsBeforeNextCall() {
        var stop = false
        RamblerLengths.compare({ stop }, {}, { 0L }) { _, prepare ->
            assertTrue(prepare)
            stop = true
            S1Rewrite.Attempt("1")
        }
    }
}
