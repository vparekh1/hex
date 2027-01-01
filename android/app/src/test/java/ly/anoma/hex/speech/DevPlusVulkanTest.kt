package ly.anoma.hex.speech

import org.junit.Assert.*
import org.junit.Test

class DevPlusVulkanTest {
    @Test fun reportStageAndKeepTheFullFiveMinuteBudget() {
        assertEquals(300_000L, VulkanCheck.BUDGET_MS)
        assertNull(VulkanCheck.failure { text, _ -> text })
        assertEquals("Intelligent produced no output", VulkanCheck.failure { _, _ -> null })
        assertEquals("Rambler changed the fixed test sentence",
            VulkanCheck.failure { text, ramble -> if (ramble) "Ottawa." else text })
    }

    @Test fun requireBothKnownResults() {
        val modes = mutableListOf<Boolean>()
        assertTrue(VulkanCheck.passes { text, ramble -> modes.add(ramble); text })
        assertEquals(listOf(false, true), modes)
        assertFalse(VulkanCheck.passes { _, _ -> null })
        assertFalse(VulkanCheck.passes { text, ramble -> if (ramble) "Ottawa." else text })
        assertFalse(VulkanCheck.passes { text, _ -> text.replace("not ", "") })
        assertFalse(VulkanCheck.passes { text, _ -> text.replace("2:30", "3:30") })
        assertFalse(VulkanCheck.passes { _, _ -> "UTOUTOগ্রUTOUTO" })
    }

    @Test fun fullSectionUsesProductionPromptsAndChecksTheRewrite() {
        val sample = QwenBenchmark.samples.first().text
        val requests = mutableListOf<Boolean>()
        assertNull(VulkanCheck.section { data, prepare ->
            requests += prepare
            if (prepare) {
                assertEquals(TranscriptGuard.prefix(true), data.decodeToString())
                "2"
            } else {
                assertArrayEquals(TranscriptGuard.prompt(sample, true), data)
                sample
            }
        })
        assertEquals(listOf(true, false), requests)
        assertNotNull(VulkanCheck.section { _, _ -> null })
        assertNotNull(VulkanCheck.section { _, prepare -> if (prepare) "1" else null })
        assertNotNull(VulkanCheck.section { _, prepare -> if (prepare) "1" else sample.replace("2:30", "3:30") })
    }

    @Test fun gpuFailureRetriesTheSameSectionOnCpuOnce() {
        val text = "We should meet today. We should meet today."
        val calls = mutableListOf<Boolean>()
        val reports = mutableListOf<String>()
        val failures = mutableListOf<String>()
        val result = QwenRewrite.run(text, CleanupMode.Rambler, true, { false }, { vulkan ->
            calls += vulkan
            if (vulkan) QwenRewrite.Attempt(issue = "GPU disconnected")
            else QwenRewrite.Attempt("We should meet today.")
        }, { failures += it }, { reports += it })
        assertEquals(listOf(true, false), calls)
        assertEquals(listOf("GPU disconnected"), failures)
        assertEquals("We should meet today.", result)
        assertTrue(reports.last().contains("CPU rewrote"))
    }

    @Test fun guardAndCancellationAlsoApplyToRecovery() {
        var calls = 0
        var stop = false
        fun run() = QwenRewrite.run("Do not send it.", CleanupMode.Intelligent, true, { stop }, { gpu ->
            calls++
            if (gpu) QwenRewrite.Attempt(issue = "Deadline") else QwenRewrite.Attempt("Do send it.")
        }, { }, { })
        assertNull(run())
        assertEquals(2, calls)
        assertNull(QwenRewrite.run("Do not send it.", CleanupMode.Intelligent, true, { stop }, {
            stop = true
            QwenRewrite.Attempt()
        }, { fail("Cancellation must not change the backend") }, {}))
        assertNull(run())
        assertEquals(2, calls)
    }

    @Test fun unchangedTextIsReportedWithoutAnotherPass() {
        val message = "Do not send it."
        var status = ""
        assertEquals(message, QwenRewrite.run(message, CleanupMode.Intelligent, true, { false }, { gpu ->
            assertTrue(gpu)
            QwenRewrite.Attempt(message)
        }, { fail() }, { status = it }))
        assertTrue(status.contains("unchanged"))
    }
}
