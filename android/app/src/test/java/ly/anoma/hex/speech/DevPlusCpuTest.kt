package ly.anoma.hex.speech

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class DevPlusCpuTest {
    @Test fun measuresTailSeparatelyFromTotalWork() {
        assertEquals(10, QwenCpuBenchmark.samples.size)
        var clock = 0L
        var section = 0
        val result = QwenCpuBenchmark.measure(500, { false }, {}, { clock }) { _, prepare ->
            clock += if (prepare) 500 else 2000
            if (prepare) "1" else when (val i = section++) {
                in 0..9 -> QwenCpuBenchmark.samples[i].text.also { assertEquals(70, it.split(' ').size) }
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
        val result = QwenCpuBenchmark.measure(0, { false }, {}, { clock }) { _, prepare ->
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
            QwenCpuBenchmark.measure(100, { stopped }, {}, { 0 }) { _, _ ->
                assertFalse(stopped)
                stopped = true
                "1"
            }
        }
    }
}
