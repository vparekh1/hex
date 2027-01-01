package ly.anoma.hex.speech

/** Per-section bias for greedy TDT. Match spelling across the actual pieces emitted
 * by the decoder, including alternative splits and separate SentencePiece spaces.
 * The vocabulary is normalized once per model. The trie never outlives this decode. */
internal class ParakeetBias(private val pieces: List<String>, ranked: List<String>) {
    private class Node(val depth: Int) {
        val next = HashMap<Char, Node>()
        var priority = 0f
        var terminal = 0f

        fun follow(piece: String): Node? {
            var n = this
            for (c in piece) n = n.next[c] ?: return null
            return n
        }
    }

    private val root = Node(0)
    private val active = ArrayList<Node>()
    private var boundary = true

    init {
        for ((index, term) in ranked.take(256).withIndex()) {
            val text = normalize(term).trim()
            if (text.length !in 2..80) continue
            val weight = 1f - index / 512f
            var n = root
            for (c in " $text") {
                val depth = n.depth + 1
                n = n.next.getOrPut(c) { Node(depth) }
                n.priority = maxOf(n.priority, weight)
            }
            n.terminal = maxOf(n.terminal, weight)
        }
    }

    // Also start a new match at each word boundary, even within a longer name.
    private fun start(piece: String) = when {
        piece.startsWith(' ') -> root.follow(piece)
        boundary -> root.next[' ']?.follow(piece)
        else -> null
    }

    private fun advance(piece: String) {
        var kept = 0
        for (i in active.indices) {
            val next = active[i].follow(piece) ?: continue
            if (next.next.isNotEmpty()) active[kept++] = next
        }
        while (active.size > kept) active.removeAt(active.lastIndex)
        start(piece)?.let { if (it.next.isNotEmpty()) active.add(it) }
        boundary = piece.last() in " .,!?;:()\n\""
    }

    private fun bonus(piece: String): Float {
        if (piece.isBlank()) return 0f
        // A common opening syllable carries little evidence. A continuation
        // after a matching word carries more, particularly at phrase completion.
        var best = start(piece)?.let {
            if (it.terminal > 0f) .48f * it.terminal
            else if (piece.trimStart().length >= 2) .20f * it.priority else 0f
        } ?: 0f
        for (i in active.indices) {
            val prior = active[i]
            val next = prior.follow(piece) ?: continue
            val evidence = minOf(8, prior.depth - 1) * .11f
            val score = if (next.terminal > 0f) (.48f + evidence) * next.terminal
                        else (.20f + evidence) * next.priority
            best = maxOf(best, score)
        }
        return best
    }

    /** The raw winner must already be speech. Never boost blanks, control
     * tokens or durations. Only inspect alternatives close enough to win. */
    fun choose(scores: FloatArray, raw: Int): Int {
        if (raw == 8192) return raw
        var winner = raw
        var top = scores[raw]
        if (pieces[raw].isNotEmpty()) {
            val cutoff = top - 1.37f
            top += bonus(pieces[raw])
            for (id in 274 until 8192) {
                if (id == raw || scores[id] < cutoff) continue
                val score = scores[id] + bonus(pieces[id])
                if (score > top) { winner = id; top = score }
            }
            advance(pieces[winner])
        }
        return winner
    }

    companion object {
        fun normalize(piece: String) = piece.lowercase().replace('’', '\'')
    }
}
