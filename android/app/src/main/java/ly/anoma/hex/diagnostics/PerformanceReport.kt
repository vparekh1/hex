package ly.anoma.hex.diagnostics

import android.content.Context
import android.os.Build
import android.os.PowerManager
import ly.anoma.hex.BuildConfig
import ly.anoma.hex.keyboard.ClipboardRules
import ly.anoma.hex.keyboard.JustCopied
import ly.anoma.hex.speech.S1Worker
import ly.anoma.hex.typing.*
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Dev Plus only. Runs on the diagnostics executor with its own models, fixed inputs and no editor. */
internal object PerformanceReport {
    private val examples = "hello really keyboard working swiping meeting project phone instead recent message tonight".split(' ')
    private val grid = KeyGrid(buildMap {
        listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").forEachIndexed { row, keys ->
            keys.forEachIndexed { i, letter ->
                put(letter, KeyPoint((i + (10 - keys.length) / 2.0) * 40, row * 56.0))
            }
        }
    }, 40.0, 56.0)

    fun run(app: Context, activity: String, progress: (String) -> Unit, cancelled: () -> Boolean): String {
        val start = System.nanoTime()
        val power = app.getSystemService(PowerManager::class.java)
        val result = StringBuilder()
        result.appendLine("Hex Dev Plus performance · ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        result.appendLine("${Build.MANUFACTURER} ${Build.MODEL} · ${Build.SOC_MODEL} · Android ${Build.VERSION.RELEASE}")
        result.appendLine("Power saver ${power.isPowerSaveMode} · thermal status ${power.currentThermalStatus}")
        result.appendLine("Fixed English data · reference → current implementation on this build")
        result.appendLine("Warm median of 5 batches unless noted. Times exclude the editor and display.")
        val model by lazy { TypingModel.asset(app.assets, "en") }
        fun section(title: String, run: () -> String) {
            if (cancelled()) throw CancellationException()
            progress(title)
            result.appendLine()
            val text = try { run() }
            catch (e: CancellationException) { throw e }
            catch (_: LinkageError) { "$title · skipped, native library unavailable" }
            catch (e: Exception) { "$title · failed (${e.javaClass.simpleName})" }
            result.appendLine(text)
        }
        section("1/8 · English predictions") { TypingPerformance.report(model, cancelled) }
        section("2/8 · Tap corrections") { taps(model, cancelled) }
        section("3/8 · English swipes") { swipes(model, cancelled, android.os.Debug::threadCpuTimeNanos) }
        section("4/8 · Contact names") { contacts(model, cancelled) }
        section("5/8 · Dictionary and personalized swipes") { PersonalPerformance.report(model, cancelled) }
        section("6/8 · Emoji and clipboard") {
            val emoji = app.assets.open(EmojiSearch.ASSET).bufferedReader().useLines { EmojiSearch.parse(it) }
            previews(emoji, cancelled)
        }
        section("7/8 · 38M previous-word corrections") {
            repairs(model, TypingNetwork.load(app, "en"), cancelled)
        }
        section("8/8 · S1-mini cleanup") { S1Worker.performanceReport(app, cancelled) }
        result.appendLine().appendLine(activity)
        result.appendLine("Final thermal status ${power.currentThermalStatus} · test took ${(System.nanoTime() - start) / 1_000_000} ms")
        return result.toString()
    }

    internal fun taps(model: TypingModel, cancelled: () -> Boolean): String {
        val decoder = SpatialDecoder(model)
        val start = System.nanoTime()
        val index = EnglishTapIndex.build(model) ?: return "English tap index unavailable"
        val built = (System.nanoTime() - start) / 1e6
        val words = examples + listOf("jrllo", "tommorow", "teh", "dont", "swipong", "recieve")
        val taps = words.map { word -> word.map { grid.centres.getValue(it) }.map { decoder.score(grid, it.x, it.y) } }
        val previous = model.index("the")
        fun decide(i: Int, selected: EnglishTapIndex?): SpatialDecoder.Decision {
            model.tapIndex = selected
            return decoder.decide(words[i], taps[i], previous, false)
        }
        // This model is isolated. Never toggle the live keyboard's index.
        val line = TypingPerformance.compare("Tap corrections", words.size, cancelled,
            { decide(it, null) }, { decide(it, index) }) { a, b -> a == b }
        return String.format(Locale.ROOT, "Build English tap index %.2f ms\n%s", built, line)
    }

    private class Path(word: String) {
        val x = DoubleArray(word.length) { grid.centres.getValue(word[it]).x }
        val y = DoubleArray(word.length) { grid.centres.getValue(word[it]).y }
        val time = DoubleArray(word.length) { it * 0.075 }

        fun read(reader: SwipeReader, previous: String, limit: Int): Pair<SwipeDecoder.Reading, List<String>> {
            val reading = reader.decode(x, y, time, x.size, grid, previous, limit)
            return reading to reader.ranked(reading.candidates, previous)
        }
    }

    internal fun swipes(model: TypingModel, cancelled: () -> Boolean, cpuTime: (() -> Long)? = null): String {
        val decoder = SpatialDecoder(model)
        val paths = examples.map(::Path)
        val scan = SwipeReader(decoder, reference = true).apply { prepare(false) }
        val fast = SwipeReader(decoder).apply { prepare(false) }
        return listOf(8, 16).joinToString("\n") { limit ->
            TypingPerformance.compare("Swipe scan + sort → indexed ($limit candidates)", paths.size, cancelled,
                { paths[it].read(scan, "the", limit) }, { paths[it].read(fast, "the", limit) }, cpuTime) { a, b -> a == b }
        }
    }

    internal fun contacts(model: TypingModel, cancelled: () -> Boolean): String {
        val decoder = SpatialDecoder(model)
        val names = listOf("Alice", "Carol", "Eric", "Mary", "Helen", "Peter")
        val data = SwipeContacts.from((names + List(994) { "Zora" + it.toString(26).map { c ->
            'a' + c.digitToInt(26)
        }.joinToString("") }).asSequence().map { it to null })
        val paths = names.map { Path(it.lowercase()) }
        val cues = listOf("call", "text", "meet", "ask", "dear", "hello")
        fun read(i: Int, cached: Boolean): Pair<SwipeDecoder.Reading, List<String>> {
            val cue = cues[i]
            val choices = data.forText("$cue ")
            val reader = if (cached) data.reader(decoder, choices, cue, false)
                else SwipeReader(decoder, choices).apply { prepare(false, cue) }
            return paths[i].read(reader, cue, 16)
        }
        return TypingPerformance.compare("Contact setup + swipe (1,000 synthetic names)", paths.size, cancelled,
            { read(it, false) }, { read(it, true) }) { a, b -> a == b }
    }

    internal fun previews(emoji: EmojiSearch, cancelled: () -> Boolean): String {
        val queries = listOf("h", "he", "heart", "red h", "laugh", "face", "fire", "dog", "ok", "birthday", "love", "party")
        val search = TypingPerformance.compare("Emoji search", queries.size, cancelled,
            { emoji.scan(queries[it]) }, { emoji.search(queries[it]) }) { a, b -> a == b }
        val inputs = List(12) { "  Test $it \r\n" + " Model timing for a synthetic recording \n".repeat(160) }
        val chip = TypingPerformance.compare("Clipboard label + visible lines (161 lines)", inputs.size, cancelled, {
            val lines = inputs[it].lines().map(String::trim).filter(String::isNotEmpty)
            lines.first() to lines.take(4).joinToString("\n")
        }, { JustCopied.label(inputs[it]) to ClipboardRules.preview(inputs[it]) }) { a, b -> a == b }
        return "$search\n$chip"
    }

    private data class Repair(val choice: String?, val nanos: Long, val cpu: Long, val calls: Int)

    /** Compare only the current boundary including repair. Both prior boundaries must finish first. */
    internal fun repairs(model: TypingModel, network: NeuralContext.Predictor, cancelled: () -> Boolean,
                         cpuTime: () -> Long = { android.os.Debug.threadCpuTimeNanos() }): String {
        val cases = listOf("The dog wagged its tale today tail", "Please send me the right answer night",
            "It was a good time to dime", "I will meet you over their tonight there")
        val calls = AtomicInteger()
        val predictor = NeuralContext.Predictor { calls.incrementAndGet(); network.predict(it) }
        val contexts = listOf(false, true).map { reuse -> NeuralContext(reuse) { predictor }.forLanguage("en") }
        fun run(text: String, index: Int): Repair {
            val context = contexts[index]
            val words = text.split(" ")
            val prefix = words.dropLast(3).joinToString(" ") + " "
            val (first, second, alternative) = words.takeLast(3)
            val repair = EnglishRepair(prefix, first, second, listOf(EnglishRepair.Option(alternative, 0.0)), model)
            var choice: String? = null
            var cpu = 0L
            fun boundary(s: String, compare: Boolean) {
                if (cancelled()) throw CancellationException()
                val done = CountDownLatch(1)
                context.prefetch(s, true)
                context.atBoundary(s) { _, p ->
                    if (compare) {
                        choice = repair.choose(p)
                        cpu = cpuTime() - cpu
                    } else cpu = cpuTime()
                    done.countDown()
                }
                check(done.await(3, TimeUnit.SECONDS))
            }
            boundary(prefix, false)
            boundary(prefix + first + " ", false)
            val before = calls.get()
            val start = System.nanoTime()
            boundary("$prefix$first $second ", true)
            return Repair(choice, System.nanoTime() - start, cpu, calls.get() - before)
        }
        try {
            val results = Array(2) { mutableListOf<Repair>() }
            for (i in -1 until cases.size * 2) {
                val index = i.coerceAtLeast(0) % cases.size
                val a = if (i >= cases.size) 1 else 0
                for (j in listOf(a, 1 - a)) {
                    val trial = run(cases[index], j)
                    if (i >= 0) results[j].add(trial)
                }
            }
            val (old, new) = results
            fun ms(v: Long) = String.format(Locale.ROOT, "%.2f", v / 1e6 / old.size)
            val ratio = String.format(Locale.ROOT, "%.2f×", old.sumOf { it.nanos }.toDouble() / new.sumOf { it.nanos }.coerceAtLeast(1L))
            val matched = old.indices.count { old[it].choice == new[it].choice }
            return "38M previous-word repair · ${old.size} trials · mean ms per boundary\n" +
                "Wall ${ms(old.sumOf { it.nanos })} → ${ms(new.sumOf { it.nanos })} ms · " +
                (if (matched == old.size) "$ratio · " else "MISMATCH · ") +
                "worker CPU ${ms(old.sumOf { it.cpu })} → ${ms(new.sumOf { it.cpu })} ms\n" +
                "Model calls ${old.sumOf { it.calls }} → ${new.sumOf { it.calls }} · decisions matched $matched/${old.size}"
        } finally { contexts.forEach { it.close() } }
    }
}
