package ly.anoma.hex.speech

import android.content.Context

/** Only timings and counters cross into the real dictation report. */
internal class RamblerStats {
    var mode = CleanupMode.Rambler
    var audioParts = 0
    var peakContext = 0
    var lastWindow = 0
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

    fun summary() = "${mode.name} used S1-mini for $accepted of $sections sections, fallbacks ${sections - accepted}\n" +
        "  Smart ${smartMs} ms, S1-mini ${rewriteMs} ms, 38M ${rankingMs} ms total\n" +
        "  38M changes $changes, comparisons $comparisons, skipped $skipped, $hints technical hints offered\n" +
        "  Prior context in $overlaps sections, $joins continuation joins, $overlapEdits edits to earlier text\n" +
        "  $audioParts speech chunks, up to $peakContext prior characters, last cleanup input $lastWindow words"
}

/** Parakeet requires short audio. Batch the recognized text, never the
 * audio, so recording and hints can advance independently of S1. */
internal class RamblerBatch {
    val text = StringBuilder()
    private var words = 0
    private var duration = 0
    private var parts = 0
    var lastRaw = ""
        private set

    fun add(raw: String, resolved: String, boundary: RamblerContext.Boundary, ms: Int, more: Boolean, whole: Boolean = false): Boolean {
        if (text.isNotEmpty()) {
            if (boundary.join && text.last() == '.') text.setLength(text.length - 1)
            if (!boundary.join && text.last().isLetterOrDigit() &&
                (lastRaw.trimEnd().lastOrNull() == '.' || resolved.firstOrNull()?.isUpperCase() == true &&
                    !technical(resolved.substringBefore(' ')))) text.append('.')
            text.append(' ')
            text.append(boundary.start(resolved))
        } else text.append(resolved)
        lastRaw = raw
        duration += ms
        parts++
        // Keep headroom for the prompt and output in S1's 2,048 token context.
        // Flush on an audio boundary while recording exceptionally long drafts.
        if (whole) {
            words += resolved.count(Char::isWhitespace) + 1
            return !more || words >= 480 || text.length >= 3200
        }
        return !more || ms == 0 || duration >= 14_000 || parts >= 3
    }

    // Clear only after the consumer finishes. A failed cleanup can still
    // recover the draft, and a second Stop barrier can't append it twice.
    fun drain(consume: (String, String) -> Unit) {
        if (text.isEmpty()) return
        consume(text.toString(), lastRaw)
        text.clear()
        words = 0
        duration = 0
        parts = 0
        lastRaw = ""
    }
}

/** One session per recording or fixed Labs replay. Same recognition hints,
 * language model, streaming joins, deadline and fallback for both. */
internal class RamblerSession(private val ranker: VoiceRanker?) {
    val stats = RamblerStats()
    private val history = RamblerContext { left, heard, alternative ->
        val start = System.nanoTime()
        val selected = ranker?.prefers(left, heard, alternative)
        stats.rankingMs += (System.nanoTime() - start) / 1_000_000
        if (selected == null) stats.skipped++ else stats.comparisons++
        if (selected == true) stats.changes++
        selected
    }

    private val pending = RamblerBatch()

    // A decoder failure on the next chunk must not erase good speech
    // already waiting in this batch. Never use this for cancellation.
    fun recover(out: StringBuilder) {
        pending.drain { text, _ -> history.boundary(text).appendTo(out, text) }
        history.reset()
    }

    fun recognition(options: SpeechOptions, closeCall: (String) -> Unit): SpeechOptions {
        if (ranker == null) return options
        val hints = history.terms
        stats.hints += hints.size
        return options.copy(spokenTerms = hints, closeCall = closeCall)
    }

    fun append(context: Context, options: SpeechOptions, out: StringBuilder, raw: String,
               ran: RanOn?, closeCall: String?, more: Boolean, stop: () -> Long,
               cancelled: () -> Boolean, note: (String) -> Unit, audioMs: Int = 0): Boolean {
        if (cancelled() || raw.isBlank()) return false
        val spoken = SpokenText.prepareEnglish(raw, options)
        if (spoken.isBlank()) return false
        stats.mode = options.cleanupMode
        stats.audioParts++
        val whole = options.cleanupMode == CleanupMode.Rambler
        val edge = if (pending.text.isEmpty()) history.boundary(raw) else {
            val prior = RamblerContext.rollingTail(pending.text)
            val ended = pending.lastRaw.trimEnd().lastOrNull()?.let { it in ".!?…" } == true
            RamblerContext.Boundary(prior, !ended && RamblerContext.connects(raw), ended)
        }
        val resolved = if (ranker == null) spoken else
            history.resolve(spoken, edge, options.vocabulary + options.replacements.map { it.write } +
                options.fixes.map { it.meant }, closeCall.takeIf { ran == RanOn.Npu }) {
                !cancelled() && (whole || !cleanupExpired(stop(), System.nanoTime() + 70_000_000L, more))
            }
        if (pending.text.isNotEmpty() && edge.join) stats.joins++
        history.remember(raw)
        if (pending.add(raw, resolved, edge, audioMs, more, whole)) {
            flush(context, options, out, ran, more, stop, cancelled, note)
        }
        return !cancelled()
    }

    /** Also called at the Stop barrier when the last audio was silence. */
    fun flush(context: Context, options: SpeechOptions, out: StringBuilder, ran: RanOn?, more: Boolean,
              stop: () -> Long, cancelled: () -> Boolean, note: (String) -> Unit) {
        if (pending.text.isEmpty() || cancelled()) return
        try {
            pending.drain { spoken, raw ->
                cleanBatch(context, options, out, spoken, raw, ran, more, stop, cancelled, note)
            }
        } catch (_: LinkageError) {
            if (!cancelled()) recover(out)
            note("Cleanup unavailable. Kept the recognized words.")
        } catch (_: Exception) {
            if (!cancelled()) recover(out)
            note("Cleanup failed. Kept the recognized words.")
        }
    }

    private fun cleanBatch(context: Context, options: SpeechOptions, out: StringBuilder, spoken: String,
                           raw: String, ran: RanOn?, more: Boolean, stop: () -> Long, cancelled: () -> Boolean,
                           note: (String) -> Unit) {
        val tick = stop()
        val whole = options.cleanupMode == CleanupMode.Rambler
        val budget = if (whole) 0 else if (tick != 0L && System.nanoTime() - tick >= 200_000_000L)
            RamblerContext.shortWindowWords else RamblerContext.windowWords
        val boundary = history.boundary(spoken, budget)
        fun expired() = !whole && cleanupExpired(stop(), System.nanoTime(), more)
        stats.sections++
        stats.peakContext = maxOf(stats.peakContext, boundary.prefix.length)
        val cleaned = DevPlusCleanup.clean(context, spoken, options, ran == RanOn.Faster || ran == RanOn.Npu,
            boundary = boundary, expired = ::expired, stats = stats, note = note, cancelled = cancelled)
            ?: SpokenCleanup.clean(spoken, "en")
        if (cancelled()) return
        val formatted = SpokenText.afterCleanup(spoken, cleaned, options, "en")
        if (formatted.isBlank()) return history.append(out, raw, spoken, history.boundary(spoken))
        if (boundary.join) stats.joins++
        if (boundary.revised) stats.overlapEdits++
        history.append(out, raw, formatted, boundary)
    }
}
