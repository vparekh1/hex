package ly.anoma.hex.speech

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer
import java.nio.IntBuffer

/** Greedy token-and-duration decoding. A blank consumes time without updating the LSTM. */
internal fun tdtTokens(frames: Int, bias: ParakeetBias? = null, predict: (Int) -> Unit, join: (Int) -> FloatArray): List<Int> {
    val tokens = ArrayList<Int>()
    var frame = 0
    var symbols = 0
    predict(0)
    while (frame < frames) {
        val scores = join(frame)
        check(scores.size == 8198)
        var best = 0
        for (i in 1..8192) if (scores[i] > scores[best]) best = i
        var step = 0
        for (i in 1..4) if (scores[8193 + i] > scores[8193 + step]) step = i
        check(scores[best].isFinite() && scores[8193 + step].isFinite())
        best = bias?.choose(scores, best) ?: best
        if (best != 8192) {
            tokens.add(best)
            predict(best)
            if (++symbols < 10 && step == 0) continue
        }
        frame += maxOf(1, step)
        symbols = 0
    }
    return tokens
}

internal fun tdtVocabulary(lines: List<String>) = lines.mapIndexed { index, line ->
    check(line.substringAfterLast(' ').toInt() == index)
    if (index < 274 || index == 8192) "" else line.substringBeforeLast(' ').replace('▁', ' ')
}.also { check(it.size == 8193) }

internal fun passesParakeetProbe(text: String): Boolean {
    val words = text.lowercase().replace(Regex("[^a-z]+"), " ").trim()
    return words.contains("ask not what your country can do for you") &&
        words.substringAfter("for you", "").contains("what you can do for your country")
}

/** The decoder LSTM and joint head run many small steps per section. Keep them
 * on the CPU with the same graph settings used for the host transcription check. */
internal fun tdtCpuSession(env: OrtEnvironment, file: File): OrtSession =
    OrtSession.SessionOptions().use {
        it.setIntraOpNumThreads(2)
        it.setInterOpNumThreads(1)
        it.addConfigEntry("session.intra_op.allow_spinning", "0")
        it.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT)
        env.createSession(file.absolutePath, it)
    }

/** The three static exports from Qualcomm AI Hub Models 0.70.0. */
internal class ParakeetTdt(
    private val env: OrtEnvironment,
    private val pieces: List<String>,
    session: (String) -> OrtSession,
) : Closeable {
    private val features = ParakeetFeatures()
    private val normalized = pieces.map(ParakeetBias::normalize)
    private val encoder = session("encoder")
    private val decoder: OrtSession
    private val joint: OrtSession

    init {
        try {
            decoder = session("decoder")
            try {
                joint = session("joint")
            } catch (e: Throwable) {
                decoder.close()
                throw e
            }
        } catch (e: Throwable) {
            encoder.close()
            throw e
        }
    }

    override fun close() {
        try { joint.close() } finally { try { decoder.close() } finally { encoder.close() } }
    }

    private fun tensor(data: FloatArray, vararg shape: Long) =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape)

    private fun indices(data: IntArray) =
        OnnxTensor.createTensor(env, IntBuffer.wrap(data), longArrayOf(1, data.size.toLong()))

    private fun OrtSession.Result.read(name: String, output: FloatArray) {
        val values = (get(name).get() as OnnxTensor).floatBuffer
        check(values.remaining() == output.size)
        values.get(output)
        check(output[0].isFinite()) { "Nonfinite $name (${output.count { !it.isFinite() }} invalid values)" }
    }

    fun transcribe(pcm: ShortArray, hints: List<String> = emptyList(), closeCall: ((String) -> Unit)? = null,
                   encodedAt: (() -> Unit)? = null): String {
        val count = pcm.size / 160
        val encoded = FloatArray(165 * 640)
        tensor(features.extract(pcm), 1, 1320, 128).use { input ->
            // Fully masked padding rows produce NaNs in the exported attention softmax.
            // Keep zero feature padding visible, and decode only frames covered by real audio.
            indices(IntArray(1320) { 1 }).use { mask ->
                encoder.run(mapOf("input_features" to input, "attention_mask" to mask)).use {
                    it.read("encoder_out", encoded)
                }
            }
        }
        encodedAt?.invoke()
        val hidden = FloatArray(1280)
        val cell = FloatArray(1280)
        val prediction = FloatArray(640)
        val frame = FloatArray(640)
        val logits = FloatArray(8198)
        val bias = if (hints.isEmpty() && closeCall == null) null
            else ParakeetBias(normalized, hints, pieces.takeIf { closeCall != null })
        val ids = tdtTokens(count / 8, bias, predict = { token ->
            indices(intArrayOf(token)).use { id ->
                tensor(hidden, 2, 1, 640).use { h ->
                    tensor(cell, 2, 1, 640).use { c ->
                        decoder.run(mapOf("token_id" to id, "h_in" to h, "c_in" to c)).use {
                            it.read("decoder_out", prediction)
                            it.read("h_out", hidden)
                            it.read("c_out", cell)
                        }
                    }
                }
            }
        }, join = { index ->
            encoded.copyInto(frame, 0, index * 640, (index + 1) * 640)
            tensor(frame, 1, 1, 640).use { enc ->
                tensor(prediction, 1, 1, 640).use { dec ->
                    joint.run(mapOf("enc_frame" to enc, "dec_out" to dec)).use { it.read("logits", logits) }
                }
            }
            logits
        })
        bias?.closeCall()?.let { closeCall?.invoke(it) }
        return ids.joinToString("") { pieces[it] }.trim()
    }
}
