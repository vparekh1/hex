package ly.anoma.hex.typing

import java.util.concurrent.Executors

/** One pending boundary, never a backlog of typed text. The IME only looks up completed rows.
 * A new field invalidates even an in-flight prediction for exactly the same text. */
internal class NeuralContext(private val load: (String) -> Predictor) {
    fun interface Predictor { fun predict(text: String): TypingScores }

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "Hex typing") }
    private class Request(val key: String, val language: String)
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

    private fun schedule() {
        if (running) return
        running = true
        worker.execute(::drain)
    }

    private fun drain() {
        while (true) {
            val request = synchronized(this) {
                if (epoch != loadedEpoch) { network = null; loadedEpoch = epoch }
                latest ?: run { running = false; return }
            }
            try {
                val model = network ?: load(request.language).also { network = it }
                if (synchronized(this) { latest !== request }) continue
                val result = model.predict(request.key)
                synchronized(this) {
                    if (latest === request) {
                        ready = result
                        running = false
                        return
                    }
                }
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
