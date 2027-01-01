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
        val counts = normalized(reference).split(' ').groupingBy { it }.eachCount()
        val actual = cleaned.split(' ').groupingBy { it }.eachCount()
        val matches = counts.entries.sumOf { (word, count) -> minOf(count, actual[word] ?: 0) }
        return Quality(keys, checks.size, trimmed, expected.size, 100 * matches / counts.values.sum(),
            output.trim().split(Regex("\\s+")).count { it.isNotEmpty() })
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
            appendLine("Fixed English text. Streaming wait is estimated from measured section times. Whole waits for Stop.")
            appendLine("Excludes speech recognition, Smart, loading and insertion. Work includes instruction preparation.")
            for ((stream, full) in streaming.zip(whole)) {
                val minutes = full.minutes
                appendLine()
                appendLine("$minutes min · ${minutes * 140} words · ${promptTokens.getValue(minutes)} prompt tokens")
                appendLine("Streaming · ${stream.describe()}")
                appendLine("Whole · ${full.describe()}")
            }
            appendLine()
            fun largest(items: List<Result>) = items.maxOfOrNull { it.minutes }?.let { "$it min (${it * 140} words)" } ?: "none"
            appendLine("Largest whole input passing checks · ${largest(whole.filter { it.passed })}")
            appendLine("Largest passing under 1 s of cleanup after Stop")
            appendLine("  Streaming · ${largest(streaming.filter { it.passed && it.waitMs < 1000 })}")
            appendLine("  Whole · ${largest(whole.filter { it.passed && it.waitMs < 1000 })}")
            appendLine("Passing requires every checked detail, one copy of each repeat, at least 95% word coverage and no fallback.")
            appendLine("2,048 shared tokens, up to 1,024 for output. Each sample leaves room for that output cap.")
            append("Tests allow 12 s per model call. Live Rambler stops waiting for cleanup 840 ms after Stop.")
        }
    }

    private data class Rewrite(val text: String?, val issue: String?, val preparation: Long, val processing: Long) {
        val work get() = preparation + processing
    }

    /** Four approximately 7.5 s speech sections per paragraph. Schedule on a
     * virtual recording clock. Prefill can run during speech. Queued inference
     * that overruns the following section still counts towards the wait. */
    fun compare(cancelled: () -> Boolean, progress: (String) -> Unit, clock: () -> Long,
                run: (ByteArray, Boolean) -> S1Rewrite.Attempt): Comparison {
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
            for (last in listOf(18, 35, 53, 70)) {
                checkActive()
                progress("Streaming · section ${++count}/40")
                val part = tokens.subList(first, last).joinToString(" ")
                first = last
                val release = ((index * 70 + last) * 60_000L + 70) / 140
                val boundary = history.boundary(part)
                val result = rewrite(part, boundary)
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
            checkActive()
            progress("Whole transcript · $minutes min · ${minutes * 140} words")
            val result = rewrite(transcript(minutes))
            val wait = maxOf(0L, result.preparation - minutes * 60_000L) + result.processing
            full += Result(minutes, wait, result.work, 1, result.issue?.let { mapOf(it to 1) }.orEmpty(),
                result.text?.let { quality(minutes, it) })
        }
        return Comparison(stream, full)
    }
}
