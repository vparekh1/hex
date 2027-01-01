package ly.anoma.hex.speech

import ly.anoma.hex.typing.SwipeContacts

/** Field-local aggregate of completed English words. No sentences, timestamps or
 * app identifiers. A recording gets a detached copy, newest distinct word first. */
internal class RecentVoiceWords {
    private val counts = linkedMapOf<String, Int>()

    fun record(word: String) {
        if (word.length !in 3..32 || word.any { !it.isLetter() && it !in "-'’" }) return
        val key = word.lowercase()
        counts[key] = minOf(20, (counts.remove(key) ?: 0) + 1)
        if (counts.size > 64) counts.remove(counts.keys.first())
    }

    fun forget(word: String) { counts.remove(word.lowercase()) }
    fun clear() = counts.clear()
    fun snapshot() = counts.toList().asReversed()
}

/** Lives for one allowed keyboard recording. Keep extracted terms and word keys
 * only. Check the independent opt-ins again when the next section is decoded. */
internal class NpuHintContext(
    private val recent: List<Pair<String, Int>> = emptyList(),
    private val typing: () -> Boolean = { false },
    private val contacts: () -> SwipeContacts? = { null },
    private val field: () -> Boolean = { false },
) {
    private var draft = emptySet<String>()
    private var terms = emptyList<String>()
    private var previous = emptySet<String>()
    private var ending = emptyList<String>()
    private var previousTerms = emptyList<String>()

    fun draft(text: String) {
        if (!field()) return
        draft = keys(text)
        terms = fieldTerms(text, 32)
    }

    // Only the preceding section, on the serial decode worker. Common words
    // serve as context for matching phrases, never as newly learned spellings.
    fun previousSection(text: String) {
        if (!field()) return
        val tail = text.takeLast(1000)
        previous = keys(tail)
        ending = tail.trimEnd().trimEnd('.', ',', '?', '!').lowercase().replace('’', '\'')
            .split(horizontalSpace).takeLast(3)
        previousTerms = fieldTerms(tail, 8)
    }

    fun select(options: SpeechOptions): List<String> {
        val useField = field()
        return NpuHints.rank(options, if (typing()) recent else emptyList(),
            if (useField) terms + previousTerms else emptyList(),
            if (useField) draft + previous else emptySet(), runCatching { contacts() }.getOrNull(),
            if (useField) ending else emptyList())
    }

    // Only group neighboring terms that passed the field's existing checks.
    // Never join across punctuation, a line break, or a discarded word.
    private fun fieldTerms(text: String, limit: Int): List<String> {
        val terms = FieldWords.extract(text, maxTerms = limit)
        val phrases = linkedSetOf<String>()
        val run = mutableListOf<String>()
        fun finish() {
            if (run.size in 2..5) phrases.add(run.joinToString(" "))
            run.clear()
        }
        for (word in text.split(horizontalSpace)) {
            val clean = word.trimEnd('.', ',', '!', '?')
            if (clean in terms) run.add(clean) else finish()
            if (clean != word) finish()
        }
        finish()
        return terms + phrases.take(limit / 2)
    }

    private fun keys(text: String): Set<String> = text.lowercase().split(nonWord)
        .filterTo(HashSet()) { it.length in 3..32 }
    private companion object {
        val horizontalSpace = Regex("[ \t]+")
        val nonWord = Regex("[^\\p{L}'’-]+")
    }
}

/** Scores and counts never leave the keyboard process. Only selected spellings
 * cross the private service boundary. Ranking is recomputed for each section. */
internal object NpuHints {
    const val LIMIT = 256
    private data class Candidate(val text: String, var score: Int)
    private val spaces = Regex("\\s+")

    fun forSection(options: SpeechOptions): List<String> {
        if (!options.npuEnglish || !options.acceptsTypingHints) return emptyList()
        return options.npuContext?.select(options) ?: rank(options, field = options.fieldHints)
    }

    fun rank(
        options: SpeechOptions,
        recent: List<Pair<String, Int>> = emptyList(),
        field: List<String> = emptyList(),
        context: Set<String> = emptySet(),
        contacts: SwipeContacts? = null,
        preceding: List<String> = emptyList(),
    ): List<String> {
        val candidates = linkedMapOf<String, Candidate>()
        val signals = HashMap<String, Int>()
        for (word in context) signals[word] = 45
        for (word in field) signals[word.lowercase()] = 80
        recent.forEachIndexed { index, (word, count) ->
            signals[word] = (signals[word] ?: 0) + 55 - index / 2 + minOf(24, count * 4)
        }

        fun add(raw: String, source: Int) {
            if (raw.length !in 2..80) return
            val text = raw.trim().replace(spaces, " ")
            if (text.length < 2 || text.none(Char::isLetter)) return
            val key = text.lowercase().replace('’', '\'')
            val match = key.split(' ').sumOf { signals[it] ?: 0 }.coerceAtMost(160)
            val score = source + match
            val old = candidates[key]
            if (old == null) candidates[key] = Candidate(text, score)
            else old.score = maxOf(old.score, score) + 8
        }

        // Keep the user's explicit spelling when multiple sources agree.
        options.manualTerms.forEach { add(it, 230) }
        options.spokenTerms.forEachIndexed { i, word -> add(word, 185 - i) }
        val personal = options.typingHints?.sources()
        personal?.dictionary?.forEachIndexed { index, word -> add(word, 48 - minOf(20, index / 12)) }
        if (options.learnFixes) options.fixes.forEach {
            add(it.meant, 90 + minOf(50, it.count * 5))
        }
        personal?.repeated?.forEach { (word, count) -> add(word, 85 + minOf(50, count * 5)) }
        personal?.phrases?.forEach { (phrase, count) -> add(phrase, 60 + minOf(45, count * 4)) }
        field.forEach { add(it, 72) }
        // Repeated typed words may themselves be useful. Single occurrences
        // only reorder terms from the other sources, including contact names.
        for ((word, count) in recent) if (count >= 2 && word.length >= 4) add(word, 35)
        contacts?.voiceTerms(signals.keys, LIMIT)?.forEach { add(it, if (' ' in it) 24 else 19) }
        // Each streamed section starts a fresh TDT decoder. If speech ended
        // partway through a known phrase, also offer just its remaining words.
        if (preceding.isNotEmpty()) {
            for ((key, candidate) in candidates.toList()) {
                if (' ' !in key) continue
                val parts = key.split(' ')
                for (n in minOf(parts.size - 1, preceding.size) downTo 1) {
                    if (parts.take(n) != preceding.takeLast(n)) continue
                    if (n >= 2 || parts.first().length >= 3) {
                        add(candidate.text.split(' ').drop(n).joinToString(" "), 125 + n * 20)
                    }
                    break
                }
            }
        }
        return candidates.values.sortedByDescending { it.score }.take(LIMIT).map { it.text }
    }
}
