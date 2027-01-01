package ly.anoma.hex.typing

import android.content.Context
import java.util.Locale
import kotlin.math.abs

/** Dev Plus only. Both networks have private KV caches and only see fixed English examples. */
internal object TypingBenchmark {
    fun run(app: Context): String {
        val fast = TypingNetwork.load(app, "en", benchmark = true)
        val base = TypingNetwork.load(app, "en", reference = true)
        return compare(base, fast) { EnglishProfile.save(app, it) }
    }

    // Keep small timing differences on the lower-power single worker.
    fun wins(standard: Double, parallel: Double) = parallel < standard * 0.95

    fun compare(base: TypingNetwork, fast: TypingNetwork, save: (EnglishProfile) -> Unit): String {
        // Run both orders to reduce effects from warmup and CPU frequency changes.
        for ((text, word) in listOf("The dog wagged its" to "tail", "I want to go" to "to",
            "I will meet you over" to "there", "They live with" to "their")) {
            val expected = base.predict(text).cost(word, 0.0)
            val actual = fast.predict(text).cost(word, 0.0)
            if (!fast.accelerated) {
                save(EnglishProfile(false, false))
                return "This device is using the standard CPU path."
            }
            if (expected == null || actual == null || abs(expected - actual) > 0.1) {
                save(EnglishProfile(false, false))
                return "Score check failed. Standard CPU selected for the next field."
            }
        }

        fun measure(a: String, b: String): Pair<Boolean, String> {
            val reference = LongArray(15)
            val optimized = LongArray(reference.size)
            fun time(model: TypingNetwork, text: String): Long {
                val start = System.nanoTime()
                model.predict(text)
                return System.nanoTime() - start
            }
            base.predict(b)
            fast.predict(b)
            for (i in reference.indices) {
                val text = if (i % 2 == 0) a else b
                if (i % 2 == 0) {
                    reference[i] = time(base, text)
                    optimized[i] = time(fast, text)
                } else {
                    optimized[i] = time(fast, text)
                    reference[i] = time(base, text)
                }
            }
            check(fast.accelerated)
            val ref = reference.sorted()[reference.size / 2] / 1e6
            val opt = optimized.sorted()[optimized.size / 2] / 1e6
            val parallel = wins(ref, opt)
            val selected = if (parallel) "parallel" else "standard"
            return parallel to String.format(Locale.US, "%.1f → %.1f ms, %s", ref, opt, selected)
        }
        val added = measure("I want to go to school", "I want to go to work")
        val changed = measure("She drove her car to the store", "I will meet you over there today")
        save(EnglishProfile(added.first, changed.first))
        return "Standard → parallel. One token ${added.second}. Changed context ${changed.second}. Saved for the next field."
    }
}
