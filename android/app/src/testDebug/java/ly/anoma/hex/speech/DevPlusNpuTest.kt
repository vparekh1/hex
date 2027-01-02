package ly.anoma.hex.speech

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory

class DevPlusNpuTest {
    @Test fun matchesIndependentSlaneyStftAndDoesNotNormalizePadding() {
        val audio = ShortArray(16000) { (it * 7919 % 32767 - 16383).toShort() }
        val values = ParakeetFeatures().extract(audio)
        // Reference generated with NumPy rfft and a centered 400-point Hann window.
        assertEquals(0.785695f, values[0], .002f)
        assertEquals(0.736386f, values[15 * 128 + 18], .002f)
        assertEquals(-0.450673f, values[69 * 128 + 65], .002f)
        assertEquals(0.048854f, values[99 * 128 + 127], .002f)
        assertTrue(values.drop(100 * 128).all { it == 0f })
        assertTrue(ParakeetFeatures().extract(ShortArray(16000)).all { it == 0f })
    }

    @Test fun blankReusesStateAndDurationZeroCanEmitMoreThanOnce() {
        var n = 0
        val visits = mutableListOf<Int>()
        val updates = mutableListOf<Int>()
        val result = tdtTokens(6, predict = { updates.add(it) }) { frame ->
            visits.add(frame)
            val step = n++
            FloatArray(8198).apply {
                this[listOf(8192, 542, 817, 8192)[step]] = 2f
                this[8193 + listOf(0, 0, 3, 2)[step]] = 1f
            }
        }
        assertEquals(listOf(0, 1, 1, 4), visits)
        assertEquals(listOf(0, 542, 817), updates)
        assertEquals(listOf(542, 817), result)
        assertEquals(10, tdtTokens(1, predict = {}) { FloatArray(8198) }.size)
    }

    @Test fun probeRequiresBothPhrasesAndNegation() {
        val probe = "Ask not what your country can do for you. Ask what you can do for your country."
        assertTrue(passesParakeetProbe(probe))
        assertFalse(passesParakeetProbe(probe.replace(" not", "")))
        assertFalse(passesParakeetProbe(probe.substringBefore('.')))
        val vocab = tdtVocabulary(File("src/debug/assets/parakeet.tokens").readLines())
        assertEquals("", vocab[8192])
        assertEquals(" d", vocab[276])
    }

    @Test fun verifiedArchivePreservesExternalWeightsAndRejectsEscapes() {
        val temp = createTempDirectory().toFile()
        try {
            val bundle = File(temp, "weights.zip")
            val dir = File(temp, "installed")
            fun archive(names: List<String>) = ZipOutputStream(bundle.outputStream()).use { out ->
                for (name in names) {
                    out.putNextEntry(ZipEntry(name))
                    out.write(1)
                    out.closeEntry()
                }
            }
            archive(listOf("../escape"))
            assertTrue(runCatching { unpackTdt(bundle, dir) }.isFailure)
            assertFalse(File(temp, "escape").exists())
            archive(listOf("encoder.onnx", "joint.onnx"))
            assertTrue(runCatching { unpackTdt(bundle, dir) }.isFailure)
            assertFalse(dir.exists())
            archive(listOf("encoder.onnx/encoder.onnx", "encoder.onnx/weights.bin", "decoder.onnx", "joint.onnx"))
            unpackTdt(bundle, dir)
            assertEquals(3, tdtFiles(dir).size)
            assertTrue(File(dir, "encoder.onnx/weights.bin").isFile)
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test fun upgradeKeepsOptInAndRebuildsOnlyMissingOrIncompatibleEncoders() {
        val dir = createTempDirectory().toFile()
        try {
            val cache = File(dir, "parakeet-qnn")
            val encoder = File(cache, "encoder.onnx")
            val identity = "model-runtime-firmware"
            fun state(selected: String? = identity, compiled: String? = identity, failed: String? = null,
                      current: String = identity, installed: Boolean = true) =
                tdtState(selected, compiled, failed, current, installed, tdtEncoderReady(cache))

            // Build 33 saved a verified preference but Android removed its code cache.
            assertEquals(TdtState.Off, state(selected = null))
            assertEquals(TdtState.Rebuild, state())
            assertTrue(cache.mkdir())
            assertTrue(encoder.createNewFile())
            assertEquals(TdtState.Rebuild, state())
            encoder.writeText("graph")
            assertEquals(TdtState.Rebuild, state(compiled = null))
            assertEquals(TdtState.Ready, state())
            assertEquals(TdtState.Off, state(selected = null))
            assertEquals(TdtState.Rebuild, state(current = "new-runtime"))
            assertEquals(TdtState.Rebuild, state(current = "new-firmware"))
            assertEquals(TdtState.Retry, state(installed = false))
            assertEquals(TdtState.Retry, state(compiled = null, failed = identity))
            assertEquals(TdtState.Rebuild, state(compiled = null, failed = identity, current = "new-firmware"))
            assertEquals(TdtState.Off, state(selected = null, installed = false))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun onlyTheEncoderUsesQnnAndReopensFromTheCompiledCache() {
        val cache = File("parakeet-qnn")
        val models = listOf("encoder", "decoder", "joint").associateWith { File("model/${it}_onnx/$it.onnx") }
        val encoder = tdtGraph("encoder", models, cache, compile = true)
        assertTrue(encoder.npu)
        assertEquals(models["encoder"], encoder.file)
        assertEquals(File(cache, "encoder.onnx"), encoder.saveTo)
        val runtime = tdtGraph("encoder", models, cache, compile = false)
        assertTrue(runtime.npu)
        assertEquals(encoder.saveTo, runtime.file)
        assertNull(runtime.saveTo)
        for (part in listOf("decoder", "joint")) {
            for (compile in listOf(true, false)) {
                val graph = tdtGraph(part, models, cache, compile)
                assertFalse(graph.npu)
                assertNull(graph.saveTo)
                assertEquals(models[part], graph.file)
            }
        }
    }

    @Test fun streamingWindowsAlwaysFitAtStopAndPreserveContinuousAudio() {
        val audio = StreamingPcm(true, earlyPauses = true, npu = true)
        val signal = ShortArray(640) { 1234 }
        var samples = 0
        fun checkSection(pcm: ShortArray) {
            assertTrue(pcm.size <= ParakeetFeatures.limit)
            samples += pcm.count { it.toInt() == 1234 }
        }
        repeat(25 * 300) { audio.add(signal, signal.size, .04, ::checkSection) }
        assertTrue(samples > 280 * 16000)
        audio.finish()?.let(::checkSection)
        assertEquals(300 * 16000, samples)
    }

    @Test fun npuRoutingProtectsOtherLanguagesAndRetriesOriginalAudio() {
        val audio = shortArrayOf(42)
        var cpu = 0
        var npu = 0
        var cancelled = false
        fun run(engine: Engine, result: String?) = transcribe(engine, audio, 1, { cancelled },
            english = { pcm, _ -> assertSame(audio, pcm); cpu++; EnglishResult.Text("cpu") },
            standard = { _, _ -> "standard" },
            npu = { npu++; result })
        assertEquals(RanOn.Standard, run(Engine.Standard, "wrong").ran)
        assertEquals(0, npu)
        assertEquals(Decoded("npu", RanOn.Npu), run(Engine.English, "npu"))
        assertEquals(0, cpu)
        assertEquals(Decoded("cpu", RanOn.Faster), run(Engine.English, null))
        assertEquals(Decoded("cpu", RanOn.Faster), run(Engine.English, " "))
        cancelled = true
        assertNull(run(Engine.English, null).text)
        assertEquals(2, cpu)
    }
}
