package ly.anoma.hex.speech

import ly.anoma.hex.diagnostics.lastDictationLines
import ly.anoma.hex.keyboard.undoLook
import org.junit.Assert.*
import org.junit.Test

class DevPlusStreamingTest {
    @Test fun recoveredKeyboardSectionsKeepTheUndoLabelAndReportEachFallbackOnce() {
        val notes = DictationNotes(DictationPlace.Keyboard)
        assertNull(notes.inserted(null))
        val timeout = "Intelligent reached its time limit. Kept Smart text."
        notes.decoded(null, RanOn.LowMemory)
        assertTrue(LOW_MEMORY_NOTE in notes.fallbacks)
        notes.decoded(LOW_MEMORY_NOTE, RanOn.LowMemory)
        notes.fallback(timeout)
        notes.decoded(null, RanOn.Npu)
        notes.fallback(timeout)
        assertTrue(undoLook(shared = notes.inserted(null) != null).label)
        val report = lastDictationLines(DictationTimes(DictationPlace.Keyboard, 32_000, 31_000,
            ModelAtTick.Loaded, 0, true, 31, 52, 190, 361, 0, null, RanOn.Npu, fallbacks = notes.fallbacks))
        assertEquals(listOf("  Fallback · $LOW_MEMORY_NOTE", "  Fallback · $timeout"),
            report.lines().filter { it.startsWith("  Fallback") })
        assertEquals("Stopped at 30 minutes", notes.inserted("Stopped at 30 minutes"))
        notes.failure = "Speech model unavailable"
        assertEquals("Some audio could not be transcribed", notes.inserted(null))
    }

    @Test fun thirtyMinutesStreamInOrderWithBoundedStandardAndParakeetTails() {
        for (parakeet in listOf(false, true)) {
            val audio = StreamingPcm(true, earlyPauses = parakeet, npu = parakeet, intelligent = parakeet)
            val cap = 16_000 * if (parakeet) 13 else 32
            val label = "parakeet=$parakeet"
            assertEquals(label, 1800 * 16_000, audio.limit)
            val frame = ShortArray(640)
            var processed = 0
            var sections = 0
            fun accept(snapshot: ShortArray) {
                assertTrue(label, snapshot.size <= cap)
                if (parakeet) assertTrue(label, snapshot.all { it.toInt() == 1234 })
                else for (i in snapshot.indices step 80) {
                    assertEquals(label, (1000 + (processed + i) / 640 % 20000).toShort(), snapshot[i])
                }
                processed += snapshot.size
                sections++
            }
            for (block in 0 until audio.limit / frame.size) {
                frame.fill(if (parakeet) 1234 else (1000 + block % 20000).toShort())
                audio.add(frame, frame.size, .1, ::accept)
                if (block == 31 * 25) assertTrue(label, processed > 0)
            }
            val remaining = audio.limit - processed
            assertTrue(label, if (parakeet) remaining <= cap else remaining < cap)
            if (parakeet) audio.finish()?.let(::accept) else accept(requireNotNull(audio.finish()))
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

    @Test fun parakeetKeepsQuietSpeechAndCutsInsideTheSustainedGap() {
        val audio = StreamingPcm(true, earlyPauses = true, npu = true)
        val sections = mutableListOf<ShortArray>()
        fun feed(frames: Int, value: Short) {
            val frame = ShortArray(640) { value }
            repeat(frames) { audio.add(frame, frame.size, value / 32768.0) { sections.add(it) } }
        }
        feed(7 * 25, 2000)
        feed(25, 90) // Soft speech below the old .004 threshold.
        assertTrue(sections.isEmpty())
        feed(10, 0)
        feed(100, 3000)
        feed(1, 0) // Lower-energy single frame must not displace the gap.
        feed(14, 3000)
        assertEquals(1, sections.size)
        assertEquals(16000, sections.single().count { it.toInt() == 90 })
        assertFalse(sections.single().any { it.toInt() == 3000 })
        assertEquals(114 * 640, audio.finish()!!.count { it.toInt() == 3000 })
    }
}
