package ly.anoma.hex.typing

/** Breadth-first trie of the bundled English lexicon. Sibling edges are contiguous,
 * so one bit count replaces two binary searches. No personal words or tap data. */
internal class EnglishTapIndex private constructor(private val edges: IntArray, private val base: IntArray,
                                                  private val terminals: IntArray) {
    fun children(node: Int) = edges[node]
    fun word(node: Int) = terminals[node]

    // Same encoding as Lexicon.child, with a node ID in place of the range's
    // low bound. Root is zero and never returned as a child.
    fun child(node: Int, code: Int): Long {
        val bit = 1 shl code
        val mask = edges[node]
        if (mask and bit == 0) return 0
        return (base[node] + Integer.bitCount(mask and (bit - 1))).toLong() shl 32
    }

    companion object {
        // 252,299 nodes today. Fall back to the mapped dictionary if a model no longer fits.
        private const val CAP = 270_000

        fun build(model: TypingModel): EnglishTapIndex? {
            if (model.language != "en" || model.alphabet >= Int.SIZE_BITS) return null
            val edges = IntArray(CAP)
            // Reuse the pending ranges as permanent node storage once expanded.
            val base = IntArray(CAP)
            val terminals = IntArray(CAP)
            base[0] = model.words
            var node = 0
            var depth = 0
            var count = 1
            while (node < count) {
                val end = count
                while (node < end) {
                    var word = terminals[node]
                    val hi = base[node]
                    terminals[node] = if (model.length(word) == depth) word++ else -1
                    base[node] = count
                    while (word < hi) {
                        if (count == CAP) return null
                        val code = model.byte(word, depth)
                        if (code !in 1..model.alphabet) return null
                        edges[node] = edges[node] or (1 shl code)
                        terminals[count] = word
                        do { word++ } while (word < hi && model.byte(word, depth) == code)
                        base[count++] = word
                    }
                    node++
                }
                depth++
            }
            return EnglishTapIndex(edges, base, terminals)
        }
    }
}
