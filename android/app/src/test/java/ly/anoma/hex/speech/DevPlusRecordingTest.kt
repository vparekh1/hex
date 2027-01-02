package ly.anoma.hex.speech

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.*
import org.junit.Test

class DevPlusRecordingTest {
    private fun convert(source: ShortArray, rate: Int, channels: Int, packet: Int): ShortArray {
        val result = ArrayList<Short>()
        val converter = RecordingPcm(rate, channels, RecordingPcm.Format.S16) { block, n ->
            assertTrue(n in 1..640)
            for (i in 0 until n) result.add(block[i])
        }
        for (i in source.indices step packet * channels) {
            val end = minOf(i + packet * channels, source.size)
            val data = ByteBuffer.allocate(2 * (end - i)).order(ByteOrder.LITTLE_ENDIAN)
            for (at in i until end) data.putShort(source[at])
            data.flip()
            converter.add(data)
        }
        converter.finish()
        return result.toShortArray()
    }

    @Test fun nativeMonoPreservesExactSamplesAndStereoAveragesWithoutOverflow() {
        val input = ShortArray(3223) { (it * 127).toShort() }
        assertArrayEquals(input, convert(input, 16000, 1, 51))
        assertArrayEquals(shortArrayOf(0,32767,-32768,100),
            convert(shortArrayOf(-50,50,32767,32767,-32768,-32768,0,200), 16000, 2, 2))
    }

    @Test fun stereoMusicAndVideoRatesKeepTimeAcrossIrregularDecoderPackets() {
        for (rate in listOf(8000, 44100, 48000, 96000)) {
            val input = ShortArray((rate + 1) * 2) { (12000 * sin(2 * PI * 500 * (it / 2) / rate)).toInt().toShort() }
            val result = convert(input, rate, 2, 257)
            assertArrayEquals(result, convert(input, rate, 2, 1024))
            assertEquals(16000 + (16000 + rate - 1) / rate, result.size)
            for (i in 32 until 15968 step 37)
                assertEquals(12000 * sin(2 * PI * 500 * i / 16000), result[i].toDouble(), 50.0)
        }
    }

    @Test fun rejectsAliasedHighFrequenciesAndIncompleteAudioFrames() {
        val high = ShortArray(4800) { (25000 * sin(2 * PI * 12000 * it / 48000)).toInt().toShort() }
        val result = convert(high, 48000, 1, 487).drop(32).dropLast(32)
        assertTrue(sqrt(result.sumOf { it.toDouble() * it } / result.size) < 100)
        assertThrows(IllegalArgumentException::class.java) {
            RecordingPcm(44100, 2, RecordingPcm.Format.S16) { _, _ -> }.add(ByteBuffer.allocate(3))
        }
    }

    @Test fun floatingPointOutputIsClampedAndShortTailFlushed() {
        val input = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
        listOf(-1.1f, 1f, 0f, .5f, Float.NaN).forEach { input.putFloat(it) }
        val out = mutableListOf<Short>()
        val pcm = RecordingPcm(16000, 1, RecordingPcm.Format.FLOAT) { block, n -> out.addAll(block.take(n)) }
        input.flip()
        pcm.add(input)
        pcm.finish()
        assertArrayEquals(shortArrayOf(-32768,32767,0,16384,0), out.toShortArray())
    }
}
