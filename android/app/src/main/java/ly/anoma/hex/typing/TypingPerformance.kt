package ly.anoma.hex.typing

import java.util.Locale

/** Runs off the IME thread on an isolated English model. No editor or learned data. */
internal object TypingPerformance {
    private const val PASSES = 5

    fun report(model: TypingModel, cancelled: () -> Boolean): String {
        if (cancelled()) return "Typing comparison cancelled"
        val words = ("can you send me the address for dinner tonight i will be there in about " +
            "twenty minutes please call when you get home we should meet at the station " +
            "after work tomorrow morning thank you for checking on the package").split(' ')
        val ids = words.map(model::index)
        val taps = words.flatMap { word -> word.indices.map { word.take(it) } }
        val prefixes = words.flatMapIndexed { i, word ->
            (1..minOf(3, word.length)).map { word.take(it) to ids.getOrElse(i - 1) { -1 } }
        }
        val lines = mutableListOf("English typing • warm median of $PASSES batches • scan → indexed")
        // Reproduce the old single-entry cache only for this fixed synthetic input.
        var last: Pair<String, DoubleArray?>? = null
        fun original(prefix: String): DoubleArray? {
            if (prefix.isEmpty()) return model.scanContinuations(prefix)
            last?.let { if (it.first == prefix) return it.second }
            return model.scanContinuations(prefix).also { last = prefix to it }
        }
        lines += compare("Tap continuations", taps.size, cancelled,
            { original(taps[it]) }, { model.continuations(taps[it]) }) { a, b -> a.contentEquals(b) }
        if (cancelled()) return "Typing comparison cancelled"
        lines += compare("Next-word rows", ids.size, cancelled,
            { model.scanNextWords(ids[it], false, false) }, { model.nextWords(ids[it], false, false) }) { a, b -> a == b }
        if (cancelled()) return "Typing comparison cancelled"
        lines += compare("Short completions", prefixes.size, cancelled,
            { model.scanCompletionsAfter(prefixes[it].first, prefixes[it].second, false) },
            { model.completionsAfter(prefixes[it].first, prefixes[it].second, false) }) { a, b -> a.contentEquals(b) }
        return lines.joinToString("\n")
    }

    internal fun <T> compare(name: String, size: Int, cancelled: () -> Boolean,
                            scan: (Int) -> T, indexed: (Int) -> T, cpuTime: (() -> Long)? = null, same: (T, T) -> Boolean): String {
        val reference = ArrayList<T>(size)
        val actual = ArrayList<T>(size)
        val old = LongArray(PASSES)
        val new = LongArray(PASSES)
        val cpu = LongArray(2)
        fun batch(output: ArrayList<T>, run: (Int) -> T, timed: Boolean): Long {
            output.clear()
            val tick = cpuTime?.invoke()
            val start = System.nanoTime()
            for (i in 0 until size) {
                if (i % 8 == 0 && cancelled()) return -1L
                output.add(run(i))
            }
            val time = System.nanoTime() - start
            if (timed && tick != null) {
                val used = cpuTime() - tick
                if (used > 0) cpu[if (output === reference) 0 else 1] += used
            }
            return time
        }
        // Untimed warm-up, then alternate order. Compare complete outputs outside the timers.
        var matched = 0
        for (pass in -1 until PASSES) {
            val first = pass % 2 == 0
            val a = if (first) batch(reference, scan, pass >= 0) else batch(actual, indexed, pass >= 0)
            if (a < 0) return "$name cancelled"
            val b = if (first) batch(actual, indexed, pass >= 0) else batch(reference, scan, pass >= 0)
            if (b < 0) return "$name cancelled"
            for (i in 0 until size) if (same(reference[i], actual[i])) matched++
            if (pass >= 0) {
                old[pass] = if (first) a else b
                new[pass] = if (first) b else a
            }
        }
        val baseline = old.sorted()[PASSES / 2]
        val current = new.sorted()[PASSES / 2]
        val checked = size * (PASSES + 1)
        val ratio = if (matched != checked) "MISMATCH" else if (current <= 0L) "below timer resolution"
            else String.format(Locale.ROOT, "%.2f×", baseline.toDouble() / current)
        val work = if (cpu.all { it > 0 }) String.format(Locale.ROOT,
            "\n  Worker CPU total %.2f → %.2f ms over %d batches", cpu[0] / 1e6, cpu[1] / 1e6, PASSES) else ""
        return String.format(Locale.ROOT, "%s (%d/batch) %.3f → %.3f ms · %s · %d/%d exact incl. warm-up",
            name, size, baseline / 1e6, current / 1e6, ratio, matched, checked) + work
    }
}
