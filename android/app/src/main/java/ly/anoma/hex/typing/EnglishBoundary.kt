package ly.anoma.hex.typing

import kotlin.math.exp
import kotlin.math.ln

/** The shortlist and lexical checks belong to a single immutable model row. */
internal fun TypingScores.nextWords(model: TypingModel, previous: String, swears: Boolean): List<String> {
    val context = model.context(previous)
    return topWords().asSequence().filter { word ->
        val id = model.index(word)
        id >= 0 && word != previous && (word.length > 1 || word == "a" || word == "i") &&
            !model.neverSuggest.blocks(id, swears, context) && cost(word, model.unigramCost(id)) != null
    }.distinct().take(24).toList()
}

/** Reuse the exact-tap dictionary search for the previous word. No arbitrary
 * language-model rewrite, insertion or deletion can reach the editor. */
internal class EnglishRepair(
    val prefix: String, val original: String, val next: String,
    private val options: List<Option>, private val model: TypingModel
) {
    data class Option(val text: String, val penalty: Double)
    fun choose(predictor: NeuralContext.Predictor): String? {
        val following = next.lowercase().replace('’', '\'')
        val id = model.index(following)
        if (id < 0 || options.isEmpty()) return null
        val frequency = model.unigramCost(id)
        val prior = predictor.predict(prefix)
        fun first(word: String): Double? {
            val key = word.lowercase().replace('’', '\'')
            val index = model.index(key)
            return if (index < 0) null else prior.cost(key, model.unigramCost(index))
        }
        fun second(word: String) = predictor.predict(prefix + word).cost(following, frequency)
        val base = second(original) ?: return null
        val start = first(original)
        var best = 0.0
        var result: String? = null
        for ((candidate, penalty) in options) {
            val apostrophe = candidate.replace("'", "").equals(original, true)
            // Contractions are often multiple BPE tokens. With identical letters
            // compare the conditional odds of the following word in that case.
            val alt = first(candidate)
            val gain = if (start != null && alt != null) start - alt else if (apostrophe) 0.0 else continue
            val margin = if (apostrophe) 3.2 else 5.5
            if (gain + base - penalty <= margin) continue
            val improvement = gain + base - (second(candidate) ?: continue) - penalty
            if (improvement > margin && improvement > best) {
                best = improvement
                result = candidate
            }
        }
        return result
    }
}

/** One letter per tap. A twenty-path beam follows only dictionary prefixes.
 * Blend the mass of likely continuations with the cached neural row. */
internal object LiveEnglish {
    private data class Path(val lo: Int, val hi: Int, val cost: Double)

    fun read(model: TypingModel, typed: String, taps: List<SpatialDecoder.Tap>, previous: Int,
             swears: Boolean, scores: TypingScores?): String? {
        if (typed.length !in 3..16 || typed.length != taps.size || typed.any { it !in 'a'..'z' }) return null
        var paths = listOf(Path(0, model.words, 0.0))
        for ((depth, tap) in taps.withIndex()) {
            val children = ArrayList<Path>()
            for (path in paths) for (code in tap.choices) {
                if (model.character(code) !in 'a'..'z') continue
                val cost = path.cost + tap.cost[code]
                if (cost > 10.0) continue
                val range = model.child(path.lo, path.hi, depth, code)
                if (range != 0L) children.add(Path((range ushr 32).toInt(), range.toInt(), cost))
            }
            if (children.isEmpty()) return null
            paths = children.sortedBy { it.cost }.take(20)
        }
        val known = model.index(typed) >= 0 || model.known(typed)
        if (known && model.index(typed) < 0) return null
        var literal = if (known) 0.0 else 18.0
        var best = Double.POSITIVE_INFINITY
        var answer: String? = null
        for (path in paths) {
            val prefix = model.text(path.lo).take(typed.length)
            var mass = 0.0
            for (index in model.completions(prefix, swears, previous, 8)) {
                val cost = model.languageCost(previous, index)
                val neural = scores?.cost(model.text(index), model.unigramCost(index))
                mass += exp(-(if (neural == null) cost else cost * .35 + neural * .65))
            }
            if (mass <= 0) continue
            val cost = path.cost - ln(mass)
            if (prefix == typed) literal = cost
            else if (cost < best) { best = cost; answer = prefix }
        }
        return answer?.takeIf { literal - best > (if (known) 4.0 else 1.0) }
    }

}
