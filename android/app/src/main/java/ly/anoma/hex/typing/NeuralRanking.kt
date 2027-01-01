package ly.anoma.hex.typing

/** Blend only language costs. The spatial search, filters and final replacement margins still apply. */
internal object NeuralRanking {
    private const val WEIGHT = 0.65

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

    fun swipe(scores: TypingScores, model: TypingModel, previous: String?, personal: PersonalWords?,
              ranked: List<Pair<String, Double>>): List<String> {
        val prev = previous?.let(model::index) ?: -1
        val protect = ranked.firstOrNull()?.let { personal?.owns(it.first) == true } == true
        return ranked.mapIndexed { index, (word, cost) ->
            val lower = word.lowercase()
            val id = model.index(lower)
            val neural = if (id >= 0 && personal?.owns(word) != true) scores.cost(lower, model.unigramCost(id)) else null
            val delta = if (neural == null) 0.0 else
                (neural.coerceIn(0.0, 18.0) - model.languageCost(prev, id)).coerceIn(-5.0, 3.0)
            val blended = cost + WEIGHT * delta
            word to if (protect && index > 0) maxOf(blended, ranked.first().second) else blended
        }.sortedBy { it.second }.map { it.first }
    }
}
