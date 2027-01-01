package ly.anoma.hex.speech

import kotlin.math.*

/** NVIDIA v3 / Transformers ParakeetFeatureExtractor for the static Qualcomm export.
 * 16 kHz PCM, centered STFT, Slaney mel filters, sample variance over real frames only.
 * One instance belongs to the speech service's serial worker. */
internal class ParakeetFeatures {
    companion object {
        const val frames = 1320
        const val bins = 128
        const val limit = (frames - 1) * 160
    }
    private val real = FloatArray(512)
    private val imag = FloatArray(512)
    private val reversed = IntArray(512) { Integer.reverse(it) ushr 23 }
    private val cosine = FloatArray(256) { cos(it * PI / 256).toFloat() }
    private val sine = FloatArray(256) { -sin(it * PI / 256).toFloat() }
    private val window = FloatArray(400) { ((0.5 - 0.5 * cos(it * 2 * PI / 399)) / 32768).toFloat() }
    private val first = IntArray(bins)
    private val filters: Array<FloatArray>

    init {
        val step = ln(6.4) / 27
        val edge = DoubleArray(bins + 2) {
            val mel = it * (15 + ln(8.0) / step) / (bins + 1)
            if (mel < 15) mel * 200 / 3 else 1000 * exp(step * (mel - 15))
        }
        filters = Array(bins) { m ->
            val start = ceil(edge[m] / 31.25).toInt()
            first[m] = start
            FloatArray(min(257, ceil(edge[m + 2] / 31.25).toInt()) - start) {
                val hz = (start + it) * 31.25
                val up = (hz - edge[m]) / (edge[m + 1] - edge[m])
                val down = (edge[m + 2] - hz) / (edge[m + 2] - edge[m + 1])
                (2 * min(up, down).coerceAtLeast(0.0) / (edge[m + 2] - edge[m])).toFloat()
            }
        }
    }

    private fun power(pcm: ShortArray, center: Int) {
        real.fill(0f)
        imag.fill(0f)
        for (i in window.indices) {
            val n = center - 200 + i
            if (n in pcm.indices) {
                val sample = pcm[n] - if (n > 0) .97f * pcm[n - 1] else 0f
                real[reversed[i + 56]] = sample * window[i]
            }
        }
        var half = 1
        while (half < 512) {
            for (start in 0 until 512 step 2 * half) {
                var phase = 0
                for (i in start until start + half) {
                    val j = i + half
                    val x = real[j] * cosine[phase] - imag[j] * sine[phase]
                    val y = real[j] * sine[phase] + imag[j] * cosine[phase]
                    real[j] = real[i] - x
                    imag[j] = imag[i] - y
                    real[i] += x
                    imag[i] += y
                    phase += 256 / half
                }
            }
            half *= 2
        }
        for (i in 0..256) real[i] = real[i] * real[i] + imag[i] * imag[i]
    }

    fun extract(pcm: ShortArray): FloatArray {
        require(pcm.size in 1280..limit)
        val count = pcm.size / 160
        val out = FloatArray(frames * bins)
        val mean = DoubleArray(bins)
        for (frame in 0 until count) {
            power(pcm, frame * 160)
            for (m in filters.indices) {
                val filter = filters[m]
                var energy = 0f
                for (i in filter.indices) energy += filter[i] * real[first[m] + i]
                val value = ln(energy + 5.9604645e-8f)
                out[frame * bins + m] = value
                mean[m] += value.toDouble()
            }
        }
        for (m in 0 until bins) {
            val avg = mean[m] / count
            var sum = 0.0
            for (i in m until count * bins step bins) {
                val x = out[i] - avg
                sum += x * x
            }
            val scale = 1.0 / (sqrt(sum / (count - 1)) + 1e-5)
            for (i in m until count * bins step bins) out[i] = ((out[i] - avg) * scale).toFloat()
        }
        return out
    }
}
