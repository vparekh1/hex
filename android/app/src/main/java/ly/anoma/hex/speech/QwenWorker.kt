package ly.anoma.hex.speech

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.CancellationException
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
    val testStatus = MutableStateFlow("")
    private var gpu: VulkanConnection? = null
    private val identity get() = "llama-1.3.0-q4-v4/" + android.os.Build.FINGERPRINT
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

    enum class Benchmark {
        Cpu, Compare;
        val result = MutableStateFlow("")
    }
    val benchmark = MutableStateFlow<Benchmark?>(null)
    @Volatile private var stopBenchmark = false

    fun cancelBenchmark() {
        if (benchmark.value == null) return
        stopBenchmark = true
        synchronized(lock) { if (active === benchmark) QwenNative.abort() }
    }

    private fun runCpu(prompt: ByteArray, prepare: Boolean): String? {
        synchronized(lock) { active = benchmark }
        return try {
            if (stopBenchmark) null else QwenNative.run(prompt, QwenBenchmark.BUDGET_MS, prepare)
                ?.decodeToString(throwOnInvalidSequence = true)
        } finally {
            synchronized(lock) { active = null }
        }
    }

    @Synchronized fun startBenchmark(app: Context, kind: Benchmark) {
        val selected = current(app)
        if (benchmark.value != null || selected.testing || !QwenModel.installed(app)) return
        if (kind == Benchmark.Compare && !selected.enabled) return
        stopBenchmark = false
        benchmark.value = kind
        val result = kind.result
        result.value = "Waiting for the cleanup worker…"
        worker.execute {
            var cpu: QwenBenchmark.Report? = null
            fun now() = android.os.SystemClock.elapsedRealtime()
            fun cancelled() = stopBenchmark
            fun checkRunning() { if (cancelled()) throw CancellationException() }
            fun progress(step: String) {
                result.value = (if (cpu == null) "CPU" else "Vulkan") + " · $step"
            }
            fun failure(note: String) {
                val completed = cpu
                result.value = if (completed == null) "CPU test failed. $note"
                    else "Vulkan comparison incomplete. $note\nCPU · ${completed.single()}"
            }
            try {
                release()
                checkRunning()
                if (!enoughMemory(app)) {
                    failure("Free at least 1.5 GB of RAM and check the Qwen installation.")
                    return@execute
                }
                progress("Loading Qwen…")
                val start = now()
                loaded = QwenNative.load(QwenModel.file(app).absolutePath.encodeToByteArray())
                checkRunning()
                check(loaded)
                val loadMs = now() - start
                if (kind == Benchmark.Cpu) {
                    result.value = QwenBenchmark.measure(loadMs, ::cancelled, ::progress, ::now, ::runCpu)
                    return@execute
                }
                val baseline = QwenBenchmark.rambler(loadMs, ::cancelled, ::progress, ::now, ::runCpu)
                cpu = baseline
                release()
                checkRunning()
                if (!enoughMemory(app)) {
                    failure("Free at least 1.5 GB of RAM and check the Qwen installation.")
                    return@execute
                }
                // Use the normal GPU service directly. A failed request must never time a CPU retry.
                progress("Loading Qwen…")
                val remote = VulkanConnection(app).also { gpu = it }
                val budget = QwenBenchmark.BUDGET_MS.toLong()
                val gpuStart = now()
                if (remote.request(null, budget, cancelled = ::cancelled) == null) {
                    checkRunning()
                    failure(remote.failure ?: "GPU startup failed.")
                    return@execute
                }
                val accelerated = QwenBenchmark.rambler(now() - gpuStart, ::cancelled, ::progress, ::now) { prompt, prepare ->
                    val bytes = remote.request(prompt, budget, prepare, cancelled = ::cancelled)
                    checkRunning()
                    checkNotNull(bytes).decodeToString(throwOnInvalidSequence = true)
                }
                result.value = QwenBenchmark.compare(baseline, accelerated)
            } catch (_: CancellationException) {
                result.value = "Benchmark cancelled."
            } catch (e: Throwable) {
                if (e !is Exception && e !is LinkageError && e !is OutOfMemoryError) throw e
                failure(gpu?.failure ?: "Could not complete the test (${e.javaClass.simpleName}).")
            } finally {
                release()
                benchmark.value = null
            }
        }
    }

    @Synchronized fun test(app: Context) {
        if (benchmark.value != null || current(app).testing || !QwenModel.installed(app)) return
        val testing = Backend(false, testing = true)
        testStatus.value = "Waiting for the cleanup worker"
        backend.value = testing
        worker.execute {
            release()
            if (backend.value !== testing) return@execute
            val start = android.os.SystemClock.elapsedRealtime()
            fun elapsed() = android.os.SystemClock.elapsedRealtime() - start
            var step = "Checking available memory"
            fun report(note: String) {
                if (backend.value === testing) {
                    testStatus.value = "${elapsed() / 1000}s of 300s · $step. $note"
                }
            }
            val issue = try {
                if (!QwenModel.installed(app)) "The Qwen model is missing"
                else if (!enoughMemory(app)) "Low memory. Free at least 1.5 GB of RAM and retry"
                else {
                    val remote = VulkanConnection(app).also { gpu = it }
                    fun request(data: ByteArray?, prepare: Boolean = false): ByteArray? {
                        report("")
                        return remote.request(data, VulkanCheck.BUDGET_MS - elapsed(), prepare, ::report) {
                            backend.value !== testing
                        }
                    }
                    step = "Starting the GPU service"
                    if (request(null) == null) remote.failure ?: "GPU startup failed"
                    else {
                        val mismatch = VulkanCheck.failure { text, ramble ->
                            val name = if (ramble) "2/2 Rambler" else "1/2 Intelligent"
                            step = "$name · Preparing instructions"
                            val prefix = TranscriptGuard.prefix(ramble).encodeToByteArray()
                            if (request(prefix, true) == null) return@failure null
                            step = "$name · Checking the sample"
                            request(TranscriptGuard.prompt(text, ramble))?.decodeToString(throwOnInvalidSequence = true)
                        }
                        remote.failure ?: mismatch
                    }
                }
            } catch (_: java.nio.charset.CharacterCodingException) {
                "GPU returned invalid text"
            } catch (e: Exception) {
                "Test error (${e.javaClass.simpleName})"
            }
            synchronized(this) {
                val seconds = elapsed() / 1000
                if (backend.value !== testing) release()
                else if (issue == null && QwenModel.installed(app)) {
                    val counts = gpu?.stage?.substringAfter("Shaders ", "").orEmpty()
                    val path = if (gpu?.stage?.contains("Adreno 840 Q4_K matmul") == true) " Adreno 840 Q4_K matmul." else ""
                    select(app, true, "Both samples passed in ${seconds}s.$path" + if (counts.isEmpty()) "" else " Shaders $counts.")
                    refreshExpiry()
                } else {
                    release()
                    select(app, false, "$step (${seconds}s). ${issue ?: "Qwen model removed"}. Staying on CPU.")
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
        cancelBenchmark()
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
                    select(app, false, "${remote.failure ?: "Vulkan could not load the model"}. Switched to CPU.")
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
        if (benchmark.value == null && !current(app).testing) worker.execute {
            runCatching {
                val prefix = if (DevPlusCleanup.baseline(app)) null
                    else TranscriptGuard.prefix(mode == CleanupMode.Rambler).encodeToByteArray()
                ready(app, prefix)
            }
        }
    }

    // Called by MicCapture's background worker. Timeout includes load and queue time.
    fun refine(app: Context, text: String, mode: CleanupMode, cancelled: () -> Boolean): String? {
        if (cancelled() || benchmark.value != null || current(app).testing || !QwenModel.installed(app) || TranscriptGuard.reserved(text)) return null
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
                    select(app, false, "${remote.failure ?: "Vulkan did not finish"}. Switched to CPU for future dictation.")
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
