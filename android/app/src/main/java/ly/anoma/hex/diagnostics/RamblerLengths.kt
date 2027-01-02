package ly.anoma.hex.diagnostics

import ly.anoma.hex.speech.RamblerContext
import ly.anoma.hex.speech.S1Benchmark
import ly.anoma.hex.speech.S1Rewrite
import ly.anoma.hex.speech.TranscriptGuard
import java.util.concurrent.CancellationException

/** S1-mini only. Both paths receive exactly the same words. Reuse the earlier
 * 140 wpm fixture with three deliberate repeated sentences to test cleanup. */
internal object RamblerLengths {
    // Measured with llama_tokenize on the pinned S1-mini Q6_K vocabulary,
    // including the entire chat template. Tests pin the exact prompt bytes.
    val promptTokens = mapOf(2 to 387, 3 to 536, 5 to 835)
    private val repeats = listOf("Let me know today", "Please check the cost", "Thanks for your help")
    private val paragraphs = S1Benchmark.samples.map { sample ->
        sample.text.replace("when I am going to be there anyway. Let me know today.",
            "since I'll be there. Let me know today. Let me know today.")
            .replace("room is still available. Please check the cost while there too.",
                "room is available. Please check the cost. Please check the cost.")
            .replace("Thanks again for helping me organize this event.", "Thanks for your help. Thanks for your help.")
    }
    fun transcript(minutes: Int) = paragraphs.take(minutes * 2).joinToString(" ")

    private val words = Regex("[a-z0-9]+")
    private fun normalized(s: String) = words.findAll(s.lowercase()).joinToString(" ") { it.value }

    data class Quality(val kept: Int, val details: Int, val trimmed: Int, val repeats: Int, val coverage: Int,
                       val outputWords: Int) {
        val passed get() = kept == details && trimmed == repeats && coverage >= 95
        override fun toString() = "$outputWords words, $kept/$details details, $trimmed/$repeats repeats fixed, $coverage% word coverage"
    }

    fun quality(minutes: Int, output: String): Quality {
        val checks = S1Benchmark.samples.take(minutes * 2).map { it.key } +
            listOf("do not send", "2:30", "closes at 6") + if (minutes == 5) listOf("do not order") else emptyList()
        val cleaned = normalized(output)
        val keys = checks.count { " ${normalized(it)} " in " $cleaned " }
        val expected = repeats.take(promptTokens.keys.count { it <= minutes })
        // Removing both copies is a failure, too.
        val trimmed = expected.count {
            Regex("\\b${normalized(it)}\\b").findAll(cleaned).count() == 1
        }
        val reference = expected.fold(transcript(minutes)) { text, phrase ->
            text.replace("$phrase. $phrase.", "$phrase.")
        }
        return Quality(keys, checks.size, trimmed, expected.size, coverage(reference, cleaned),
            output.trim().split(Regex("\\s+")).count { it.isNotEmpty() })
    }

    private fun coverage(reference: String, cleaned: String): Int {
        val counts = normalized(reference).split(' ').groupingBy { it }.eachCount()
        val actual = cleaned.split(' ').groupingBy { it }.eachCount()
        val matches = counts.entries.sumOf { (word, count) -> minOf(count, actual[word] ?: 0) }
        return 100 * matches / counts.values.sum()
    }

    data class Result(val minutes: Int, val waitMs: Long, val workMs: Long, val parts: Int,
                      val issues: Map<String, Int>, val quality: Quality?, val overlapEdits: Int = 0) {
        val failures get() = issues.values.sum()
        val passed get() = failures == 0 && quality?.passed == true
        fun describe(): String = buildString {
            if (quality == null) append("${issues.keys.single()} · ")
            append("$waitMs ms after Stop · $workMs ms work")
            if (quality == null) return@buildString
            if (parts > 1) append("\n  $overlapEdits edits to earlier text")
            if (failures > 0) {
                append("\n  $failures/$parts fallbacks · ")
                append(issues.entries.joinToString(", ") { (reason, n) -> "$n $reason" })
            }
            append("\n  $quality")
        }
    }

    data class Comparison(val streaming: List<Result>, val whole: List<Result>) {
        fun report(engine: String): String = buildString {
            appendLine("Long rambles · S1-mini on $engine · 140 words/min")
            appendLine("Fixed English text. Rolling wait is estimated from measured 15 s sections with up to 45 s of context. Whole waits for Stop.")
            appendLine("Excludes speech recognition, Smart, loading and insertion. Work includes instruction preparation.")
            for ((stream, full) in streaming.zip(whole)) {
                val minutes = full.minutes
                appendLine()
                appendLine("$minutes min · ${minutes * 140} words · ${promptTokens.getValue(minutes)} prompt tokens")
                appendLine("Rolling · ${stream.describe()}")
                appendLine("Whole · ${full.describe()}")
            }
            appendLine()
            fun largest(items: List<Result>) = items.maxOfOrNull { it.minutes }?.let { "$it min (${it * 140} words)" } ?: "none"
            appendLine("Largest whole input passing checks · ${largest(whole.filter { it.passed })}")
            appendLine("Largest passing under 450 ms of cleanup after Stop")
            appendLine("  Rolling · ${largest(streaming.filter { it.passed && it.waitMs < 450 })}")
            appendLine("  Whole · ${largest(whole.filter { it.passed && it.waitMs < 450 })}")
            appendLine("Largest passing under 1 s of cleanup after Stop")
            appendLine("  Rolling · ${largest(streaming.filter { it.passed && it.waitMs < 1000 })}")
            appendLine("  Whole · ${largest(whole.filter { it.passed && it.waitMs < 1000 })}")
            appendLine("Passing requires every checked detail, one copy of each repeat, at least 95% word coverage and no fallback.")
            appendLine("2,048 shared tokens, up to 1,024 for output. Each sample leaves room for that output cap.")
            append("Tests allow 12 s per model call. Intelligent stops waiting 750 ms after Stop. Rambler uses large sections for long drafts.")
        }
    }

    private data class Rewrite(val text: String?, val issue: String?, val preparation: Long, val processing: Long) {
        val work get() = preparation + processing
    }

    private class Runner(val cancelled: () -> Boolean, val clock: () -> Long,
                         val run: (ByteArray, Boolean) -> S1Rewrite.Attempt) {
        fun checkActive() { if (cancelled()) throw CancellationException() }
        fun call(bytes: ByteArray, prepare: Boolean): S1Rewrite.Attempt {
            checkActive()
            return run(bytes, prepare).also { checkActive() }
        }
        fun rewrite(text: String, context: RamblerContext.Boundary? = null): Rewrite {
            val start = clock()
            val prepared = call(TranscriptGuard.prefill(), true)
            val after = clock()
            val input = context?.input(text) ?: text
            val result = if (prepared.text == null) prepared else call(TranscriptGuard.prompt(input), false)
            val generated = clock()
            val timeout = result.issue?.contains("timed out") == true || result.issue?.contains("Time limit reached") == true ||
                generated - after >= S1Benchmark.BUDGET_MS
            val checked = if (timeout) null else result.text?.let { TranscriptGuard.checked(input, it, true) }
            val extracted = if (context == null || checked == null) checked else context.extract(text, checked)
            val issue = when {
                prepared.text == null -> "instruction preparation failed"
                timeout -> "timed out"
                result.text.isNullOrBlank() -> "no complete model output"
                checked == null -> "rewrite rejected"
                extracted == null -> "section rejected"
                else -> null
            }
            return Rewrite(extracted.takeIf { issue == null }, issue, after - start, clock() - after)
        }

    }

    private val passages = listOf(
        "Please do not send the report to Anika until 2:30. Check the numbers again. Check the numbers again. Ask Maya to review the final copy before we meet at the library on Friday after lunch.",
        "We can use the large wooden table near the window because it has plenty of space for the maps and the light is good there. Please bring some colored pencils for the workshop on Tuesday.",
        "I still need someone to take notes during the meeting. If nobody else has offered to help, could you ask Leo to write up a short written summary and share it with everyone on Wednesday?",
        "Sam is bringing the projector and the extra power cable for the laptop. We already have a spare in the cupboard, so please do not order another one when you visit the shop on Thursday.",
        "If it rains we will need a backup plan for the entire afternoon. The library has a room we can book, but we should check that the space is still available before we call Nina.",
        "Once the workshop is over I would like to thank everyone who helped. A short message with a link to the photos should be enough. Please send the final edited version to me on Monday."
    )
    private val markers = listOf("Friday", "Tuesday", "Wednesday", "Thursday", "Nina", "Monday")

    fun windows(engine: String, cancelled: () -> Boolean, progress: (String) -> Unit, clock: () -> Long,
                run: (ByteArray, Boolean) -> S1Rewrite.Attempt): String = buildString {
        val runner = Runner(cancelled, clock, run)
        appendLine("Context lengths · S1-mini on $engine · 140 words/min")
        appendLine("Three warm runs per length. Times exclude instruction preparation, recognition, Smart and insertion.")
        var best = "none"
        for (seconds in listOf(15, 30, 45, 60, 90)) {
            val count = seconds / 15
            val text = passages.take(count).joinToString(" ")
            val reference = text.replace("Check the numbers again. Check the numbers again.", "Check the numbers again.")
            val details = listOf("do not send", "Anika", "2:30", "Maya") + markers.take(count) +
                if (count >= 4) listOf("do not order") else emptyList()
            val times = mutableListOf<Long>()
            val failures = mutableListOf<String>()
            var passed = 0
            repeat(3) { index ->
                runner.checkActive()
                progress("$seconds s context · run ${index + 1}/3")
                val trial = runner.rewrite(text)
                if (trial.text == null) {
                    failures.add(trial.issue ?: "incomplete")
                    return@repeat
                }
                times.add(trial.processing)
                val cleaned = normalized(trial.text)
                val problem = when {
                    details.any { " ${normalized(it)} " !in " $cleaned " } -> "detail missed"
                    Regex("""\bcheck the numbers again\b""").findAll(cleaned).count() != 1 -> "repeat check failed"
                    coverage(reference, cleaned) < 95 -> "under 95% coverage"
                    else -> null
                }
                if (problem == null) passed++ else failures.add(problem)
            }
            val median = times.sorted().takeIf { it.size == 3 }?.get(1)
            appendLine()
            appendLine("$seconds s · ${count * 35} words · $passed/3 passed")
            if (median != null) appendLine("Median $median ms · slowest ${times.max()} ms")
            if (failures.isNotEmpty()) appendLine(failures.distinct().joinToString(", "))
            if (passed == 3 && times.max() < 450) best = "$seconds s"
        }
        appendLine()
        appendLine("Longest passing all three under 450 ms · $best")
        append("This leaves 350 ms of the 800 ms target for other work. Check Last dictation for actual Stop to insertion.")
    }

    /** Two 15 s text batches per paragraph. Schedule on a virtual recording
     * clock and count any work still queued when the speaker stops. */
    fun compare(cancelled: () -> Boolean, progress: (String) -> Unit, clock: () -> Long,
                run: (ByteArray, Boolean) -> S1Rewrite.Attempt): Comparison {
        val runner = Runner(cancelled, clock, run)
        val stream = mutableListOf<Result>()
        val full = mutableListOf<Result>()
        val history = RamblerContext { _, _, _ -> null }
        val output = StringBuilder()
        var ready = 0L
        var work = 0L
        val issues = mutableMapOf<String, Int>()
        var count = 0
        var overlapEdits = 0
        for ((index, paragraph) in paragraphs.withIndex()) {
            val tokens = paragraph.split(' ')
            check(tokens.size == 70)
            var first = 0
            for (last in listOf(35, 70)) {
                runner.checkActive()
                progress("Rolling · section ${++count}/20")
                val part = tokens.subList(first, last).joinToString(" ")
                first = last
                val release = ((index * 70 + last) * 60_000L + 70) / 140
                val boundary = history.boundary(part)
                val result = runner.rewrite(part, boundary)
                if (result.text != null && boundary.revised) overlapEdits++
                result.issue?.let { issues[it] = issues.getOrDefault(it, 0) + 1 }
                history.append(output, part, result.text ?: part, boundary)
                work += result.work
                ready = maxOf(release, ready + result.preparation) + result.processing
                if (last == 70 && (index + 1) % 2 == 0) {
                    val minutes = (index + 1) / 2
                    if (minutes in promptTokens) stream += Result(minutes, ready - release, work, count,
                        issues.toMap(), quality(minutes, output.toString()), overlapEdits)
                }
            }
        }
        for (minutes in promptTokens.keys) {
            runner.checkActive()
            progress("Whole transcript · $minutes min · ${minutes * 140} words")
            val result = runner.rewrite(transcript(minutes))
            val wait = maxOf(0L, result.preparation - minutes * 60_000L) + result.processing
            full += Result(minutes, wait, result.work, 1, result.issue?.let { mapOf(it to 1) }.orEmpty(),
                result.text?.let { quality(minutes, it) })
        }
        return Comparison(stream, full)
    }
}
