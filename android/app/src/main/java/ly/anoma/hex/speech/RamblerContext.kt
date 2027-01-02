package ly.anoma.hex.speech

internal fun interface VoiceRanker {
    /** Null means busy, unavailable or out of time. */
    fun prefers(context: String, heard: String, spelling: String): Boolean?
}

/** Single-word alternatives that exist as whole pieces in Parakeet. A pair
 * is eligible only if both words competed at the same acoustic frame. */
internal val speechPairs = listOf("their" to "there", "than" to "then", "were" to "where",
    "from" to "form").flatMap { (a, b) -> listOf(a to b, b to a) }.toMap()

/** Private to one English keyboard recording, on MicCapture's transcription worker.
 * Only a bounded overlap goes through S1 again. Only that overlap can be revised. */
internal class RamblerContext(private val ranker: VoiceRanker) {
    private var previous = ""
    private var unfinished = false
    private val recent = linkedSetOf<String>()
    val terms get() = recent.toList().asReversed().flatMap(::variants).take(16)

    fun reset() {
        previous = ""
        unfinished = false
        recent.clear()
    }

    fun boundary(raw: String, wordBudget: Int = windowWords): Boundary {
        val join = unfinished && connects(raw)
        // Spend the budget on new speech first. Trim old context at a word
        // boundary, never partway through a surrogate pair or a word.
        val available = (wordBudget - token.findAll(raw).count()).coerceAtLeast(0)
        val starts = token.findAll(previous).map { it.range.first }.toList()
        val suffix = when {
            available == 0 -> ""
            starts.size <= available -> previous
            else -> previous.substring(starts[starts.size - available])
        }
        return Boundary(suffix, join, previous.isNotEmpty() && !unfinished)
    }

    /** Called after manual vocabulary and replacements. Only reconsider one
     * confusable spelling per section, with evidence earlier in this sentence.
     * Never consult editor contents or move anything into the personal dictionary. */
    fun resolve(text: String, boundary: Boundary, protected: List<String>, closeCall: String? = null): String {
        val before = if (boundary.join) boundary.prefix else ""
        val input = before + " " + boundary.start(text)
        val start = before.length + 1
        val available = linkedMapOf<String, String>()
        var tie: MatchResult? = null
        var duplicates = false
        for (match in word.findAll(input)) {
            val value = match.value
            if (technical(value)) {
                for (form in variants(value)) available[form.lowercase()] = form
            } else if (match.range.first >= start && value.length >= 3 && value.all { it in 'a'..'z' } &&
                protected.none { it.equals(value, true) }) {
                if (value == closeCall) {
                    if (tie != null) duplicates = true
                    tie = match
                }
                val form = available.values.singleOrNull { similar(it.lowercase(), value) }
                if (form != null) {
                    val left = input.substring(0, match.range.first).trim().takeLast(96)
                    if (ranker.prefers(left, value, form) == true) {
                        return text.replaceRange(match.range.first - start, match.range.last + 1 - start, form)
                    }
                    return text
                }
            }
            if (input.getOrNull(match.range.last + 1) in endings) available.clear()
        }
        val match = tie ?: return text
        val other = speechPairs[match.value] ?: return text
        if (duplicates) return text
        val left = input.substring(0, match.range.first).trim().takeLast(96)
        return if (left.isNotBlank() && ranker.prefers(left, match.value, other) == true)
            text.replaceRange(match.range.first - start, match.range.last + 1 - start, other)
        else text
    }

    /** Merge into this recording's private buffer before the single editor insertion. */
    fun append(output: StringBuilder, raw: String, formatted: String, boundary: Boundary) {
        boundary.appendTo(output, formatted)
        previous = rollingTail(output)
        unfinished = previous.isNotBlank() && raw.trimEnd().lastOrNull() !in endings &&
            previous.last() !in "!?…:\"" && '\n' !in formatted
        remember(raw)
    }

    fun remember(raw: String) {
        for (match in word.findAll(raw)) {
            if (!technical(match.value)) continue
            recent.remove(match.value)
            recent.add(match.value)
            if (recent.size > 12) recent.remove(recent.first())
        }
    }

    class Boundary(private val prior: String, val join: Boolean, private val ended: Boolean) {
        private var confirmedPeriod = false
        val prefix = if (join) prior.removeSuffix(".") else prior
        var revised = false
            private set
        private var firstWord = ""

        fun start(text: String): String = if (join && connector.containsMatchIn(text))
            text.replaceFirstChar { it.lowercaseChar() } else text

        fun input(tagged: String): String = when {
            prefix.isBlank() -> tagged
            join || prefix.last() in ".!?,:;" -> "$prefix ${start(tagged)}"
            else -> "$prefix. $tagged"
        }

        /** S1Rewrite has already validated the entire response. With an
         * unchanged prefix, keep the independent checks on the new section.
         * Otherwise format the entire validated span together, since even
         * word counts can change (e.g. "twenty two" becomes "22"). */
        fun extract(tagged: String, result: String): String? {
            revised = false
            confirmedPeriod = false
            if (prefix.isBlank()) return result
            val head = input(tagged).dropLast(tagged.length)
            if (result.startsWith(head)) {
                val tail = TranscriptGuard.checked(tagged, result.drop(head.length), true) ?: return null
                // endWithPeriod=false may have hidden a period at the old
                // end of the message. It is now internal and S1 kept it.
                confirmedPeriod = head == "$prior. "
                return tail
            }
            if (result.isBlank() || DictationText.phraseKey(result) == DictationText.phraseKey(prior)) return null
            revised = true
            firstWord = result.substringBefore(' ')
            return result
        }

        fun appendTo(output: StringBuilder, formatted: String) {
            if (revised) {
                // All work for one recording is serialized. Replace exactly
                // the suffix sent to the model, never text from the editor.
                check(output.endsWith(prior))
                output.setLength(output.length - prior.length)
                // Polished capitalizes isolated fragments, even when the
                // rolling window starts in the middle of a sentence.
                val restoreLowercase = prior.first().isLowerCase() && firstWord.firstOrNull()?.isLowerCase() == true &&
                    formatted.substringBefore(' ') == firstWord.replaceFirstChar { it.uppercaseChar() }
                output.append(if (restoreLowercase) formatted.replaceFirstChar { it.lowercaseChar() } else formatted)
            } else {
                if (output.isNotEmpty()) {
                    if (join && output.last() == '.') output.setLength(output.length - 1)
                    if (!join && (ended || confirmedPeriod) && output.last().isLetterOrDigit()) output.append('.')
                    output.append(' ')
                }
                output.append(start(formatted))
            }
        }
    }

    companion object {
        const val maxContext = 512
        const val windowWords = 105 // 45 s at 140 words/min
        const val shortWindowWords = 70 // 30 s when recognition used much of the Stop budget
        private val token = Regex("""\S+""")
        private val sentenceBreak = Regex("""[.!?…][”"’)]*\s+(?=\S)""")

        // A paragraph boundary also fences off lists and earlier formatted lines.
        fun rollingTail(output: CharSequence): String {
            val start = (output.length - maxContext).coerceAtLeast(0)
            var tail = output.substring(start).trimEnd()
            if (start > 0 && !output[start - 1].isWhitespace()) {
                val space = tail.indexOfFirst(Char::isWhitespace)
                if (space < 0) return ""
                tail = tail.substring(space + 1)
            }
            tail = tail.substringAfterLast('\n').trimStart()
            val cuts = sentenceBreak.findAll(tail).map { it.range.last + 1 }.toList()
            return if (cuts.size < 3) tail else tail.substring(cuts[cuts.size - 3])
        }

        fun connects(raw: String) = connector.containsMatchIn(raw.trimStart()) &&
            !newSentence.containsMatchIn(raw.trimStart())

        private val word = Regex("""(?<![\p{L}\p{N}_@/.'’-])[A-Za-z]{1,32}(?![\p{L}\p{N}_@/'’-]|\.[A-Za-z])""")
        private val connector = Regex("""^(?:[Ff]or|[Tt]o|[Oo]f|[Ww]ith|[Ff]rom|[Aa]nd|[Oo]r|[Bb]ut|[Bb]ecause|[Tt]hat|[Ww]hich|[Tt]han|[Ii]n|[Oo]n|[Aa]t)\b""")
        private val newSentence = Regex("""^(?:for (?:example|instance)|in (?:fact|summary)|on the other hand)\b""", RegexOption.IGNORE_CASE)
        private val endings = setOf('.', '!', '?', '…', '\n')
        private val acronym = Regex("[A-Z]{3,6}s?")
        fun technical(value: String): Boolean = acronym.matches(value) ||
            value.length in 4..32 && value.all { it in 'A'..'Z' || it in 'a'..'z' } &&
            value.any(Char::isLowerCase) && value.drop(1).any(Char::isUpperCase)
        fun variants(value: String): List<String> = if (acronym.matches(value)) {
            val base = value.removeSuffix("s")
            listOf(base, base + "s")
        } else listOf(value)

        // A weak final stop after a fricative or a common spelling of the same
        // sound. Arbitrary one-letter edits would change too many ordinary words.
        private fun similar(term: String, heard: String): Boolean {
            if (term == heard || term.endsWith('s') != heard.endsWith('s')) return false
            fun sound(s: String) = s.removeSuffix("s").removeSuffix("t").let { stem ->
                if (stem.endsWith('f') || stem.endsWith('s')) stem else s.removeSuffix("s")
            }.replace("ph", "f").replace("ck", "k")
            return sound(term) == sound(heard)
        }
    }
}

/** A common wall-clock limit measured from the checkmark, including prior queued
 * sections and ASR. Never cancel transcription to hit a cleanup deadline. */
internal fun cleanupExpired(stop: Long, now: Long, earlier: Boolean): Boolean =
    stop != 0L && now - stop >= if (earlier) 240_000_000L else 750_000_000L
