package ly.anoma.hex.typing

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** One pending boundary, never a backlog of typed text. The IME only looks up completed rows.
 * A new field invalidates even an in-flight prediction for exactly the same text. */
internal class NeuralContext(private val load: (String) -> Predictor) {
    fun interface Predictor { fun predict(text: String): TypingScores }

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "Hex typing") }
    private class Request(val key: String, val language: String) {
        var followUp: ((TypingScores, Predictor) -> Unit)? = null
    }
    private var language = ""
    private var latest: Request? = null
    private var ready: TypingScores? = null
    private var running = false
    private var closed = false
    private var epoch = 0L
    private var network: Predictor? = null // worker only
    private var loadedEpoch = -1L

    private fun key(text: String) = text.takeLast(96).substringAfterLast('\n').substringAfterLast('\r').trimEnd()

    /** Called by the IME thread. A layout change also invalidates in-flight results. */
    @Synchronized fun forLanguage(value: String): NeuralContext {
        if (value != language) {
            clear()
            language = value
        }
        return this
    }

    @Synchronized fun prefetch(text: String, alternatives: Boolean = false) {
        if (closed) return
        val key = key(text)
        if (key.isEmpty() && !(alternatives && language == "en")) return
        if (latest?.key == key) return
        latest = Request(key, language)
        ready = null
        schedule()
    }

    /** At most one optional follow-up. Even a cache hit runs it off the IME thread.
     * A new boundary cancels remaining speculative evaluations. */
    @Synchronized fun atBoundary(text: String, work: (TypingScores, Predictor) -> Unit) {
        val request = latest ?: return
        if (closed || request.key != key(text) || request.language != "en") return
        request.followUp = work
        schedule()
    }

    private fun schedule() {
        if (running) return
        running = true
        worker.execute(::drain)
    }

    private class Stale : Exception()
    private fun drain() {
        while (true) {
            val request = synchronized(this) {
                if (epoch != loadedEpoch) { network = null; loadedEpoch = epoch }
                latest ?: run { running = false; return }
            }
            try {
                val model = network ?: load(request.language).also { network = it }
                if (synchronized(this) { latest !== request }) continue
                val result = synchronized(this) { ready.takeIf { latest === request } } ?: model.predict(request.key)
                val work = synchronized(this) {
                    if (latest !== request) null else {
                        ready = result
                        val task = request.followUp
                        request.followUp = null
                        if (task == null) { running = false; return }
                        task
                    }
                } ?: continue
                try {
                    work(result, Predictor { text ->
                        if (synchronized(this) { latest !== request }) throw Stale()
                        model.predict(key(text))
                    })
                } catch (_: Stale) { /* superseded during a repair */ }
            } catch (e: Throwable) {
                if (e !is Exception && e !is LinkageError && e !is OutOfMemoryError) throw e
                // An absent ABI, asset or memory must never prevent ordinary typing.
                network = null
                synchronized(this) { closed = true; latest = null; running = false }
                worker.shutdown()
                return
            }
        }
    }

    // The start-of-line row is only for the strip. Leave the first word's
    // automatic correction and the committed swipe on their existing path.
    @Synchronized fun lookup(text: String, alternatives: Boolean = false): TypingScores? {
        val key = key(text)
        return ready?.takeIf { latest?.key == key && (alternatives || key.isNotEmpty()) }
    }

    /** Called on the transcription thread. Share the typing worker and weights,
     * but never publish speech as a keyboard prediction or enqueue a backlog. */
    fun prefersSpelling(context: String, heard: String, spelling: String): Boolean? {
        val deadline = System.nanoTime() + 70_000_000L
        val task = synchronized(this) {
            if (closed || running) return null
            val version = epoch
            worker.submit<Boolean?> {
                fun expired() = System.nanoTime() >= deadline ||
                    synchronized(this) { closed || epoch != version }
                if (expired()) return@submit null
                val model = (network ?: load("en")) as? TypingNetwork ?: return@submit null
                model.prefersSpelling(context, heard, spelling, ::expired).takeUnless { expired() }
            }
        }
        return try {
            task.get((deadline - System.nanoTime()).coerceAtLeast(0), TimeUnit.NANOSECONDS)
        } catch (_: Exception) {
            null
        } finally { task.cancel(false) }
    }

    @Synchronized fun clear() {
        if (latest == null) return
        epoch++
        latest = null
        ready = null
        schedule()
    }

    @Synchronized fun close() {
        clear()
        closed = true
        worker.shutdown()
    }
}
