package ly.anoma.hex.typing

import java.util.Locale

/** Worker only. The caller supplies a separate English model. No Android dictionary, contacts,
 * imported file, journal or active keyboard decoder is consulted. */
internal object PersonalPerformance {
    private class Samples(private val name: String) {
        private val reference = mutableListOf<Long>()
        private val current = mutableListOf<Long>()

        fun record(currentFirst: Boolean, a: Long, b: Long) {
            reference.add(if (currentFirst) b else a)
            current.add(if (currentFirst) a else b)
        }

        fun summary(): String {
            if (reference.isEmpty()) return "$name skipped (time limit)"
            fun median(times: List<Long>): Double {
                val sorted = times.sorted()
                return (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2e6
            }
            val old = median(reference)
            val new = median(current)
            return String.format(Locale.US, "%s (%d pairs) %.3f → %.3f ms/op, %.2f×",
                name, current.size, old, new, old / new.coerceAtLeast(0.000001))
        }
    }

    private data class Swipe(val setup: Long, val total: Long, val outputs: List<Pair<SwipeDecoder.Reading, List<String>>>)

    fun report(model: TypingModel, cancelled: () -> Boolean): String {
        val start = System.nanoTime()
        fun expired() = System.nanoTime() - start > 2_700_000_000L
        if (cancelled()) return "Personalization cancelled"
        val imports = PersonalWords.Imports(List(5000) { i ->
            // An invertible permutation of four base-26 digits, with a synthetic suffix.
            var code = (i * 7919) % (26 * 26 * 26 * 26)
            buildString {
                repeat(4) { append('a' + code % 26); code /= 26 }
                append("qzix")
            }
        })
        val local = imports.take(300).map { it.replaceFirstChar(Char::uppercaseChar) }
        fun reload(reuse: Boolean) = if (reuse) PersonalWords(model, local, emptyMap(), imports = imports)
            else PersonalWords(model, local + PersonalWords.newTo(model, imports), emptyMap())
        val decoder = SpatialDecoder(model).apply { personal = reload(true) }
        val grid = KeyGrid(buildMap {
            listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").forEachIndexed { row, letters ->
                letters.forEachIndexed { i, c -> put(c, KeyPoint(i * 40.0 + row * 20, row * 56.0)) }
            }
        }, 40.0, 56.0)
        val history = listOf(TypingJournal.Choice("zorbex", 0.9), TypingJournal.Choice("apple", 0.8))
        val paths = listOf("keyboard", "zorbex", imports[500], "working", "message", "tonight", "amazing", "morning")
        val setup = Samples("Swipe setup")
        val swipe = Samples("Setup + 2 previews + final swipe")
        val dictionary = Samples("Dictionary rebuild")
        var checked = 0
        for ((round, path) in paths.withIndex()) {
            if (cancelled()) return "Personalization cancelled"
            if (expired()) break
            val points = path.map { grid.centres.getValue(it) }
            val xs = DoubleArray(path.length) { points[it].x }
            val ys = DoubleArray(path.length) { points[it].y }
            val times = DoubleArray(path.length) { it * 0.075 }
            fun run(reuse: Boolean): Swipe {
                val t = System.nanoTime()
                val reader = SwipeReader(decoder, history = history)
                reader.prepare(false, "hello", reuse)
                val prepared = System.nanoTime()
                val outputs = List(3) { i ->
                    val result = reader.decode(xs, ys, times, maxOf(3, path.length * (i + 1) / 3),
                        grid, "hello", if (i == 2) 8 else 3)
                    result to reader.ranked(result.candidates, "hello")
                }
                return Swipe(prepared - t, System.nanoTime() - t, outputs)
            }
            // Alternate order, omitting the first complete warm-up pair from the medians.
            val first = round % 2 == 0
            val a = run(first)
            if (expired()) break
            if (cancelled()) return "Personalization cancelled"
            val b = run(!first)
            if (a.outputs != b.outputs) return "Personalization FAILED (swipe mismatch)"
            if (round > 0) {
                setup.record(first, a.setup, b.setup)
                swipe.record(first, a.total, b.total)
            }
            if (cancelled()) return "Personalization cancelled"
            if (expired()) break
            val t = System.nanoTime()
            val one = reload(first)
            val mid = System.nanoTime()
            if (expired()) break
            if (cancelled()) return "Personalization cancelled"
            val t2 = System.nanoTime()
            val two = reload(!first)
            val end = System.nanoTime()
            if (one.words != two.words) return "Personalization FAILED (dictionary mismatch)"
            checked++
            if (round > 0) dictionary.record(first, mid - t, end - t2)
        }
        val status = if (checked > 0) "Exact matches in $checked rounds including warm-up" else "Incomplete (time limit)"
        return listOf("Personalization · 5,000 synthetic words, 2 history choices · reference → current medians",
            setup.summary(), swipe.summary(), dictionary.summary(), status).joinToString("\n")
    }
}
