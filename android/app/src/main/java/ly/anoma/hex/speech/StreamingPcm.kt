package ly.anoma.hex.speech

import kotlin.math.sqrt

/** One microphone worker owns this rolling buffer. Each emitted section is a
 * private snapshot, safe to decode while AudioRecord continues filling it. */
internal class StreamingPcm(private val streaming: Boolean, private val rate: Int = 16_000,
                            private val earlyPauses: Boolean = false, private val npu: Boolean = false, rambler: Boolean = false) {
    val limit = rate * 60 * if (streaming) 30 else 1
    private val pcm = ShortArray(rate * if (streaming) 32 else 60)
    private var size = 0
    private var quiet = 0
    private var minimum = Double.MAX_VALUE
    private var split = 0
    // Leave headroom below the 13.19 s static v3 window, even at Stop immediately before a cut.
    private val quietRange = when {
        // Bound the last recognition + cleanup job even on CPU fallback.
        rambler -> 7 * rate..9 * rate
        npu -> 10 * rate..12 * rate
        else -> 27 * rate..30 * rate
    }
    var kept = 0
        private set

    // Split in the middle of a pause after 24 seconds. For continuous speech
    // choose the quietest recent block, retaining the tail for the next decode.
    fun add(block: ShortArray, n: Int, rms: Double, emit: (ShortArray) -> Unit) {
        block.copyInto(pcm, size, 0, n)
        size += n
        if (!streaming) return
        quiet = if (rms > .004) 0 else quiet + n
        if (size in quietRange && rms <= minimum) {
            minimum = rms
            split = size - n / 2
        }
        val end = when {
            // Give English cleanup a head start at sentence breaks. Never force
            // an earlier cut through continuous speech just to reduce latency.
            earlyPauses && size >= 5 * rate && quiet >= rate * 12 / 25 -> size - rate * 6 / 25
            size >= 24 * rate && quiet >= rate * 2 / 5 -> size - rate / 5
            size >= quietRange.last + rate -> split.takeIf { it > 0 } ?: quietRange.last
            else -> return
        }
        section(end)?.let(emit)
        pcm.copyInto(pcm, 0, end, size)
        size -= end
        quiet = 0
        minimum = Double.MAX_VALUE
        split = 0
    }

    fun finish() = section(size)

    private fun section(end: Int): ShortArray? {
        val edges = SpeechEdges(rate)
        val block = rate / 25
        var voiced = 0
        for (i in 0 until end step block) {
            val n = minOf(block, end - i)
            var energy = 0.0
            for (j in i until i + n) energy += pcm[j].toDouble() * pcm[j]
            val voice = sqrt(energy / n) / 32768.0 > .004
            if (voice) voiced += n
            edges.block(i, n, voice)
        }
        if (voiced < rate / 10) return null
        val span = speechSpan(edges.first, edges.last, end, rate)
        val count = span.last + 1 - span.first
        kept += count
        return ShortArray(maxOf(count, rate + rate / 10)).also {
            pcm.copyInto(it, 0, span.first, span.last + 1)
        }
    }
}
