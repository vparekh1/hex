package ly.anoma.hex.speech

import org.junit.Assert.*
import org.junit.Test

class DevPlusS1PrefixTest {
    @Test fun onlyCompleteAlternatingPairsReportTimingAndAgreementWithoutWarmupOrText() {
        val prefix = TranscriptGuard.prefill().decodeToString()
        val old = prefix.removeSuffix("\n")
        assertNotEquals(old, prefix)
        val order = listOf(old, prefix, prefix, old)
        for (failAt in listOf(0, 3, null)) {
            var ms = 0L
            var requests = 0
            var preparations = 0
            val report = S1PrefixCheck.report("CPU", { false }, { ms }) { bytes, prepare ->
                val fixed = order[requests] == prefix
                when {
                    prepare -> {
                        assertEquals(order[requests], bytes.decodeToString())
                        preparations++
                        ms += if (fixed) 12 else 10
                        if (requests == failAt) S1Rewrite.Attempt(issue = "failed") else S1Rewrite.Attempt("1")
                    }
                    preparations == 0 -> {
                        ms += 500
                        S1Rewrite.Attempt("Warm-up")
                    }
                    else -> {
                        val input = VulkanCheck.cases[requests / 2].first
                        assertArrayEquals(TranscriptGuard.prompt(input), bytes)
                        requests++
                        ms += if (fixed) 70 else 125
                        S1Rewrite.Attempt(input)
                    }
                }
            }
            assertEquals("failAt=$failAt", failAt ?: 4, requests)
            assertEquals("failAt=$failAt", if (failAt == null) 4 else failAt + 1, preparations)
            for ((input, _) in VulkanCheck.cases) assertFalse(report.contains(input))
            if (failAt == null) {
                assertTrue(report, "Preparation 10 → 12 ms" in report)
                assertTrue(report, "after prefill 125 → 70 ms" in report)
                assertTrue(report, "Outputs matched 2/2 · accepted 2/2 → 2/2" in report)
            } else {
                assertTrue(report, "Preparation failed" in report)
                assertFalse(report, "after prefill" in report)
            }
        }
    }
}
