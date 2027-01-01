package ly.anoma.hex.typing

/** Bounds are in the same negative-log units as the English swipe decoder.
 * All levels leave personal words and eligibility filters intact. */
internal enum class SwipeStrength(val weight: Double, val bonus: Double, val limit: Double, val detail: String) {
    Light(0.65, 4.25, 5.5, "Favor your finger path. Use strong sentence clues to resolve close matches."),
    Balanced(0.70, 5.5, 7.0, "Give recent words more say when the gesture is ambiguous."),
    Strong(0.90, 7.0, 9.0, "Favor likely words even with a less precise swipe. Unusual names may need a clearer gesture.")
}

/** Blend only language costs. The spatial search, filters and final replacement margins still apply. */
internal object NeuralRanking {
    private const val WEIGHT = 0.65

    // The next-word strip can introduce a missing word. Its two existing
    // ranked lists supply reciprocal-rank priors, with up to 40% for usage.
    fun next(neural: List<String>, dictionary: List<String>, history: List<TypingJournal.Choice>): List<String> {
        if (history.isEmpty()) return neural + dictionary
        val scores = linkedMapOf<String, Double>()
        val spelling = mutableMapOf<String, String>()
        fun add(word: String, value: Double) {
            val key = TypingJournal.normalize(word)
            spelling.putIfAbsent(key, word)
            scores[key] = (scores[key] ?: 0.0) + value
        }
        neural.forEachIndexed { i, word -> add(word, 0.50 / (2 + i)) }
        dictionary.distinct().forEachIndexed { i, word -> add(word, 0.10 / (2 + i)) }
        for (choice in history) {
            add(choice.word, 0.40 * choice.confidence)
            spelling[TypingJournal.normalize(choice.word)] = choice.word
        }
        return scores.keys.sortedByDescending { scores[it] }.map { spelling.getValue(it) }
    }

    // Keep the existing negative-log margins. Even a highly familiar phrase
    // can only resolve a close call among geometrically eligible candidates.
    private fun familiarity(history: List<TypingJournal.Choice>, word: String): Double =
        history.firstOrNull { it.word.equals(word, true) }?.confidence ?: 0.0

    /** The text already entered is fixed. Only rank alternatives the decoder found
     * for these keys or this gesture, using the cached row before this word.
     * Unscorable words retain decoder order as fallbacks. Keep personal spellings
     * and shortcuts in their original slots. No additional model pass per candidate. */
    fun alternatives(scores: TypingScores, model: TypingModel, candidates: List<String>,
                     history: List<TypingJournal.Choice> = emptyList(), keep: (String) -> Boolean): List<String> {
        val unique = candidates.distinctBy { it.lowercase().replace('’', '\'') }
        val free = unique.indices.filterNot { keep(unique[it]) }
        val ranked = free.map { index ->
            val word = unique[index].lowercase().replace('’', '\'')
            val id = model.index(word)
            val cost = if (id < 0) null else scores.cost(word, model.unigramCost(id))
            val familiarity = familiarity(history, word)
            val base = cost ?: if (familiarity > 0) 9.0 else Double.POSITIVE_INFINITY
            unique[index] to (base - 2.0 * familiarity)
        }.sortedBy { it.second }
        val result = unique.toMutableList()
        for ((i, slot) in free.withIndex()) result[slot] = ranked[i].first
        return result.take(Suggestion.SLOTS)
    }

    fun taps(scores: TypingScores, model: TypingModel, previous: Int, typed: String, known: Boolean,
             personal: PersonalWords?, readings: MutableList<SpatialDecoder.Reading>, lmWeight: Double) {
        if (personal?.owns(typed) == true) return
        val literal = model.index(typed)
        val original = if (literal >= 0) scores.cost(typed, model.unigramCost(literal)) else null
        if (known && original == null) return
        // Measure gains against the typed word, or for a misspelling keep the best
        // scorable dictionary reading at its original cost. Leave splits and names alone.
        val shifts = DoubleArray(readings.size) { Double.NaN }
        var anchor = if (original == null) 0.0 else original.coerceIn(0.0, 18.0) - model.languageCost(previous, literal)
        var cheapest = Double.POSITIVE_INFINITY
        for ((i, reading) in readings.withIndex()) {
            val word = reading.text
            if (' ' in word || personal?.owns(word) == true) continue
            val id = model.index(word)
            if (id < 0) continue
            val cost = scores.cost(word, model.unigramCost(id)) ?: continue
            val shift = cost.coerceIn(0.0, 18.0) - model.languageCost(previous, id)
            if (original == null && reading.cost < cheapest) {
                cheapest = reading.cost
                anchor = shift
            }
            if (original != null) {
                val margin = if (SpatialDecoder.foldAccents(word) == SpatialDecoder.foldAccents(typed)) 1.8 else 3.0
                // A real word may gain a new correction only on strong evidence.
                shifts[i] = if (original - cost < margin) maxOf(anchor, shift) else minOf(anchor, shift)
            } else shifts[i] = shift
        }
        for ((i, shift) in shifts.withIndex()) {
            if (!shift.isFinite() || shift == anchor) continue
            val reading = readings[i]
            readings[i] = reading.copy(cost = reading.cost + lmWeight * WEIGHT * (shift - anchor))
        }
    }

    fun familiarTaps(history: List<TypingJournal.Choice>, typed: String, known: Boolean,
                     readings: MutableList<SpatialDecoder.Reading>, weight: Double) {
        if (history.isEmpty()) return
        val original = familiarity(history, typed)
        for ((i, reading) in readings.withIndex()) {
            // Never create a real-word substitution with personal history alone.
            val lift = if (known) 0.0 else familiarity(history, reading.text)
            if (original != lift) readings[i] = reading.copy(cost = reading.cost + weight * 2.0 * (original - lift))
        }
    }

    fun swipe(scores: TypingScores?, model: TypingModel, previous: String?, personal: PersonalWords?,
              ranked: List<Pair<String, Double>>, strength: SwipeStrength, names: Set<String>,
              history: List<TypingJournal.Choice> = emptyList()): List<String> {
        val level = if (model.language == "en") strength else SwipeStrength.Light
        val prev = previous?.lowercase()?.let(model::index) ?: -1
        val protect = ranked.firstOrNull()?.let { personal?.owns(it.first) == true || it.first in names } == true
        var rareUnscoredLeader = false
        return ranked.mapIndexed { index, (word, cost) ->
            val lower = word.lowercase()
            val id = model.index(lower)
            val neural = if (id >= 0 && lower !in names && personal?.owns(word) != true) scores?.cost(lower, model.unigramCost(id)) else null
            val delta = if (neural == null) 0.0 else
                (neural.coerceIn(0.0, 18.0) - model.languageCost(prev, id)).coerceIn(-5.0, 3.0)
            // Some rare words require several BPE pieces. The prediction row cannot
            // score them as whole words. A close single-token rival can still have
            // strong evidence from the sentence beyond the preceding word pair.
            if (index == 0) {
                rareUnscoredLeader = model.language == "en" && !protect && id >= 0 && prev >= 0 &&
                    neural == null && model.unigramCost(id) >= 12.0 && model.pairCost(prev, id) < 0
            }
            val extra = if (rareUnscoredLeader && neural != null && lower.length >= 3) {
                // Require both a likely next word and a lift over its usual frequency.
                // Limit the total adjustment to keep decisive paths intact.
                val evidence = minOf(model.unigramCost(id) - neural - 0.5, 3 * (5.5 - neural))
                level.bonus * (evidence / 4.25).coerceIn(0.0, 1.0)
            } else 0.0
            val shift = level.weight * delta - extra - 2.0 * familiarity(history, lower)
            val blended = cost + if (rareUnscoredLeader) shift.coerceAtLeast(-level.limit) else shift
            word to if (protect && index > 0) maxOf(blended, ranked.first().second) else blended
        }.sortedBy { it.second }.map { it.first }
    }
}
