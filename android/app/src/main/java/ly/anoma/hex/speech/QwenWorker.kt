package ly.anoma.hex.speech

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Only the worker touches llama state, except for the atomic abort flag. No transcript logging. */
internal object QwenWorker {
    val status = MutableStateFlow("")
    private val worker = ScheduledThreadPoolExecutor(1) { task ->
        Thread(null, task, "hex-qwen-worker", 8L * 1024 * 1024)
    }.apply { removeOnCancelPolicy = true }
    private var loaded = false
    private var expiry: ScheduledFuture<*>? = null
    private val lock = Any()
    private var active: Any? = null

    data class Backend(val enabled: Boolean, val testing: Boolean = false, val note: String = "")
    val backend = MutableStateFlow<Backend?>(null)
    private var gpu: VulkanConnection? = null
    private val identity get() = "llama-1.3.0-q4-v2/" + android.os.Build.FINGERPRINT
    private fun prefs(app: Context) = app.getSharedPreferences("qwen-vulkan", Context.MODE_PRIVATE)

    @Synchronized fun current(app: Context): Backend = backend.value ?: Backend(
        prefs(app).getString("verified", null) == identity
    ).also { backend.value = it }

    @Synchronized private fun select(app: Context, enabled: Boolean, note: String) {
        prefs(app).edit().putString("verified", if (enabled) identity else null).apply()
        backend.value = Backend(enabled, note = note)
        status.value = ""
    }

    fun useCpu(app: Context) {
        select(app, false, "Using CPU.")
        unload()
    }

    @Synchronized fun test(app: Context) {
        if (current(app).testing || !QwenModel.installed(app)) return
        val testing = Backend(false, testing = true)
        backend.value = testing
        worker.execute {
            release()
            val start = System.nanoTime()
            val ok = runCatching {
                if (!enoughMemory(app)) return@runCatching false
                val remote = VulkanConnection(app).also { gpu = it }
                VulkanCheck.passes { text, ramble ->
                    fun budget() = 90000 - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
                    val prefix = TranscriptGuard.prefix(ramble).encodeToByteArray()
                    if (remote.request(prefix, budget(), prepare = true) { backend.value !== testing } == null)
                        return@passes null
                    remote.request(TranscriptGuard.prompt(text, ramble), budget()) { backend.value !== testing }
                        ?.decodeToString(throwOnInvalidSequence = true)
                }
            }.getOrDefault(false)
            synchronized(this) {
                if (backend.value !== testing) release()
                else if (ok && QwenModel.installed(app)) {
                    select(app, true, "Vulkan passed both on-device checks.")
                    refreshExpiry()
                } else {
                    release()
                    select(app, false, "Vulkan check failed or timed out. Staying on CPU.")
                }
            }
        }
    }

    private fun refreshExpiry() {
        expiry?.cancel(false)
        expiry = worker.schedule({ release() }, 60, TimeUnit.SECONDS)
    }

    private fun release() {
        gpu?.close()
        gpu = null
        expiry?.cancel(false)
        if (loaded) QwenNative.release()
        loaded = false
    }

    fun unload() {
        synchronized(lock) { if (active != null) QwenNative.abort() }
        worker.execute { release() }
        status.value = ""
    }

    private fun enoughMemory(app: Context): Boolean {
        if (!QwenModel.installed(app)) return false
        val info = ActivityManager.MemoryInfo()
        app.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info)
        if (info.lowMemory || info.availMem < (if (loaded || gpu != null) 512L else 1536L) * 1024 * 1024) {
            release()
            return false
        }
        return true
    }

    private fun ready(app: Context, prefix: ByteArray? = null): Boolean {
        if (!enoughMemory(app)) return false
        if (current(app).enabled) {
            if (gpu == null || prefix != null) {
                val remote = gpu ?: VulkanConnection(app).also { gpu = it }
                val ack = remote.request(prefix, 12000, prepare = true) { !current(app).enabled }
                if (ack == null) {
                    release()
                    select(app, false, "Vulkan could not load the model. Switched to CPU.")
                    return false
                }
                val draft = ack.singleOrNull() == '2'.code.toByte()
                Log.d("HexDevPlus", "Vulkan prefill=${prefix != null} adreno_draft=$draft")
            }
            refreshExpiry()
            return true
        }
        if (gpu != null) release()
        if (!loaded) loaded = QwenNative.load(QwenModel.file(app).absolutePath.encodeToByteArray())
        if (loaded) {
            refreshExpiry()
            if (prefix != null) QwenNative.run(prefix, 12000, prepare = true)
        }
        return loaded
    }

    fun prepare(app: Context, mode: CleanupMode) {
        if (!current(app).testing) worker.execute {
            runCatching {
                val prefix = if (DevPlusCleanup.baseline(app)) null
                    else TranscriptGuard.prefix(mode == CleanupMode.Rambler).encodeToByteArray()
                ready(app, prefix)
            }
        }
    }

    // Called by MicCapture's background worker. Timeout includes load and queue time.
    fun refine(app: Context, text: String, mode: CleanupMode, cancelled: () -> Boolean): String? {
        if (cancelled() || current(app).testing || !QwenModel.installed(app) || TranscriptGuard.reserved(text)) return null
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        fun remaining() = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
        val token = Any()
        val ramble = mode == CleanupMode.Rambler
        val future = worker.submit<String?> {
            if (cancelled() || remaining() <= 0 || !ready(app)) return@submit null
            val prompt = TranscriptGuard.prompt(text, ramble)
            val remote = gpu
            if (remote != null) {
                val result = runCatching {
                    remote.request(prompt, remaining()) { cancelled() || !current(app).enabled }
                        ?.decodeToString(throwOnInvalidSequence = true)?.trim()
                }.getOrNull()
                if (cancelled() || !current(app).enabled) return@submit null
                if (result.isNullOrEmpty()) {
                    release()
                    select(app, false, "Vulkan did not finish. Switched to CPU for future dictation.")
                    return@submit null
                }
                return@submit result
            }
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
                val engine = if (current(app).enabled) "Vulkan" else "CPU"
                status.value = "Last ${mode.name} rewrite passed validation on $engine."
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
