package ly.anoma.hex.speech

import java.util.Locale
import java.util.concurrent.CancellationException

/** No microphone, transcription or Smart time. Inject a clock and model runner so
 * the scheduling calculation and correctness checks can be tested separately. */
internal object S1Benchmark {
    data class Sample(val key: String, val text: String)
    val samples = listOf(
        Sample("Anika", "Please do not send the report to Anika until 2:30. We still have a couple of changes to make and I really want to check the dates again. I know I mentioned this yesterday but I just want to make sure everyone has the right copy. When the new version is ready please put it in the shared folder and let me know. I can review it again after lunch."),
        Sample("Friday", "About the meeting on Friday, I was thinking we could get together a little earlier than usual so we have time to look through the photos. There are quite a few of them and some of them look very similar. We only need a handful for the first page. Could you pick your favorites before we meet and put them in a separate folder? That will save us some time."),
        Sample("Maya", "I spoke with Maya about the room and she said we can use the big table by the window. That would be my preference because there is a little more space there and the light is much better. I think we should bring the printed maps as well, just in case we end up wanting to draw on them while we are talking. Please bring some colored pencils as well."),
        Sample("Tuesday", "One more thing about Tuesday. We need to pick up the boxes before the shop closes at 6. I can go on my way home if that makes things easier. I am already going to be in that part of town for another appointment and it would be a shame for both of us to make the trip when I am going to be there anyway. Let me know today."),
        Sample("Leo", "Leo asked whether we still need someone to take notes during the workshop. I said I would check with you first because I thought you might have already asked someone else. If the job is still open he would be happy to do it and share a short summary with the group afterwards so the people who missed the workshop can catch up. He offered to email everyone a copy."),
        Sample("Saturday", "For Saturday I think we should have a backup plan in case it rains. The park is lovely when the weather is good but there is very little shelter and we will have quite a lot of equipment to carry. The library has a small room we can book and I think it would be worth asking whether that room is still available. Please check the cost while there too."),
        Sample("Nina", "I got a message from Nina this morning about the draft invitation. She likes the shorter version because it gets to the point quickly. The only thing she would change is the last paragraph where we explain how to get to the building. Some people will be coming by train so please add a sentence about the walk from the station. You can send the revised invitation directly to me."),
        Sample("Thursday", "Can we move the review to Thursday afternoon? I have an appointment in the morning and I would rather leave a bit of space between the two things so I can get back to my desk and read through the notes before we start. If that afternoon is difficult for you I can also make time at the end of the week. Just let me know which time works best."),
        Sample("Sam", "Sam is going to bring the projector and the extra cable for the laptop. Please do not order another cable because we have a spare in the cupboard. I checked it yesterday and it works with the new computer. All we really need to do now is make sure there is a power outlet near the table where we want to set everything up. Please check that before we arrive."),
        Sample("Monday", "Finally I would like to send a short update on Monday morning to thank everyone who helped and let them know what happens next. It can just be a few lines with a link to the photos and a reminder about the next meeting. Could you read it over before I send it so I can make sure I have included everyone? Thanks again for helping me organize this event.")
    )
    private fun words(text: String) = text.split(Regex("\\s+")).size
    private fun seconds(ms: Long) = String.format(Locale.US, "%.1f s", ms / 1000.0)

    const val BUDGET_MS = 12_000

    data class Wait(val minutes: Int, val ms: Long, val fallbacks: Int) {
        fun label() = seconds(ms) + if (fallbacks > 0) " (fallback)" else ""
    }

    data class Report(
        val waits: List<Wait>, val loadMs: Long, val workMs: Long,
        val accepted: Int, val preserved: Int, val input: Int, val output: Int
    ) {
        fun summary() = "$accepted/10 accepted · ${10 - accepted} fallbacks · $preserved/10 passed key detail checks. " +
            "$input → $output words. Load ${seconds(loadMs)}, Rambler work ${seconds(workMs)}."

        fun single() = "Estimated Rambler wait after Stop at 140 words/min, S1-mini only.\n" +
            waits.joinToString("\n") { "≈${it.minutes} min · ${it.label()}" } + "\n" + summary()
    }

    fun compare(cpu: Report, vulkan: Report, label: String = "Vulkan"): String = buildString {
        appendLine("Estimated wait after Stop at 140 words/min, S1-mini only.")
        for ((a, b) in cpu.waits.zip(vulkan.waits)) {
            appendLine("${a.minutes} min · CPU ${a.label()} · $label ${b.label()}")
            // A rejected rewrite anywhere in the recording makes the workloads unequal.
            val delta = a.ms - b.ms
            appendLine(when {
                a.fallbacks + b.fallbacks > 0 -> "Skipped comparison due to fallback."
                delta >= 100 -> "$label saves ${seconds(delta)}."
                delta <= -100 -> "CPU saves ${seconds(-delta)}."
                else -> "Within 0.1 s."
            })
        }
        appendLine("CPU · ${cpu.summary()}")
        appendLine("$label · ${vulkan.summary()}")
        append("Excludes speech recognition and Smart.")
    }

    private data class Timing(val result: String?, val prefill: Long, val latency: Long)

    private fun sample(text: String, ramble: Boolean, cancelled: () -> Boolean,
                       clock: () -> Long, run: (ByteArray, Boolean) -> String?): Timing {
        fun checkRunning() { if (cancelled()) throw CancellationException() }
        checkRunning()
        val start = clock()
        val prepared = run(TranscriptGuard.prefill(), true)
        checkRunning()
        val after = clock()
        val result = if (prepared == null) null else run(TranscriptGuard.prompt(text), false)?.trim()
        checkRunning()
        val latency = clock() - after
        val accepted = result?.takeIf { latency <= BUDGET_MS }?.let { TranscriptGuard.checked(text, it, ramble) }
        return Timing(accepted, after - start, latency)
    }

    fun rambler(loadMs: Long, cancelled: () -> Boolean, progress: (String) -> Unit,
                clock: () -> Long, run: (ByteArray, Boolean) -> String?): Report {
        val waits = mutableListOf<Wait>()
        var available = loadMs
        var accepted = 0
        var preserved = 0
        var time = 0L
        var input = 0
        var output = 0
        for ((index, item) in samples.withIndex()) {
            val count = index + 1
            progress("Rambler $count/${samples.size}")
            val n = words(item.text)
            input += n
            val (result, prefill, latency) = sample(item.text, true, cancelled, clock, run)
            val boundary = (input * 60_000L + 70) / 140
            // Prefill can overlap speech. Decode waits for both the text and the worker.
            available = maxOf(boundary, available + prefill) + latency
            time += latency + prefill
            if (result != null) {
                accepted++
                if (Regex("\\b${item.key}\\b", RegexOption.IGNORE_CASE).containsMatchIn(result) &&
                    (index != 0 || "2:30" in result)) preserved++
            }
            output += if (result == null) n else words(result)
            if (count in listOf(4, 6, 10)) waits += Wait(count / 2, available - boundary, count - accepted)
        }
        return Report(waits, loadMs, time, accepted, preserved, input, output)
    }

    data class Trial(val best: Int?, val message: String)

    // Interleave opposite orders to reduce the effect of warming and throttling.
    // Every thread count sees exactly the same two fixed sentences.
    fun tune(cancelled: () -> Boolean, progress: (String) -> Unit, clock: () -> Long,
             load: (Int) -> Unit, run: (ByteArray, Boolean) -> String?): Trial {
        val times = mutableMapOf<Int, Long>()
        val counts = listOf(4, 6, 3)
        for (round in 0..1) {
            val sample = samples[round]
            for (count in if (round == 0) counts else counts.reversed()) {
                if (cancelled()) throw CancellationException()
                progress("Testing $count CPU threads · pass ${round + 1}/2")
                load(count)
                val timing = sample(sample.text, true, cancelled, clock, run)
                if (timing.result == null || !timing.result.contains(sample.key, true) ||
                    (round == 0 && "2:30" !in timing.result)) {
                    return Trial(null, "A section failed validation. Kept the previous thread count.")
                }
                times[count] = (times[count] ?: 0L) + timing.latency
            }
        }
        val best = times.minBy { it.value }.key
        val summary = times.entries.joinToString(" · ") { "${it.key} threads ${seconds(it.value / 2)}" }
        return Trial(best, "Selected $best threads. Average rewrite time after prefill. $summary.")
    }

    fun measure(loadMs: Long, cancelled: () -> Boolean, progress: (String) -> Unit,
                clock: () -> Long, run: (ByteArray, Boolean) -> String?): String {
        val report = rambler(loadMs, cancelled, progress, clock, run)
        progress("Checking Intelligent on two fixed sentences…")
        var exact = 0
        var intelligent = 0L
        for ((inputText, _) in VulkanCheck.cases) {
            val timing = sample(inputText, false, cancelled, clock, run)
            intelligent += timing.latency
            if (timing.result == inputText) exact++
        }
        return report.single() + " Intelligent $exact/2 exact, ${seconds(intelligent / 2)} average after prefill. " +
            "Excludes speech recognition and Smart."
    }
}
