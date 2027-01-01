package ly.anoma.hex.speech

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class DevPlusCpuTest {
    @Test fun measuresTailSeparatelyFromTotalWork() {
        assertEquals(10, QwenBenchmark.samples.size)
        var clock = 0L
        var section = 0
        val result = QwenBenchmark.measure(500, { false }, {}, { clock }) { _, prepare ->
            clock += if (prepare) 500 else 2000
            if (prepare) "1" else when (val i = section++) {
                in 0..9 -> QwenBenchmark.samples[i].text.also { assertEquals(70, it.split(' ').size) }
                else -> VulkanCheck.cases[i - 10].first
            }
        }
        assertTrue(result, result.contains("5 min · 2.0 s"))
        assertTrue(result.contains("Rambler work 25.0 s"))
        assertTrue(result.contains("700 → 700 words"))
        assertTrue(result.contains("10/10 passed"))
        assertTrue(result.contains("2/2 exact"))
    }

    @Test fun timeoutsAndUnsafeResponsesAreNotSuccessfulRewrites() {
        var clock = 0L
        val result = QwenBenchmark.measure(0, { false }, {}, { clock }) { _, prepare ->
            clock += if (prepare) 200 else 12000
            if (prepare) "1" else null
        }
        assertTrue(result, result.contains("0/10 accepted · 10 fallbacks"))
        assertTrue(result.contains("5 min · 12.0 s (fallback)"))
        assertTrue(result.contains("0/2 exact"))
    }

    @Test fun cancelStopsBeforeAnotherNativeCall() {
        var stopped = false
        assertThrows(CancellationException::class.java) {
            QwenBenchmark.measure(100, { stopped }, {}, { 0 }) { _, _ ->
                assertFalse(stopped)
                stopped = true
                "1"
            }
        }
    }

    private fun simulate(
        prompts: MutableList<Pair<Boolean, String>> = mutableListOf(),
        decodeMs: Long = 2000,
        loadMs: Long = 500,
        reject: Int? = null
    ): QwenBenchmark.Report {
        var clock = 0L
        var section = 0
        return QwenBenchmark.rambler(loadMs, { false }, {}, { clock }) { prompt, prepare ->
            prompts += prepare to prompt.decodeToString()
            clock += if (prepare) 500 else decodeMs
            if (prepare) "1" else {
                val item = QwenBenchmark.samples[section++]
                if (section == reject) "Yes, sure!" else item.text
            }
        }
    }

    @Test fun comparesTheSamePromptsAtAllThreeStreamingBoundaries() {
        val cpuInputs = mutableListOf<Pair<Boolean, String>>()
        val gpuInputs = mutableListOf<Pair<Boolean, String>>()
        val cpu = simulate(cpuInputs)
        val gpu = simulate(gpuInputs, decodeMs = 800)
        assertEquals(cpuInputs, gpuInputs)
        assertEquals(20, cpuInputs.size)
        QwenBenchmark.samples.forEachIndexed { i, item ->
            assertEquals(true to TranscriptGuard.prefix(true), cpuInputs[2 * i])
            assertEquals(false to TranscriptGuard.prompt(item.text, true).decodeToString(), cpuInputs[2 * i + 1])
        }
        val result = QwenBenchmark.compare(cpu, gpu)
        for (minutes in listOf(2, 3, 5)) {
            assertTrue(result, result.contains("$minutes min · CPU 2.0 s · Vulkan 0.8 s\nVulkan saves 1.2 s"))
        }
        assertTrue(result.contains("Rambler work 13.0 s"))
        assertTrue(QwenBenchmark.compare(gpu, cpu).contains("CPU saves 1.2 s"))
        assertTrue(QwenBenchmark.compare(cpu, cpu).contains("Within 0.1 s"))
    }

    @Test fun startupBacklogDropsOutOnceTheWorkerCatchesUp() {
        val report = simulate(loadMs = 120000)
        assertEquals(listOf(10000L, 2000L, 2000L), report.waits.map { it.ms })
    }

    @Test fun aFailedSectionSuppressesSpeedClaimsForEveryAffectedDuration() {
        val cpu = simulate()
        val gpu = simulate(decodeMs = 500, reject = 5)
        assertEquals(listOf(0, 1, 1), gpu.waits.map { it.fallbacks })
        val result = QwenBenchmark.compare(cpu, gpu)
        assertEquals(1, result.lines().count { "Vulkan saves" in it })
        assertEquals(2, result.lines().count { "Skipped comparison" in it })
        val late = simulate(decodeMs = 12001)
        assertEquals(0, late.accepted)
        assertFalse(QwenBenchmark.compare(late, cpu).contains("saves"))
    }
}
