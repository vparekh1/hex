package ly.anoma.hex.speech

import org.junit.Assert.*
import org.junit.Test

class DevPlusStreamingTest {
    @Test fun thirtyMinutesStreamInOrderWithBoundedStandardAndRamblerTails() {
        for (rambler in listOf(false, true)) {
            val audio = StreamingPcm(true, earlyPauses = rambler, npu = rambler, rambler = rambler)
            val cap = 16_000 * if (rambler) 10 else 32
            val label = "rambler=$rambler"
            assertEquals(label, 1800 * 16_000, audio.limit)
            val frame = ShortArray(640)
            var processed = 0
            var sections = 0
            fun accept(snapshot: ShortArray) {
                assertTrue(label, snapshot.size <= cap)
                if (rambler) assertTrue(label, snapshot.all { it.toInt() == 1234 })
                else for (i in snapshot.indices step 80) {
                    assertEquals(label, (1000 + (processed + i) / 640 % 20000).toShort(), snapshot[i])
                }
                processed += snapshot.size
                sections++
            }
            for (block in 0 until audio.limit / frame.size) {
                frame.fill(if (rambler) 1234 else (1000 + block % 20000).toShort())
                audio.add(frame, frame.size, .1, ::accept)
                if (block == 31 * 25) assertTrue(label, processed > 0)
            }
            val remaining = audio.limit - processed
            assertTrue(label, if (rambler) remaining <= cap else remaining < cap)
            if (rambler) audio.finish()?.let(::accept) else accept(requireNotNull(audio.finish()))
            assertEquals(label, audio.limit, processed)
            assertTrue(label, sections >= 60)
        }
    }

    @Test fun pausesCutOnlyAfterEnoughSpeechAndPreserveVoicedTails() {
        assertEquals(60 * 16000, StreamingPcm(false).limit)
        val silence = ShortArray(640)
        for (blocks in listOf(10, 5 * 25, 24 * 25)) {
            val early = blocks == 5 * 25
            val audio = StreamingPcm(true, earlyPauses = early)
            val voice = ShortArray(640) { 3000 }
            repeat(blocks) { audio.add(voice, voice.size, .1) { fail("cut during $blocks voiced blocks") } }
            if (blocks == 10) {
                assertEquals(17600, audio.finish()?.size)
                continue
            }
            val cuts = mutableListOf<Int>()
            repeat(if (early) 12 else 15) { i ->
                audio.add(silence, silence.size, 0.0) { section ->
                    if (early) assertEquals("brief hesitation", 11, i)
                    cuts += section.count { it.toInt() == 3000 }
                }
            }
            assertEquals("blocks=$blocks", listOf(blocks * voice.size), cuts)
            if (early) {
                voice.fill(4000)
                repeat(25) { audio.add(voice, voice.size, .1) { fail() } }
                assertEquals(16000, audio.finish()!!.count { it.toInt() == 4000 })
            } else assertNull(audio.finish())
        }
    }
}
