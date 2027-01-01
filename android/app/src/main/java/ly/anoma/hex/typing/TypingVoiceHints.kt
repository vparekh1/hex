package ly.anoma.hex.typing

import java.util.concurrent.Executor

/** A per-recording snapshot. The recognizer can start immediately even if
 * Android's dictionary or the journal is still loading. No transcript input. */
internal class TypingVoiceHints(private val enabled: () -> Boolean, private val learning: () -> Boolean) {
    @Volatile private var personal = emptyList<String>()
    @Volatile private var learned = emptyList<Pair<String, Int>>()
    @Volatile private var phrases = emptyList<Pair<String, Int>>()
    private var stillEnabled: () -> Boolean = { false }
    data class Sources(val dictionary: List<String>, val repeated: List<Pair<String, Int>>,
                       val phrases: List<Pair<String, Int>> = emptyList())

    fun sources() = if (!enabled()) null else Sources(personal, if (learning()) learned else emptyList(),
        if (stillEnabled()) phrases else emptyList())

    // Only Parakeet uses the larger phrase budget. Revocation invalidates
    // the detached snapshot even if a recording is already streaming.
    fun loadPhrases(journal: TypingJournal) {
        if (!enabled() || !journal.learnStyle) return
        val version = journal.styleVersion
        stillEnabled = { journal.learnStyle && journal.styleVersion == version }
        journal.voicePhrases { if (enabled() && stillEnabled()) phrases = it }
    }

    fun load(
        worker: Executor, journal: TypingJournal, dictionary: () -> PersonalWords?,
        blocked: (String, String) -> Boolean
    ) {
        if (!enabled()) return
        worker.execute {
            if (!enabled()) return@execute
            val words = runCatching { dictionary()?.voiceWords().orEmpty() }.getOrDefault(emptyList())
            if (!enabled()) return@execute
            personal = words
            if (learning()) journal.load { rows ->
                if (enabled() && learning()) learned = ranked(rows, blocked)
            }
        }
    }

    fun appendTo(existing: List<String>): List<String> =
        if (!enabled()) existing else combine(existing, if (learning()) learned.take(MAX).map { it.first } else emptyList(), personal.take(64))

    companion object {
        private const val MAX = 16
        private val english = Regex("[A-Za-z]+(?:['’ -][A-Za-z]+){0,3}")
        private fun valid(value: String) = value.length in 3..32 && english.matches(value)

        /** A single confirmed target per typo. Do not send the typo, a rejected
         * correction, an ambiguous choice, or the frequency to either model. */
        fun repeated(rows: List<TypingJournal.PairCount>, blocked: (String, String) -> Boolean): List<String> =
            ranked(rows, blocked).take(MAX).map { it.first }

        private fun ranked(rows: List<TypingJournal.PairCount>, blocked: (String, String) -> Boolean): List<Pair<String, Int>> {
            val groups = rows.groupBy { it.from }
            return rows.sortedByDescending { it.count }.asSequence().filter { row ->
                !row.rejected && row.count >= 2 && valid(row.to) && groups.getValue(row.from).all {
                    if (it.rejected) it.to != row.to else it.to == row.to
                } && !blocked(row.from, row.to)
            }.distinctBy { it.to }.map { it.to to it.count }.toList()
        }

        fun dictionary(entries: Collection<DictionaryEntry>) = entries.asSequence()
            .filter { PersonalWords.applies(it.locale, "en") && valid(it.spelling.trim()) }
            .sortedByDescending { it.id }.map { it.spelling.trim() }.distinctBy { it.lowercase() }.take(1024).toList()

        /** Keep all explicit hints in order. Reserve space for both sources,
         * prefer dictionary capitalization and bound the additional prompt. */
        fun combine(existing: List<String>, repeated: List<String>, dictionary: List<String>): List<String> {
            val seen = existing.mapTo(HashSet()) { it.lowercase() }
            val spelling = dictionary.associateBy { it.lowercase() }
            val ranked = repeated.take(8) + dictionary + repeated.drop(8)
            val out = existing.toMutableList()
            var remaining = 192
            for (candidate in ranked) {
                if (out.size - existing.size >= MAX) break
                val key = candidate.lowercase()
                val term = spelling[key] ?: candidate
                if (!valid(term) || term.length + 2 > remaining || !seen.add(key)) continue
                out.add(term)
                remaining -= term.length + 2
            }
            return out
        }
    }
}
