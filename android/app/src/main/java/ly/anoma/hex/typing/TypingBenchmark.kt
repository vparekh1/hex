package ly.anoma.hex.typing

import android.content.res.AssetManager
import java.util.Locale
import kotlin.math.abs

/** Dev Plus only. Both networks have private KV caches and only see fixed English examples. */
internal object TypingBenchmark {
    fun run(assets: AssetManager): String {
        val fast = TypingNetwork.load(assets, "en")
        val base = TypingNetwork.load(assets, "en", reference = true)
        return compare(base, fast)
    }

    fun compare(base: TypingNetwork, fast: TypingNetwork): String {
        // Run both orders to reduce effects from warmup and CPU frequency changes.
        for ((text, word) in listOf("The dog wagged its" to "tail", "I want to go" to "to",
            "I will meet you over" to "there", "They live with" to "their")) {
            val expected = base.predict(text).cost(word, 0.0)
            val actual = fast.predict(text).cost(word, 0.0)
            if (!fast.accelerated) return "This device is using the standard CPU path."
            if (expected == null || actual == null || abs(expected - actual) > 0.1)
                return "The accelerated scores differed too much to compare speeds."
        }

        fun measure(a: String, b: String): String {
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
            return String.format(Locale.US, "%.1f → %.1f ms (%.2f×)", ref, opt, ref / opt)
        }
        val added = measure("I want to go to school", "I want to go to work")
        val changed = measure("She drove her car to the store", "I will meet you over there today")
        return "English median time, standard → optimized. One new token $added. Changed context $changed."
    }
}
