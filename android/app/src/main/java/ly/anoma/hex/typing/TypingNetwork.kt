package ly.anoma.hex.typing

import android.content.res.AssetManager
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
}

private const val VOCAB = 48128

/** Byte-level BPE from HexTypingLM-38M v1. IDs above the four reserved and 256 byte
 * tokens are in merge priority order. Reserved tokens are never parsed out of user text. */
internal class TypingTokens(source: InputStream) {
    private val bytes = IntArray(256)
    private val pairs = HashMap<Int, Int>(65536)
    private val words = HashMap<String, Int>()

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
                    words[word.decodeToString()] = id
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

    fun scores(logs: FloatArray) = TypingScores { word, unigram ->
        // Reject pieces much more common than the word (e.g. a prefix of longer words).
        fun probability(text: String): Double {
            val id = words[text] ?: return 0.0
            if (unigram - ln((id - 259).toDouble()) > 1.8) return 0.0
            return exp(logs[id].toDouble())
        }
        val capital = word.replaceFirstChar { it.uppercaseChar() }
        val p = probability(word) + if (capital == word) 0.0 else probability(capital)
        if (p > 0) -ln(p) else null
    }
}

/** Worker-confined KV state. Only immutable rows of log probabilities leave the worker. */
internal class TypingNetwork(private val weights: ByteBuffer, private val tokens: TypingTokens) : NeuralContext.Predictor {
    private val cache = ByteBuffer.allocateDirect(12 * 32 * 2 * 128 * 4)
    private var previous = intArrayOf()

    private external fun score(weights: ByteBuffer, cache: ByteBuffer, ids: IntArray, prefix: Int, logs: FloatArray): Boolean

    override fun predict(text: String): TypingScores {
        val ids = tokens.encode(text)
        var prefix = 0
        while (prefix < minOf(previous.size, ids.lastIndex) && previous[prefix] == ids[prefix]) prefix++
        val logs = FloatArray(VOCAB)
        check(score(weights, cache, ids, prefix, logs))
        previous = ids
        return tokens.scores(logs)
    }

    companion object {
        fun load(assets: AssetManager): TypingNetwork {
            System.loadLibrary("hextyping")
            val weights = assets.openFd("typing-lm/weights.bin").use { fd ->
                FileInputStream(fd.fileDescriptor).channel.use {
                    it.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.length)
                }
            }
            return TypingNetwork(weights, TypingTokens(assets.open("typing-lm/tokens.bin")))
        }
    }
}
