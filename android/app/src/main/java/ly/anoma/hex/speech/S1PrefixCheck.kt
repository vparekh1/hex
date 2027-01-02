package ly.anoma.hex.speech

import java.util.concurrent.CancellationException

/** Compare the former and current preparation boundary with byte-identical full prompts. */
internal object S1PrefixCheck {
    private class Timing {
        var preparation = 0L
        var rewrite = 0L
        var accepted = 0
    }

    fun report(engine: String, cancelled: () -> Boolean, clock: () -> Long,
               run: (ByteArray, Boolean) -> S1Rewrite.Attempt): String {
        val label = "S1-mini · $engine"
        fun pass(data: ByteArray, prepare: Boolean): String? {
            if (cancelled()) throw CancellationException()
            val result = run(data, prepare)
            if (cancelled()) throw CancellationException()
            return result.text?.takeIf { it.isNotBlank() }
        }
        // Exclude model startup, and consume any prepared instructions before timing.
        pass(TranscriptGuard.prompt("Please check the date."), false)
            ?: return "$label · Warm-up failed."
        val fixed = TranscriptGuard.prefill()
        val old = fixed.copyOf(fixed.size - 1)
        val before = Timing()
        val after = Timing()
        var agreed = 0
        val cases = VulkanCheck.cases
        for ((index, sample) in cases.withIndex()) {
            val (input, ramble) = sample
            val prompt = TranscriptGuard.prompt(input)
            var first: String? = null
            // Reverse the order on the second sentence to spread warm-up effects.
            for (timing in if (index % 2 == 0) listOf(before, after) else listOf(after, before)) {
                val start = clock()
                pass(if (timing === before) old else fixed, true)
                    ?: return "$label · Preparation failed."
                val prepared = clock()
                val output = pass(prompt, false) ?: return "$label · Rewrite failed."
                timing.preparation += prepared - start
                timing.rewrite += clock() - prepared
                if (TranscriptGuard.checked(input, output, ramble) != null) timing.accepted++
                if (first == null) first = output else if (first == output) agreed++
            }
        }
        val n = cases.size
        val ratio = if (agreed != n || after.rewrite == 0L) "" else
            java.lang.String.format(java.util.Locale.ROOT, " · %.2f×", before.rewrite.toDouble() / after.rewrite)
        return "$label · Old → fixed prefix · mean of $n short prompts\n" +
            "Preparation ${before.preparation / n} → ${after.preparation / n} ms · " +
            "after prefill ${before.rewrite / n} → ${after.rewrite / n} ms$ratio\n" +
            "Outputs matched $agreed/$n · accepted ${before.accepted}/$n → ${after.accepted}/$n"
    }
}
