package ly.anoma.hex.speech

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class DevPlusCpuTest {
    @Test fun measureSeparatesTailAndWorkAndDoesNotCreditTimeouts() {
        assertEquals(10, S1Benchmark.samples.size)
        for (timeout in listOf(false, true)) {
            var clock = 0L
            var section = 0
            val prepMs = if (timeout) 200L else 500L
            val rewriteMs = if (timeout) 12000L else 2000L
            val result = S1Benchmark.measure(if (timeout) 0 else 500, { false }, {}, { clock }) { _, prepare ->
                clock += if (prepare) prepMs else rewriteMs
                when {
                    prepare -> "1"
                    timeout -> null
                    section < 10 -> S1Benchmark.samples[section++].text.also { assertEquals(70, it.split(' ').size) }
                    else -> VulkanCheck.cases[section++ - 10].first
                }
            }
            val expected = if (timeout) listOf("0/10 accepted · 10 fallbacks", "5 min · 12.0 s (fallback)", "0/2 exact")
                else listOf("5 min · 2.0 s", "Rambler work 25.0 s", "700 → 700 words", "10/10 passed", "2/2 exact")
            for (part in expected) assertTrue("Missing $part in $result", part in result)
        }
    }

    @Test fun benchmarksStopAtCancellationDuringPreparation() {
        var stopped = false
        fun prepare(preparing: Boolean): String {
            assertTrue(preparing)
            assertFalse(stopped)
            stopped = true
            return "1"
        }
        assertThrows("CPU", CancellationException::class.java) {
            S1Benchmark.measure(100, { stopped }, {}, { 0 }) { _, prep -> prepare(prep) }
        }
        stopped = false
        assertThrows("Rambler", CancellationException::class.java) {
            ly.anoma.hex.diagnostics.RamblerLengths.compare({ stopped }, {}, { 0L }) { _, prep ->
                S1Rewrite.Attempt(prepare(prep))
            }
        }
        var calls = 0
        assertThrows("Prefix check", CancellationException::class.java) {
            S1PrefixCheck.report("CPU", { calls > 0 }, { 0L }) { _, _ ->
                assertEquals(0, calls++)
                S1Rewrite.Attempt("Ready")
            }
        }
    }

    private fun simulate(
        prompts: MutableList<Pair<Boolean, String>> = mutableListOf(),
        decodeMs: Long = 2000,
        loadMs: Long = 500,
        reject: Int? = null
    ): S1Benchmark.Report {
        var clock = 0L
        var section = 0
        return S1Benchmark.rambler(loadMs, { false }, {}, { clock }) { prompt, prepare ->
            prompts += prepare to prompt.decodeToString()
            clock += if (prepare) 500 else decodeMs
            if (prepare) "1" else {
                val item = S1Benchmark.samples[section++]
                if (section == reject) "Yes, sure!" else item.text
            }
        }
    }

    @Test fun comparesVerifiedEnginesAtAllThreeStreamingBoundaries() {
        val cpuInputs = mutableListOf<Pair<Boolean, String>>()
        val gpuInputs = mutableListOf<Pair<Boolean, String>>()
        val cpu = simulate(cpuInputs)
        val gpu = simulate(gpuInputs, decodeMs = 800)
        assertEquals(cpuInputs, gpuInputs)
        assertEquals(20, cpuInputs.size)
        S1Benchmark.samples.forEachIndexed { i, item ->
            assertEquals(true to TranscriptGuard.prefill().decodeToString(), cpuInputs[2 * i])
            assertEquals(false to TranscriptGuard.prompt(item.text).decodeToString(), cpuInputs[2 * i + 1])
        }
        val result = S1Benchmark.compare(cpu, gpu)
        for (minutes in listOf(2, 3, 5)) {
            assertTrue(result, result.contains("$minutes min · CPU 2.0 s · Vulkan 0.8 s\nVulkan saves 1.2 s"))
        }
        assertTrue(result.contains("Rambler work 13.0 s"))
        assertTrue(S1Benchmark.compare(gpu, cpu).contains("CPU saves 1.2 s"))
        assertTrue(S1Benchmark.compare(cpu, cpu).contains("Within 0.1 s"))

        val backlog = simulate(loadMs = 120000)
        assertEquals(listOf(10000L, 2000L, 2000L), backlog.waits.map { it.ms })
        val failed = simulate(decodeMs = 500, reject = 5)
        assertEquals(listOf(0, 1, 1), failed.waits.map { it.fallbacks })
        val lines = S1Benchmark.compare(cpu, failed).lines()
        assertEquals(1, lines.count { "Vulkan saves" in it })
        assertEquals(2, lines.count { "Skipped comparison" in it })
        val late = simulate(decodeMs = 12001)
        assertEquals(0, late.accepted)
        assertFalse(S1Benchmark.compare(late, cpu).contains("saves"))

        // Compare each verified engine against the same CPU run.
        for (engine in S1Engine.entries) {
            assertEquals(engine, S1Engine.verified(engine.profile("A"), "A"))
            assertEquals(S1Engine.Cpu, S1Engine.verified(engine.profile("A"), "B"))
        }
        assertEquals(S1Engine.Cpu, S1Engine.verified("llama-1.3.0-s1-q6-v1/A", "A"))
        val accelerated = simulate(decodeMs = 500)
        for (label in listOf("Hexagon NPU", "Vulkan fast")) {
            val result = S1Benchmark.compare(cpu, accelerated, label)
            assertTrue(result, result.contains("$label saves 1.5 s"))
            assertTrue(result, result.contains("$label · 10/10"))
        }
    }

    @Test fun tuningUsesBothPassesAndRefusesBadText() {
        val order = mutableListOf<Int>()
        var time = 0L
        fun tune(invalid: Boolean) = S1Benchmark.tune({ false }, {}, { time }, { order.add(it) }) { _, prepare ->
            if (prepare) "1" else {
                time += when (order.last()) {
                    6 -> 900L
                    3 -> 1200L
                    else -> 1000L
                }
                if (invalid && order.last() == 6) "Yes." else S1Benchmark.samples[(order.size - 1) / 3].text
            }
        }
        assertEquals(6, tune(false).best)
        assertEquals(listOf(4, 6, 3, 3, 6, 4), order)
        order.clear()
        assertNull(tune(true).best)
    }
}
