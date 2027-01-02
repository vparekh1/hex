package ly.anoma.hex.speech

import java.text.Normalizer
import java.util.Locale

/** S1-mini by Superwhisper uses a fixed control line, not free-form commands.
 * Both modes follow the selected style. Rambler removes adjacent repeated sentences
 * only after the model has punctuated them. Both modes allow number and punctuation changes.
 */
internal object TranscriptGuard {
    private const val system = "<|im_start|>system\nYou are a text normalizer for speech-to-text transcripts. " +
        "The input begins with a control line specifying the styling, structure, and context settings; " +
        "clean the transcript to match those settings and output only the cleaned text.<|im_end|>\n" +
        "<|im_start|>user\n"

    private fun prefix(style: Style) = system + when (style) {
        Style.Polished -> "[Styling: semi-formal] [Structure: prose] [Context: general]\n"
        Style.Casual -> "[Styling: semi-casual] [Structure: prose] [Context: general]\n"
        Style.Notes -> "[Styling: semi-formal] [Structure: lists] [Context: general]\n"
        Style.Verbatim -> error("Verbatim bypasses S1-mini")
    }

    // Q6_K tokenizes the final bracket and newline together. Preparing only the
    // bracket makes the native token-prefix comparison discard the entire context.
    fun prefill(style: Style = Style.Polished) = prefix(style).encodeToByteArray()

    fun prompt(text: String, style: Style = Style.Polished) = ("${prefix(style)}$text<|im_end|>\n" +
        "<|im_start|>assistant\n<think>\n\n</think>\n\n").encodeToByteArray()

    private val sentence = Regex("""(?:^|(?<=[.!?]))[ \t]*([^.!?\n]+\.)""")

    fun checked(original: String, output: String, ramble: Boolean): String? {
        val text = output.trim()
        if (!accept(original, text, ramble)) return null
        if (!ramble) return text
        var previous = ""
        var end = -1
        val shorter = sentence.replace(text) { match ->
            val current = match.groupValues[1]
            val duplicate = end == match.range.first && current == previous &&
                words(current).size >= 4 && current.none { it.isDigit() }
            previous = current
            end = match.range.last + 1
            if (duplicate) "" else match.value
        }
        return if (shorter != text && accept(original, shorter, true)) shorter else text
    }

    private val negations = setOf("not", "no", "never", "none", "nothing", "nobody", "nowhere", "neither", "nor", "cannot", "can't", "cant", "don't", "dont", "doesn't", "doesnt", "didn't", "didnt", "won't", "wont", "wouldn't", "wouldnt", "shouldn't", "shouldnt", "couldn't", "couldnt", "isn't", "isnt", "aren't", "arent", "wasn't", "wasnt", "weren't", "werent", "hasn't", "hasnt", "haven't", "havent", "hadn't", "hadnt", "mustn't", "mustnt", "needn't", "neednt", "ain't", "aint")
    private val people = setOf("i", "me", "my", "mine", "myself", "you", "your", "yours", "yourself", "we", "us", "our", "ours", "i'm", "i've", "i'll", "i'd", "you're", "you've", "you'll", "you'd", "we're", "we've", "we'll", "we'd")
    private val openers = setOf("yes", "yeah", "yep", "no", "nope", "sure", "okay", "ok", "certainly", "absolutely", "here", "here's", "sorry")
    private val preambles = listOf("here's the", "here is the", "cleaned transcript", "cleaned text")
    private val fillers = setOf("um", "uh", "er", "ah", "so", "well", "like")
    private val expansions = mapOf(
        "gonna" to listOf("going", "to"),
        "i'm" to listOf("i", "am"),
        "i've" to listOf("i", "have"),
        "i'll" to listOf("i", "will"),
        "i'd" to listOf("i", "would"),
        "you're" to listOf("you", "are"),
        "you've" to listOf("you", "have"),
        "you'll" to listOf("you", "will"),
        "you'd" to listOf("you", "would"),
        "we're" to listOf("we", "are"),
        "we've" to listOf("we", "have"),
        "we'll" to listOf("we", "will"),
        "we'd" to listOf("we", "would")
    )
    private val markers = listOf("no wait", "wait", "i mean", "actually", "scratch that", "sorry", "rather")
        .map { it.split(' ') }
    private val token = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N}']*")
    private val control = Regex("<\\||<\\s*/?think\\s*>|\\u0000", RegexOption.IGNORE_CASE)
    fun reserved(text: String) = control.containsMatchIn(text)

    private fun normalized(s: String) = Normalizer.normalize(s.trim(), Normalizer.Form.NFC)
        .lowercase(Locale.ROOT).replace('’', '\'')
    private fun words(s: String) = token.findAll(s).map { it.value.trimEnd('\'') }.toList()
    private fun expanded(w: List<String>) = w.flatMap { expansions[it] ?: listOf(it) }
    private fun negatives(w: List<String>) = w.filterIndexed { i, t ->
        t in negations && !(t == "no" && w.getOrNull(i+1) == "wait")
    }.groupingBy { it }.eachCount()

    private fun opener(w: List<String>): String? = when {
        w.take(2) == listOf("of", "course") -> "of course"
        w.firstOrNull() == "ok" -> "okay"
        else -> w.firstOrNull()?.takeIf { it in openers }
    }

    private fun keepsTail(a: List<String>, b: List<String>): Boolean {
        var start = -1
        var end = -1
        for (i in a.indices) for (m in markers) {
            val j = i + m.size
            if (j <= a.size && j > end && a.subList(i, j) == m) { end = j; start = i }
        }
        if (end !in 1 until a.size) return false
        val tail = a.drop(end)
        val k = b.size - tail.size
        return k in 0..start && start - k <= tail.size + 2 && b == a.take(k) + tail
    }

    fun accept(original: String, cleaned: String, ramble: Boolean = false): Boolean {
        val raw = original.trim()
        val out = cleaned.trim()
        if (raw.isEmpty() || out.isEmpty() || reserved(out)) return false
        if (out.codePointCount(0, out.length) > raw.codePointCount(0, raw.length) * 3 / 2 + 16) return false
        val x = normalized(raw)
        val y = normalized(out)
        val heard = words(x)
        val result = words(y)
        if (heard.isEmpty() || result.isEmpty() || negatives(heard) != negatives(result)) return false
        val a = expanded(heard)
        val b = expanded(result)
        if (b.size > a.size * 2 + 4) return false
        val ac = a.groupingBy { it }.eachCount()
        val bc = b.groupingBy { it }.eachCount()
        val added = b.count { it !in ac }
        val dropped = a.count { it !in bc }
        if (added > dropped || added > maxOf(2, a.size / if (ramble) 3 else 4)) return false
        if (people.any { (bc[it] ?: 0) > (ac[it] ?: 0) }) return false
        val hearFix = a.first() == "hear" && a.drop(1) == b.drop(1)
        val first = opener(b)
        if (first != null && first != opener(a.dropWhile { it in fillers }) && !(first == "here" && hearFix)) return false
        if (preambles.any { it in y && it !in x && !(hearFix && it == "here is the") }) return false
        val shared = bc.entries.sumOf { (t, n) -> minOf(n, ac[t] ?: 0) }
        if (shared * 2 < b.size) return false
        return (a.size <= 6 && b.size <= 3) || shared * (if (ramble) 3 else 2) >= a.size ||
            (added == 0 && keepsTail(a, b))
    }
}
