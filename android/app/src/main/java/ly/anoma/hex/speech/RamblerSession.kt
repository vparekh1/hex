package ly.anoma.hex.speech

import android.content.Context

/** Only timings and counters cross into the real dictation report. */
internal class RamblerStats {
    var sections = 0
    var accepted = 0
    var overlaps = 0
    var joins = 0
    var overlapEdits = 0
    var hints = 0
    var comparisons = 0
    var changes = 0
    var skipped = 0
    var rankingMs = 0L
    var smartMs = 0L
    var rewriteMs = 0L

    fun summary() = "Rambler used S1-mini for $accepted of $sections sections, fallbacks ${sections - accepted}\n" +
        "  Smart ${smartMs} ms, S1-mini ${rewriteMs} ms, 38M ${rankingMs} ms total\n" +
        "  38M changes $changes, comparisons $comparisons, skipped $skipped, $hints technical hints offered\n" +
        "  Prior context in $overlaps sections, $joins continuation joins, $overlapEdits edits to earlier text"
}

/** One session per recording or fixed Labs replay. Same recognition hints,
 * language model, streaming joins, deadline and fallback for both. */
internal class RamblerSession(ranker: VoiceRanker) {
    val stats = RamblerStats()
    private val history = RamblerContext { left, heard, alternative ->
        val start = System.nanoTime()
        val selected = ranker.prefers(left, heard, alternative)
        stats.rankingMs += (System.nanoTime() - start) / 1_000_000
        if (selected == null) stats.skipped++ else stats.comparisons++
        if (selected == true) stats.changes++
        selected
    }

    fun reset() = history.reset()

    fun recognition(options: SpeechOptions, closeCall: (String) -> Unit): SpeechOptions {
        val hints = history.terms
        stats.hints += hints.size
        return options.copy(spokenTerms = hints, closeCall = closeCall)
    }

    fun append(context: Context, options: SpeechOptions, out: StringBuilder, raw: String,
               ran: RanOn?, closeCall: String?, more: Boolean, stop: () -> Long,
               cancelled: () -> Boolean, note: (String) -> Unit): Boolean {
        val boundary = history.boundary(raw)
        fun expired(reserve: Long = 0L) = cleanupExpired(stop(), System.nanoTime() + reserve, more)
        val formatted = SpokenText.format(raw, options) { spoken ->
            stats.sections++
            val resolved = if (expired(70_000_000L)) spoken else history.resolve(spoken, boundary,
                options.vocabulary + options.replacements.map { it.write } + options.fixes.map { it.meant },
                closeCall.takeIf { ran == RanOn.Npu })
            DevPlusCleanup.clean(context, resolved, options, ran == RanOn.Faster || ran == RanOn.Npu,
                boundary = boundary, expired = { expired() }, stats = stats, note = note, cancelled = cancelled)
                ?: SpokenCleanup.clean(resolved, "en")
        }
        if (cancelled() || formatted.isBlank()) return false
        if (boundary.join) stats.joins++
        if (boundary.revised) stats.overlapEdits++
        history.append(out, raw, formatted, boundary)
        return true
    }
}
