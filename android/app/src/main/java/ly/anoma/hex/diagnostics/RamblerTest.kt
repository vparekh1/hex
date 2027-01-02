package ly.anoma.hex.diagnostics

import android.content.Context
import ly.anoma.hex.speech.*
import ly.anoma.hex.typing.NeuralContext
import ly.anoma.hex.typing.TypingNetwork
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/** Fixed inputs only. No microphone, current editor, personal vocabulary, or
 * user recordings. Run on the same serial worker as the other Labs tests. */
internal object RamblerTest {
    private const val opening = "Make the GIF keyboard use whatever the GBoard keyboard is using"
    private const val target = "$opening for GIFs"
    private const val birthday = "I made a GIF and bought birthday gifts"
    private const val comparative = "This is much faster than before"
    private data class Case(val name: String, val parts: List<String>, val expected: String, val tie: String? = null)
    private val cases = listOf(
        Case("Whole sentence", listOf("$opening For gifts"), target),
        Case("Pause after using", listOf(opening, "For gifts"), target),
        Case("Birthday control", listOf(birthday), birthday),
        Case("Simulated close call", listOf("This is much faster then before"), comparative, "then")
    )

    private fun ms(nanos: Long) = nanos / 1_000_000
    private fun now() = System.nanoTime()
    private fun checkActive(cancelled: () -> Boolean) {
        if (cancelled()) throw CancellationException()
    }

    /** Feed the same 40 ms recorder blocks, preserving the time each section
     * would be available. The final callback always represents the Stop barrier. */
    fun split(pcm: ShortArray, npu: Boolean = false, emit: (ShortArray?, Long, Boolean) -> Unit) {
        val stream = StreamingPcm(true, earlyPauses = true, npu = npu, intelligent = true)
        var at = 0
        val block = ShortArray(640)
        while (at < pcm.size) {
            val n = minOf(block.size, pcm.size - at)
            pcm.copyInto(block, 0, at, at + n)
            at += n
            var energy = 0.0
            for (i in 0 until n) energy += block[i].toDouble() * block[i]
            stream.add(block, n, sqrt(energy / n) / 32768) { emit(it, at * 62500L, true) }
        }
        emit(stream.finish(), pcm.size * 62500L, false)
    }

    fun run(app: Context, nextJob: () -> Long, progress: (String) -> Unit, cancelled: () -> Boolean): String {
        if (!S1Model.installed(app)) return "Download S1-mini in Dictation to run the Rambler test."
        if (S1Worker.current(app).testing || S1Worker.benchmark.value != null)
            return "Wait for the S1-mini check to finish and try again."
        val neural = NeuralContext { TypingNetwork.load(app, it) }
        val ranker = VoiceRanker(neural::prefersSpelling)
        val options = SpeechOptions(Style.Polished, DictationLanguage.English, clean = true, translate = false,
            endWithPeriod = false, fastEnglish = true, npuEnglish = NpuSpeech.enabled(app),
            cleanupMode = CleanupMode.Intelligent, ramblerRanker = ranker)
        try {
            val report = StringBuilder("Intelligent and Rambler · English · Initial S1-mini backend · ${S1Worker.current(app).engine.label}\n")
            report.appendLine("Fixed text checks, including a simulated then/than acoustic tie. No microphone.")
            DevPlusCleanup.prepare(app, options)
            val warmStart = now()
            val warm = neural.prepareSpeech()
            val ready = try {
                warm?.get(2, TimeUnit.SECONDS)
                warm != null
            } catch (_: Exception) { false }
            report.appendLine("38M warm-up · ${if (ready) "${ms(now() - warmStart)} ms" else "unavailable"}")
            var passed = 0
            for ((i, case) in cases.withIndex()) {
                checkActive(cancelled)
                progress("Text ${i + 1}/${cases.size} · ${case.name}")
                val session = RamblerSession(ranker)
                val out = StringBuilder()
                var hint = false
                for ((index, part) in case.parts.withIndex()) {
                    checkActive(cancelled)
                    val input = session.recognition(options) {}
                    val hints = if (input.npuEnglish) NpuHints.forSection(input) else input.decoderHints
                    hint = hint || "GIFs" in hints
                    session.append(app, options, out, part, RanOn.Npu, case.tie, index < case.parts.lastIndex,
                        stop = { 0L }, cancelled = cancelled, note = {})
                }
                val stats = session.stats
                val ok = out.toString() == case.expected && stats.comparisons == 1 &&
                    stats.changes == (if (case.expected == birthday) 0 else 1) &&
                    (case.parts.size == 1 || hint && stats.joins == 1 && stats.overlaps == 1)
                if (ok) passed++
                report.appendLine("${case.name} · ${if (ok) "pass" else "check"} · $out")
                if (case.parts.size > 1) report.appendLine("  GIFs in next decoder hints · ${if (hint) "yes" else "no"}")
                report.appendLine("  ${stats.summary()}")
            }
            report.appendLine("$passed/${cases.size} wording and context checks passed. S1-mini coverage is shown separately.")
            checkActive(cancelled)
            if (ModelStore.english.installed(app) == null)
                return report.append("Download Faster English dictation in Labs to include the audio test.").toString()
            progress("Streaming the bundled English clip…")
            val pcm = app.assets.open("speed-test.wav").use { checkNotNull(wavSamples(it.readBytes())) }
            val speech = LocalSpeech(app)
            val session = RamblerSession(ranker)
            val out = StringBuilder()
            val raw = mutableListOf<String>()
            val engines = mutableSetOf<RanOn>()
            var recognition = 0L
            var beforeStop = 0
            val start = now()
            val stop = start + pcm.size * 62500L
            speech.prepare(options)
            DevPlusCleanup.prepare(app, options)
            split(pcm, options.npuEnglish) { samples, offset, more ->
                // A slow first decode can overlap Stop. Never restart the clock.
                while (now() < start + offset) {
                    checkActive(cancelled)
                    Thread.sleep(ms(start + offset - now()).coerceIn(1, 40))
                }
                checkActive(cancelled)
                if (samples == null) return@split
                progress(if (more) "Processing speech before Stop…" else "Finishing the last section…")
                var tie: String? = null
                val input = session.recognition(options) { tie = it }
                val job = nextJob()
                val began = now()
                val heard = speech.decode(samples, samples.size, input, job)
                recognition += now() - began
                checkActive(cancelled)
                val engine = speech.spent(job)?.ran
                if (engine != null) engines.add(engine)
                val text = heard.text?.takeIf { it.isNotBlank() } ?: error("Missing clip transcript")
                raw.add(text)
                session.append(app, options, out, text, engine, tie, more, { stop }, cancelled, {}, samples.size / 16)
                if (now() < stop) beforeStop++
                if (more && now() < stop) DevPlusCleanup.prepare(app, options)
            }
            session.flush(app, options, out, engines.lastOrNull(), false, { stop }, cancelled, {})
            val wait = ms(now() - stop).coerceAtLeast(0)
            checkActive(cancelled)
            report.appendLine("\nBundled 11 s clip · ${engines.joinToString { if (it == RanOn.Npu) "Parakeet NPU" else if (it == RanOn.Faster) "Faster English CPU" else "Standard ($it)" }}")
            report.appendLine("$beforeStop of ${raw.size} chunks decoded before Stop. Speech recognition ${ms(recognition)} ms total.")
            report.appendLine("Stop to text ready $wait ms · ${if (wait < 800) "under 800 ms" else "800 ms or more"}")
            report.appendLine("  ${session.stats.summary()}")
            report.appendLine("Intelligent · $out")
            val punctuation = Regex("""for you[.!?]\s+Ask""", RegexOption.IGNORE_CASE).containsMatchIn(out)
            report.appendLine("Sentence break before “Ask” · ${if (punctuation) "pass" else "check"}")
            // Time a fresh, unrestricted cleanup of precisely the same ASR text.
            // This comparison is never run on the user's own recording.
            progress("Comparing a single cleanup of the full clip…")
            val whole = RamblerSession(ranker)
            val result = StringBuilder()
            val began = now()
            whole.append(app, options.copy(cleanupMode = CleanupMode.Rambler), result, raw.joinToString(" "), engines.lastOrNull(), null,
                more = false, stop = { 0L }, cancelled = cancelled, note = {})
            val elapsed = ms(now() - began)
            checkActive(cancelled)
            report.appendLine("Whole transcript cleanup alone $elapsed ms · ${if (whole.stats.accepted == 1) "S1-mini used" else "fallback"}")
            report.appendLine("Rambler · $result")
            report.appendLine("Final S1-mini backend · ${S1Worker.current(app).engine.label}")
            report.append("Clip timing excludes microphone shutdown and editor insertion. See Last dictation for the real wait.")
            return report.toString()
        } finally { neural.close() }
    }
}
