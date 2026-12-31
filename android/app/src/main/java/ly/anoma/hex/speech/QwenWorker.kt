package ly.anoma.hex.speech

import android.app.ActivityManager
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Only the worker touches llama state, except for the atomic abort flag. No transcript logging. */
internal object QwenWorker {
    val status = MutableStateFlow("")
    private val worker = ScheduledThreadPoolExecutor(1) { task ->
        Thread(null, task, "hex-qwen-cpu", 8L * 1024 * 1024)
    }.apply { removeOnCancelPolicy = true }
    private var loaded = false
    private var expiry: ScheduledFuture<*>? = null
    private val lock = Any()
    private var active: Any? = null

    private fun release() {
        expiry?.cancel(false)
        if (loaded) QwenNative.release()
        loaded = false
    }

    fun unload() {
        synchronized(lock) { if (active != null) QwenNative.abort() }
        worker.execute { release() }
        status.value = ""
    }

    private fun ready(app: Context): Boolean {
        if (!QwenModel.installed(app)) return false
        val info = ActivityManager.MemoryInfo()
        app.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info)
        if (info.lowMemory || info.availMem < (if (loaded) 512L else 1536L) * 1024 * 1024) {
            release()
            return false
        }
        if (!loaded) loaded = QwenNative.load(QwenModel.file(app).absolutePath.encodeToByteArray())
        if (loaded) {
            expiry?.cancel(false)
            expiry = worker.schedule({ release() }, 60, TimeUnit.SECONDS)
        }
        return loaded
    }

    fun prepare(app: Context) {
        worker.execute { runCatching { ready(app) } }
    }

    // Called by MicCapture's background worker. Timeout includes load and queue time.
    fun refine(app: Context, text: String, mode: CleanupMode, cancelled: () -> Boolean): String? {
        if (cancelled() || !QwenModel.installed(app) || TranscriptGuard.reserved(text)) return null
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        fun remaining() = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
        val token = Any()
        val ramble = mode == CleanupMode.Rambler
        val future = worker.submit<String?> {
            if (cancelled() || remaining() <= 0 || !ready(app)) return@submit null
            val prompt = TranscriptGuard.prompt(text, ramble)
            synchronized(lock) {
                if (cancelled() || remaining() <= 0) return@submit null
                active = token
            }
            try {
                QwenNative.run(prompt, remaining().coerceAtLeast(1).toInt())
                    ?.decodeToString(throwOnInvalidSequence = true)?.trim()
            } finally {
                synchronized(lock) { active = null }
            }
        }
        try {
            while (!cancelled() && remaining() > 0) {
                val result = try {
                    future.get(minOf(100L, remaining().coerceAtLeast(1)), TimeUnit.MILLISECONDS)
                } catch (_: TimeoutException) { continue }
                if (cancelled() || remaining() <= 0) break
                if (result == null) {
                    status.value = "Last cleanup used Smart. Qwen was unavailable or timed out."
                    return null
                }
                if (!TranscriptGuard.accept(text, result, ramble)) {
                    status.value = "Last rewrite failed validation. Kept Smart output."
                    return null
                }
                status.value = "Last ${mode.name} rewrite passed validation."
                return result
            }
            if (!cancelled()) status.value = "Qwen timed out. Kept Smart output."
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (_: Exception) {
            status.value = "Qwen unavailable. Kept Smart output."
        } finally {
            future.cancel(false)
            synchronized(lock) { if (active === token) QwenNative.abort() }
        }
        return null
    }
}
