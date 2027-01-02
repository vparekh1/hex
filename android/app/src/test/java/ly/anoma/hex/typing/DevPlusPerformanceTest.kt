package ly.anoma.hex.typing

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class DevPlusPerformanceTest {
    private val model by lazy { TypingModel.file(File("src/main/assets/typing/en.hextm"), "en") }

    @Test fun cachedCompletionsEqualFullScanIncludingPairPromotionsAndTies() {
        val m = model
        for (prefix in listOf("t", "re", "the", "s", "he", "fu", "you", "z", "xyz")) {
            val words = (0 until m.words).filter { i ->
                m.length(i) in prefix.length + 1..prefix.length + 8 &&
                    prefix.indices.all { m.byte(i, it) == m.code(prefix[it]) }
            }
            for (swears in listOf(false, true)) for (before in listOf("", "in", "the", "a", "of", "to", "you", "a")) {
                val prev = m.context(before)
                val sorted = words.filterNot { m.neverSuggest.blocks(it, swears, prev) }.map { i ->
                    val uni = m.frequencyCost(i)
                    val pair = m.pairCost(prev, i)
                    val cost = if (pair < 0) uni + 7 else minOf(uni + 7, (pair * 8).toInt())
                    i to (256 * cost + uni)
                }.sortedBy { it.second }.take(2)
                assertArrayEquals("$before $prefix $swears", sorted.map { it.first }.toIntArray(),
                    m.completionsAfter(prefix, prev, swears))
            }
        }
    }

    @Test fun repairReusesOnlyTheLastTwoCompletedBoundariesWithinTheSameField() {
        val calls = AtomicInteger()
        val context = NeuralContext {
            NeuralContext.Predictor {
                val id = calls.incrementAndGet()
                TypingScores { _, _ -> id.toDouble() }
            }
        }.forLanguage("en")
        fun boundary(value: String, vararg queries: String): List<Double?> {
            val result = mutableListOf<Double?>()
            val done = CountDownLatch(1)
            context.prefetch(value)
            context.atBoundary(value) { _, predictor ->
                for (query in queries) result.add(predictor.predict(query).cost("test", 0.0))
                done.countDown()
            }
            assertTrue(done.await(3, TimeUnit.SECONDS))
            return result
        }
        try {
            boundary("The dog ")
            boundary("The dog wagged ")
            assertEquals(listOf(1.0, 2.0, 4.0), boundary("The dog wagged its ",
                "The dog", "The dog wagged", "The dog wanted"))
            assertEquals(4, calls.get())
            assertEquals(listOf(5.0), boundary("The dog wagged its ", "The dog wanted"))
            context.clear()
            assertNull(context.lookup("The dog wagged its"))
            assertEquals(listOf(7.0, 8.0), boundary("The dog wagged its ", "The dog", "The dog wagged"))
        } finally { context.close() }
    }

    @Test fun searchKeepsCatalogOrderAndBoostsWithoutDuplicateMatches() {
        val s = EmojiSearch.parse(sequenceOf("A\tred heart|heart happy", "B\tred heart|hearts", "C\tred apple|fruit"))
        assertEquals(listOf("A", "B"), s.search("he r"))
        assertEquals(listOf("B", "A"), s.search("héart") { if (it == "B") 1f else 0f })
        assertEquals(listOf("A", "B", "C"), s.search("r"))
        assertEquals(listOf("C"), s.search("apple red"))
        assertTrue(s.search("pink").isEmpty())
    }
}
