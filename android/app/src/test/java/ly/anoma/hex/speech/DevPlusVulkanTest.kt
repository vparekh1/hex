package ly.anoma.hex.speech

import org.junit.Assert.*
import org.junit.Test

class DevPlusVulkanTest {
    @Test fun probeRequiresBothExactAnswersAndNamesTheFailedStage() {
        assertEquals(300_000L, VulkanCheck.BUDGET_MS)
        val modes = mutableListOf<Boolean>()
        fun probe(expected: String?, answer: (String, Boolean) -> String?) {
            assertEquals(expected, VulkanCheck.failure(answer))
            assertEquals(expected == null, VulkanCheck.passes(answer))
        }
        assertNull(VulkanCheck.failure { text, _ -> text })
        assertTrue(VulkanCheck.passes { text, ramble -> modes.add(ramble); text })
        assertEquals(listOf(false, true), modes)
        probe("Intelligent produced no output") { _, _ -> null }
        probe("Rambler changed the fixed test sentence") { text, ramble -> if (ramble) "Ottawa." else text }
        probe("Intelligent changed the fixed test sentence") { text, _ -> text.replace("not ", "") }
        probe("Intelligent changed the fixed test sentence") { text, _ -> text.replace("2:30", "3:30") }
        probe("Intelligent changed the fixed test sentence") { _, _ -> "UTOUTOগ্রUTOUTO" }
    }

    @Test fun fullSectionUsesProductionPromptsAndChecksTheRewrite() {
        val sample = S1Benchmark.samples.first().text
        val requests = mutableListOf<Boolean>()
        assertNull(VulkanCheck.section { data, prepare ->
            requests += prepare
            if (prepare) {
                assertEquals(TranscriptGuard.prefill().decodeToString(), data.decodeToString())
                "2"
            } else {
                assertArrayEquals(TranscriptGuard.prompt(sample), data)
                sample
            }
        })
        assertEquals(listOf(true, false), requests)
        assertNotNull(VulkanCheck.section { _, _ -> null })
        assertNotNull(VulkanCheck.section { _, prepare -> if (prepare) "1" else null })
        assertNotNull(VulkanCheck.section { _, prepare -> if (prepare) "1" else sample.replace("2:30", "3:30") })
    }

    @Test fun rewriteRetriesOnlyFailedGpuCallsAndValidatesCpuRecovery() {
        val message = "Do not send it."
        val repeated = "We should meet today. We should meet today."
        data class Case(val input: String, val gpu: String?, val cpu: String?, val expected: String?, val status: String)
        for (case in listOf(
            Case(message, message, null, message, "unchanged"),
            Case(repeated, null, "We should meet today.", "We should meet today.", "CPU rewrote"),
            Case(message, null, "Do send it.", null, "failed validation")
        )) {
            val calls = mutableListOf<Boolean>()
            val failures = mutableListOf<String>()
            var status = ""
            val mode = if (case.input == repeated) CleanupMode.Rambler else CleanupMode.Intelligent
            val result = S1Rewrite.run(case.input, mode, true, { false }, { gpu ->
                calls += gpu
                if (gpu && case.gpu == null) S1Rewrite.Attempt(issue = "GPU disconnected")
                else S1Rewrite.Attempt(if (gpu) case.gpu else case.cpu)
            }, { failures += it }, { status = it })
            assertEquals(case.status, case.expected, result)
            assertEquals(case.status, if (case.gpu == null) listOf(true, false) else listOf(true), calls)
            assertEquals(case.status, if (case.gpu == null) listOf("GPU disconnected") else emptyList(), failures)
            assertTrue(status, case.status in status)
        }
        var stopped = false
        var calls = 0
        repeat(2) {
            assertNull(S1Rewrite.run(message, CleanupMode.Intelligent, true, { stopped }, {
                calls++
                stopped = true
                S1Rewrite.Attempt()
            }, { fail("Cancellation must not change the backend") }, {}))
        }
        assertEquals(1, calls)
    }
}
