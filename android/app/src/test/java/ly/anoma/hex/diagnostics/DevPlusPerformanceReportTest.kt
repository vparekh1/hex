package ly.anoma.hex.diagnostics

import java.io.File
import ly.anoma.hex.typing.*
import org.junit.Assert.*
import org.junit.Test

class DevPlusPerformanceReportTest {
    @Test fun reportComparesRealDictionariesAndRunsBothRepairPaths() {
        val model = TypingModel.file(File("src/main/assets/typing/en.hextm"), "en")
        val emoji = File("src/main/assets/" + EmojiSearch.ASSET).useLines { EmojiSearch.parse(it) }
        val report = listOf(
            TypingPerformance.report(model) { false },
            PerformanceReport.taps(model) { false },
            PerformanceReport.swipes(model, { false }, System::nanoTime),
            PerformanceReport.contacts(model) { false },
            PerformanceReport.previews(emoji) { false }
        ).joinToString("\n")
        assertFalse(report, "MISMATCH" in report)
        assertEquals(report, 9, report.lines().count { "exact incl." in it })
        assertTrue("cancelled" in PersonalPerformance.report(model) { true })
        var polls = 0
        assertTrue("cancelled" in TypingPerformance.report(model) { ++polls >= 3 })
        val predictor = NeuralContext.Predictor { TypingScores { _, _ -> null } }
        val result = PerformanceReport.repairs(model, predictor, { false }, System::nanoTime)
        assertTrue(result, "24 → 8" in result && "matched 8/8" in result)

        val index = checkNotNull(model.tapIndex)
        for (id in 0 until model.words) {
            var node = 0
            for (i in 0 until model.length(id)) {
                node = (index.child(node, model.byte(id, i)) ushr 32).toInt()
                check(node > 0) { "Missing edge at word $id, letter $i" }
            }
            assertEquals(id, index.word(node))
        }
        val decoder = SpatialDecoder(model)
        val names = SwipeContacts.from(sequenceOf("Alice" to "Smith"))
        val first = names.reader(decoder, names.forText("call "), "call", false)
        assertSame(first, names.reader(decoder, names.forText("text "), "text", false))
        assertNotSame(first, names.reader(decoder, names.forText("call Alice "), "Alice", false))
        assertNotSame(first, names.reader(decoder, names.forText("call "), "call", true))
    }
}
