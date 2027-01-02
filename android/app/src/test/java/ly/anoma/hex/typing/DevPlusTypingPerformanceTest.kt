package ly.anoma.hex.typing

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class DevPlusTypingPerformanceTest {
    private companion object {
        val model by lazy { TypingModel.file(File("src/main/assets/typing/en.hextm"), "en") }
    }

    @Test fun predictionIndexesMatchReferenceAcrossPrefixesAndPolicyChanges() {
        val m = model
        for (prefix in listOf("", "a", "a?", "a", "th", "the", "ther", "zz", "a'", "x", "th", "a?")) {
            assertTrue(prefix, model.scanContinuations(prefix).contentEquals(model.continuations(prefix)))
        }
        for (before in listOf("the", "you", "in", "at", "of", "what", "a", "unknownword")) {
            val previous = model.context(before)
            for (swears in listOf(false, true, false)) for (fill in listOf(false, true)) {
                assertEquals("$before swears=$swears fill=$fill", model.scanNextWords(previous, swears, fill),
                    model.nextWords(previous, swears, fill))
            }
        }

        // Check the pair promotions and stable tie order against an independent full scan.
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
}
