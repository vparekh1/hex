package ly.anoma.hex.speech

import org.junit.Assert.*
import org.junit.Test

class DevPlusStreamingTest {
    @Test fun continuousSpeechIsEmittedDuringCaptureAndKeptInOrder() {
        val audio = StreamingPcm(true)
        assertEquals(1800 * 16_000, audio.limit)
        val frame = ShortArray(640)
        var processed = 0
        var sections = 0
        fun accept(snapshot: ShortArray) {
            assertTrue(snapshot.size <= 32 * 16_000)
            for (i in snapshot.indices step 80) {
                assertEquals((1000 + (processed + i) / 640 % 20000).toShort(), snapshot[i])
            }
            processed += snapshot.size
            sections++
        }
        for (block in 0 until audio.limit / frame.size) {
            frame.fill((1000 + block % 20000).toShort())
            audio.add(frame, frame.size, .1, ::accept)
            if (block == 31 * 25) assertTrue(processed > 0)
        }
        assertTrue(processed > audio.limit - 32 * 16_000)
        accept(requireNotNull(audio.finish()))
        assertEquals(audio.limit, processed)
        assertTrue(sections >= 60)
    }

    @Test fun usesNaturalPauseAndSkipsSilentTail() {
        val audio = StreamingPcm(true)
        val voice = ShortArray(640) { 3000 }
        val silence = ShortArray(640)
        var count = 0
        repeat(24 * 25) { audio.add(voice, voice.size, .1) { fail() } }
        repeat(15) { audio.add(silence, silence.size, 0.0) { count++ } }
        assertEquals(1, count)
        assertNull(audio.finish())
    }

    @Test fun earlierPausesKeepSpeechOnBothSidesAndSkipBriefHesitation() {
        val audio = StreamingPcm(true, earlyPauses = true)
        val voice = ShortArray(640) { 3000 }
        val silence = ShortArray(640)
        repeat(8 * 25) { audio.add(voice, voice.size, .1) { fail() } }
        repeat(14) { audio.add(silence, silence.size, 0.0) { fail() } }
        var emitted = 0
        audio.add(silence, silence.size, 0.0) { emitted += it.count { sample -> sample.toInt() == 3000 } }
        assertEquals(8 * 16000, emitted)
        voice.fill(4000)
        repeat(25) { audio.add(voice, voice.size, .1) { fail() } }
        assertEquals(16000, audio.finish()!!.count { it.toInt() == 4000 })
    }

    @Test fun shortRecordingNeedsOnlyFinalDecode() {
        val audio = StreamingPcm(true)
        val voice = ShortArray(640) { 3000 }
        repeat(10) { audio.add(voice, voice.size, .1) { fail() } }
        assertEquals(17600, audio.finish()?.size)
        assertEquals(60 * 16000, StreamingPcm(false).limit)
    }
}
