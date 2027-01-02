package ly.anoma.hex.speech

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Converts interleaved decoder buffers to the microphone's 16 kHz mono, 40 ms
 * blocks. Keep filter history and a rational sample clock across buffer boundaries. */
internal class RecordingPcm(private val rate: Int, private val channels: Int, private val format: Format,
                            private val emit: (ShortArray, Int) -> Unit) {
    enum class Format(val bytes: Int) {
        U8(1), S16(2), S24(3), S32(4), FLOAT(4);

        fun read(b: ByteBuffer): Float = when (this) {
            U8 -> ((b.get().toInt() and 255) - 128) * 256f
            S16 -> b.short.toFloat()
            S24 -> (b.get().toInt() and 255) / 256f + b.short
            S32 -> b.int / 65536f
            FLOAT -> b.float.let { if (it.isFinite()) it * 32768f else 0f }
        }
    }

    init {
        require(rate in 8000..192000 && channels in 1..8)
    }

    private val block = ShortArray(640)
    private var filled = 0
    private var frames = 0L
    private var position = 0L
    private val ring = FloatArray(256)
    private val radius = maxOf(16, rate / 2000)
    // Windowed sinc. Limit bandwidth before decimation so high frequencies
    // don't fold back into speech. No filtering on the native-rate path.
    private val kernels = if (rate == TARGET) emptyArray() else Array(128) { phase ->
        val cutoff = .92 * minOf(1.0, TARGET.toDouble() / rate)
        val taps = FloatArray(2 * radius) { i ->
            val x = i - radius + 1 - phase / 128.0
            val sinc = if (x == 0.0) cutoff else sin(PI * cutoff * x) / (PI * x)
            (sinc * (.5 + .5 * cos(PI * x / radius))).toFloat()
        }
        val sum = taps.sum()
        for (i in taps.indices) taps[i] /= sum
        taps
    }

    fun add(buffer: ByteBuffer) {
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        require(buffer.remaining() % (channels * format.bytes) == 0)
        while (buffer.hasRemaining()) {
            var sum = 0f
            repeat(channels) { sum += format.read(buffer) }
            val mono = sum / channels
            if (rate == TARGET) output(mono) else {
                ring[frames.toInt() and 255] = mono
                frames++
                while (position / TARGET + radius < frames) filtered()
            }
        }
    }

    private fun filtered() {
        val start = position / TARGET - radius + 1
        val taps = kernels[((position % TARGET) * kernels.size / TARGET).toInt()]
        var sample = 0f
        for (i in taps.indices) {
            val index = start + i
            if (index in 0 until frames) sample += ring[index.toInt() and 255] * taps[i]
        }
        output(sample)
        position += rate
    }

    private fun output(sample: Float) {
        block[filled++] = sample.coerceIn(-32768f, 32767f).roundToInt().toShort()
        if (filled == block.size) {
            emit(block, filled)
            filled = 0
        }
    }

    fun finish() {
        while (position < frames * TARGET) filtered()
        if (filled != 0) emit(block, filled)
    }

    private companion object { const val TARGET = 16000 }
}
