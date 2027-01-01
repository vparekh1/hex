package ly.anoma.hex.typing

import android.content.Context
import android.os.Build
import java.io.DataInputStream
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.text.Normalizer
import kotlin.math.exp
import kotlin.math.ln

/** Negative log probability of a whole word after a space. Null keeps the dictionary score. */
internal fun interface TypingScores {
    fun cost(word: String, unigram: Double): Double?
    fun topWords(): List<String> = emptyList()
}

private const val VOCAB = 48128

/** Byte-level BPE from HexTypingLM-38M v1. IDs above the four reserved and 256 byte
 * tokens are in merge priority order. Reserved tokens are never parsed out of user text. */
internal class TypingTokens(source: InputStream) {
    private val bytes = IntArray(256)
    private val pairs = HashMap<Int, Int>(65536)
    private val words = HashMap<String, Int>()
    private val spellings = arrayOfNulls<String>(VOCAB)

    init {
        DataInputStream(source.buffered()).use { input ->
            for (b in bytes.indices) bytes[b] = input.readUnsignedShort()
            for (id in 260 until VOCAB) {
                val left = input.readUnsignedShort()
                val right = input.readUnsignedShort()
                pairs[(left shl 16) or right] = id
                val size = input.readUnsignedByte()
                if (size > 0) {
                    val word = ByteArray(size)
                    input.readFully(word)
                    val spelling = word.decodeToString()
                    words[spelling] = id
                    if (spelling.all { it.isLetter() || it == '\'' }) spellings[id] = spelling
                }
            }
        }
    }

    private val pieces = Regex("""'s|'t|'re|'ve|'m|'ll|'d| ?\p{L}+| ?\p{N}+| ?[^\s\p{Z}\u0085\p{L}\p{N}]+|[\s\p{Z}\u0085]+""")

    fun encode(context: String): IntArray {
        val text = Normalizer.normalize(context.replace('’', '\''), Normalizer.Form.NFC)
        val ids = ArrayList<Int>()
        for (piece in pieces.findAll(text)) {
            val raw = piece.value.toByteArray()
            val part = IntArray(raw.size) { bytes[raw[it].toInt() and 255] }
            var size = part.size
            while (size > 1) {
                var best = VOCAB
                var at = -1
                for (i in 1 until size) {
                    val rank = pairs[(part[i - 1] shl 16) or part[i]] ?: continue
                    if (rank < best) { best = rank; at = i }
                }
                if (at < 0) break
                part[at - 1] = best
                part.copyInto(part, at, at + 1, size)
                size--
            }
            for (i in 0 until size) ids.add(part[i])
        }
        return intArrayOf(0) + ids.takeLast(31).toIntArray()
    }

    fun scores(logs: FloatArray, first: Boolean = false): TypingScores = object : TypingScores {
        // Called only on the prediction worker, once per requested boundary. Keep
        // a small shortlist without sorting or boxing the entire vocabulary.
        override fun topWords(): List<String> {
            if (first) return emptyList()
            val best = IntArray(48) { -1 }
            for (id in 260 until VOCAB) {
                if (spellings[id] == null || !logs[id].isFinite()) continue
                if (best.last() >= 0 && logs[id] <= logs[best.last()]) continue
                var i = best.lastIndex
                while (i > 0 && (best[i-1] < 0 || logs[id] > logs[best[i-1]])) {
                    best[i] = best[i-1]
                    i--
                }
                best[i] = id
            }
            return best.asSequence().filter { it >= 0 }.map { spellings[it]!!.lowercase() }.distinct().take(24).toList()
        }

        override fun cost(word: String, unigram: Double): Double? {
            // Reject pieces much more common than the word (e.g. a prefix of longer words).
            fun probability(text: String): Double {
                // The packed table has leading-space tokens. At line start use the
                // unspaced encoding and only score words represented by one token.
                val id = if (first) {
                    val ids = encode(text)
                    if (ids.size != 2) return 0.0
                    ids[1]
                } else words[text] ?: return 0.0
                if (id >= 260 && unigram - ln((id - 259).toDouble()) > 1.8) return 0.0
                return exp(logs[id].toDouble())
            }
            val capital = word.replaceFirstChar { it.uppercaseChar() }
            val p = probability(word) + if (capital == word) 0.0 else probability(capital)
            return if (p > 0) -ln(p) else null
        }
    }
}

/** One full native tile is four tokens. The Find X9 Ultra was faster on a single
 * core for incremental predictions and on four cores for a changed sentence. */
internal data class EnglishProfile(val short: Boolean = false, val long: Boolean = true) {
    fun parallel(newTokens: Int) = if (newTokens < 4) short else long

    companion object {
        private fun prefs(app: Context) = app.getSharedPreferences("typing-performance", Context.MODE_PRIVATE)
        private val identity get() = "fml-v2/" + Build.FINGERPRINT

        fun load(app: Context): EnglishProfile {
            val state = prefs(app)
            if (state.getString("device", null) != identity) return EnglishProfile()
            return EnglishProfile(state.getBoolean("short", false), state.getBoolean("long", true))
        }

        fun save(app: Context, profile: EnglishProfile) {
            prefs(app).edit().putString("device", identity).putBoolean("short", profile.short)
                .putBoolean("long", profile.long).apply()
        }
    }
}

/** Worker-confined KV state. Only immutable rows of log probabilities leave the worker. */
internal class TypingNetwork(private val weights: ByteBuffer, private val tokens: TypingTokens,
                             useElite: Boolean = false, private val profile: EnglishProfile = EnglishProfile()) : NeuralContext.Predictor {
    var accelerated = useElite
        private set
    private val cache = ByteBuffer.allocateDirect(12 * 32 * 2 * 128 * 4)
    private var previous = intArrayOf()

    private external fun score(weights: ByteBuffer, cache: ByteBuffer, ids: IntArray, prefix: Int, logs: FloatArray, fast: Boolean): Boolean

    override fun predict(text: String): TypingScores {
        return tokens.scores(logits(tokens.encode(text)), first = text.isEmpty())
    }

    // Speech terms often span several tokens. Score the complete spelling with
    // teacher forcing, sharing the prefix for both alternatives. At most seven
    // forward passes. Never reuse the keyboard's mutable state for a recording.
    fun prefersSpelling(context: String, heard: String, spelling: String, expired: () -> Boolean): Boolean {
        val voice = TypingNetwork(weights, tokens, accelerated, profile)
        val prefix = tokens.encode(context.takeLast(96).trimEnd())
        val a = tokens.encode(" $heard").drop(1)
        val b = tokens.encode(" $spelling").drop(1)
        if (a.size !in 1..4 || b.size !in 1..4 || expired()) return false
        val first = voice.logits(prefix)
        fun cost(ids: List<Int>): Double {
            var total = -first[ids.first()].toDouble()
            var input = prefix
            for (i in 1 until ids.size) {
                if (expired()) return Double.NaN
                input = if (input.size < 32) input + ids[i-1]
                    else intArrayOf(0) + input.copyOfRange(2, 32) + ids[i-1]
                total -= voice.logits(input)[ids[i]].toDouble()
            }
            return total
        }
        val original = cost(a)
        // A repeated technical term needs both a surprising recognition and
        // over twice its probability. For ordinary word pairs, the acoustic
        // scores must already be close and the language model must favor the
        // alternative by at least exp(3) (about 20 to 1).
        val technical = spelling.any(Char::isUpperCase)
        val floor = if (technical) 8.5 else 5.5
        val margin = if (technical) .85 else 3.0
        if (!original.isFinite() || original < floor) return false
        val alternative = cost(b)
        return alternative.isFinite() && alternative + margin < original
    }

    private fun logits(ids: IntArray): FloatArray {
        var prefix = 0
        while (prefix < minOf(previous.size, ids.lastIndex) && previous[prefix] == ids[prefix]) prefix++
        val logs = FloatArray(VOCAB)
        // Both paths store identical FP32 K/V layouts. Count only the uncached suffix.
        val parallel = accelerated && profile.parallel(ids.size - prefix)
        if (!score(weights, cache, ids, prefix, logs, parallel)) {
            // A failed kernel may have written only part of a layer.
            check(parallel)
            accelerated = false
            check(score(weights, cache, ids, 0, logs, false))
        }
        previous = ids
        return logs
    }

    companion object {
        fun supportsElite(language: String, soc: String) = language == "en" &&
            (soc.contains("SM8850", ignoreCase = true) || soc.contains("8 Elite Gen 5", ignoreCase = true))

        // Only the immutable vocabulary survives a field change. Never retain token IDs,
        // attention state or predictions in this shared table.
        @Volatile private var vocabulary: TypingTokens? = null

        fun load(app: Context, language: String, reference: Boolean = false, benchmark: Boolean = false): TypingNetwork {
            val assets = app.assets
            System.loadLibrary("hextyping")
            val weights = assets.openFd("typing-lm/weights.bin").use { fd ->
                FileInputStream(fd.fileDescriptor).channel.use {
                    it.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.length)
                }
            }
            val fast = !reference && supportsElite(language, Build.SOC_MODEL)
            val tokens = if (fast) vocabulary ?: TypingTokens(assets.open("typing-lm/tokens.bin")).also { vocabulary = it }
                else TypingTokens(assets.open("typing-lm/tokens.bin"))
            val profile = when {
                !fast -> EnglishProfile(false, false)
                benchmark -> EnglishProfile(true, true)
                else -> EnglishProfile.load(app)
            }
            return TypingNetwork(weights, tokens, fast, profile)
        }
    }
}
