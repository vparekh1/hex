package ly.anoma.hex.speech

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import ly.anoma.hex.diagnostics.RamblerLengths
import java.util.concurrent.CancellationException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Only the worker touches llama state, except for the atomic abort flag. No transcript logging. */
internal object S1Worker {
    val status = MutableStateFlow("")
    private val worker = ScheduledThreadPoolExecutor(1) { task ->
        Thread(null, task, "hex-s1-worker", 8L * 1024 * 1024)
    }.apply { removeOnCancelPolicy = true }
    private var loaded = false
    private var expiry: ScheduledFuture<*>? = null
    private val lock = Any()
    private var active: Any? = null

    data class Backend(val engine: S1Engine = S1Engine.Cpu, val testing: Boolean = false, val note: String = "") {
        val enabled get() = !testing && engine != S1Engine.Cpu
    }
    val backend = MutableStateFlow<Backend?>(null)
    val testStatus = MutableStateFlow("")
    @Volatile private var accelerator: AcceleratorConnection? = null
    private val firmware get() = android.os.Build.FINGERPRINT
    private fun prefs(app: Context) = app.getSharedPreferences("s1-vulkan", Context.MODE_PRIVATE)
    val elite get() = android.os.Build.SOC_MODEL.let {
        it.contains("SM8850", true) || it.contains("8 Elite Gen 5", true)
    }

    @Synchronized fun current(app: Context): Backend = backend.value ?: Backend(
        S1Engine.verified(prefs(app).getString("verified", null), firmware)
    ).also { backend.value = it }

    @Synchronized private fun select(app: Context, engine: S1Engine, note: String) {
        prefs(app).edit().putString("verified", engine.profile(firmware)).apply()
        backend.value = Backend(engine, note = note)
        status.value = ""
        Benchmark.Compare.result.value = ""
    }

    private fun threads(app: Context) =
        prefs(app).getInt("threads", if (elite) 6 else 4).coerceIn(2, 6)

    private fun loadCpu(app: Context, count: Int): Boolean =
        S1Native.setup(count, true, null) && S1Native.load(S1Model.file(app).absolutePath.encodeToByteArray())

    fun retireOldModel(app: Context) {
        worker.execute {
            S1Model.retireOldModel(app.noBackupFilesDir)
            app.deleteSharedPreferences("qwen-vulkan")
        }
    }

    fun useCpu(app: Context) {
        select(app, S1Engine.Cpu, "Using CPU.")
        unload()
    }

    enum class Benchmark {
        Cpu, Compare, Tune;
        val result = MutableStateFlow("")
    }
    val benchmark = MutableStateFlow<Benchmark?>(null)
    @Volatile private var stopBenchmark = false

    fun cancelBenchmark() {
        if (benchmark.value == null) return
        stopBenchmark = true
        synchronized(lock) { if (active === benchmark) S1Native.abort() }
    }

    private fun runCpu(prompt: ByteArray, prepare: Boolean): String? {
        synchronized(lock) { active = benchmark }
        return try {
            if (stopBenchmark) null else S1Native.run(prompt, S1Benchmark.BUDGET_MS, prepare)
                ?.decodeToString(throwOnInvalidSequence = true)
        } finally {
            synchronized(lock) { active = null }
        }
    }

    @Synchronized fun startBenchmark(app: Context, kind: Benchmark) {
        val selected = current(app)
        if (benchmark.value != null || selected.testing || !S1Model.installed(app)) return
        if (kind == Benchmark.Compare && !selected.enabled) return
        stopBenchmark = false
        benchmark.value = kind
        val result = kind.result
        result.value = "Waiting for the cleanup worker…"
        worker.execute {
            var cpu: S1Benchmark.Report? = null
            fun now() = android.os.SystemClock.elapsedRealtime()
            fun cancelled() = stopBenchmark
            fun checkRunning() { if (cancelled()) throw CancellationException() }
            fun progress(step: String) {
                result.value = (if (cpu == null) "CPU" else selected.engine.label) + " · $step"
            }
            fun failure(note: String) {
                val completed = cpu
                result.value = if (completed == null) "CPU test failed. $note"
                    else "${selected.engine.label} comparison incomplete. $note\nCPU · ${completed.single()}"
            }
            try {
                release()
                checkRunning()
                if (!enoughMemory(app)) {
                    failure("Free at least 1.5 GB of RAM and check the S1-mini installation.")
                    return@execute
                }
                if (kind == Benchmark.Tune) {
                    val trial = S1Benchmark.tune(::cancelled, ::progress, ::now, { count ->
                        release()
                        loaded = loadCpu(app, count)
                        check(loaded)
                    }, ::runCpu)
                    checkRunning()
                    if (trial.best != null) {
                        prefs(app).edit().putInt("threads", trial.best).apply()
                        Benchmark.Cpu.result.value = ""
                        Benchmark.Compare.result.value = ""
                    }
                    result.value = "${S1Native.kernel} · ${trial.message}"
                    return@execute
                }
                progress("Loading S1-mini…")
                val start = now()
                loaded = loadCpu(app, threads(app))
                checkRunning()
                check(loaded)
                val loadMs = now() - start
                if (kind == Benchmark.Cpu) {
                    result.value = "${S1Native.kernel} · up to ${threads(app)} threads\n" + S1Benchmark.measure(loadMs, ::cancelled, ::progress, ::now, ::runCpu)
                    return@execute
                }
                val baseline = S1Benchmark.rambler(loadMs, ::cancelled, ::progress, ::now, ::runCpu)
                cpu = baseline
                release()
                checkRunning()
                if (!enoughMemory(app)) {
                    failure("Free at least 1.5 GB of RAM and check the S1-mini installation.")
                    return@execute
                }
                // Use the normal accelerator service directly. A failed request must never time a CPU retry.
                progress("Loading S1-mini…")
                val remote = AcceleratorConnection(app, selected.engine).also { accelerator = it }
                val budget = S1Benchmark.BUDGET_MS.toLong()
                val remoteStart = now()
                if (remote.request(null, budget, cancelled = ::cancelled) == null) {
                    checkRunning()
                    failure(remote.failure ?: "Accelerator startup failed.")
                    return@execute
                }
                val accelerated = S1Benchmark.rambler(now() - remoteStart, ::cancelled, ::progress, ::now) { prompt, prepare ->
                    val bytes = remote.request(prompt, budget, prepare, cancelled = ::cancelled)
                    checkRunning()
                    checkNotNull(bytes).decodeToString(throwOnInvalidSequence = true)
                }
                result.value = "${S1Native.kernel} · up to ${threads(app)} threads\n" +
                    S1Benchmark.compare(baseline, accelerated, selected.engine.label)
            } catch (_: CancellationException) {
                result.value = "Benchmark cancelled."
            } catch (e: Throwable) {
                if (e !is Exception && e !is LinkageError && e !is OutOfMemoryError) throw e
                failure(accelerator?.failure ?: "Could not complete the test (${e.javaClass.simpleName}).")
            } finally {
                release()
                benchmark.value = null
            }
        }
    }

    @Synchronized fun test(app: Context, engine: S1Engine) {
        if (engine == S1Engine.Cpu || (engine == S1Engine.Hexagon && !elite)) return
        if (benchmark.value != null || current(app).testing || !S1Model.installed(app)) return
        select(app, S1Engine.Cpu, "")
        val testing = Backend(engine, testing = true)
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
                if (!S1Model.installed(app)) "The S1-mini model is missing"
                else if (!enoughMemory(app)) "Low memory. Free at least 1.5 GB of RAM and retry"
                else {
                    val remote = AcceleratorConnection(app, engine).also { accelerator = it }
                    fun request(data: ByteArray?, prepare: Boolean = false): ByteArray? {
                        report("")
                        return remote.request(data, VulkanCheck.BUDGET_MS - elapsed(), prepare, ::report) {
                            backend.value !== testing
                        }
                    }
                    step = "Starting the ${engine.label} service"
                    if (request(null) == null) remote.failure ?: "Accelerator startup failed"
                    else {
                        val mismatch = VulkanCheck.failure { text, ramble ->
                            val name = if (ramble) "2/3 Rambler" else "1/3 Intelligent"
                            step = "$name · Preparing instructions"
                            val prefix = TranscriptGuard.prefill()
                            if (request(prefix, true) == null) return@failure null
                            step = "$name · Checking the sample"
                            request(TranscriptGuard.prompt(text))?.decodeToString(throwOnInvalidSequence = true)
                        }
                        remote.failure ?: mismatch ?: run {
                            // The two tiny probes are allowed to compile shaders. Now
                            // use the real service path and deadlines for a full section.
                            step = "3/3 Rambler · 70 words under the dictation deadline"
                            report("")
                            val issue = VulkanCheck.section { prompt, prepare ->
                                val ms = minOf(S1Benchmark.BUDGET_MS.toLong(), VulkanCheck.BUDGET_MS - elapsed())
                                remote.request(prompt, ms, prepare) { backend.value !== testing }
                                    ?.decodeToString(throwOnInvalidSequence = true)
                            }
                            remote.failure ?: issue
                        }
                    }
                }
            } catch (_: java.nio.charset.CharacterCodingException) {
                "Accelerator returned invalid text"
            } catch (e: Exception) {
                "Test error (${e.javaClass.simpleName})"
            }
            synchronized(this) {
                val seconds = elapsed() / 1000
                if (backend.value !== testing) release()
                else if (issue == null && S1Model.installed(app)) {
                    val counts = accelerator?.stage?.substringAfter("Shaders ", "").orEmpty()
                    select(app, engine, "All three samples passed in ${seconds}s." + if (counts.isEmpty()) "" else " Shaders $counts.")
                    refreshExpiry()
                } else {
                    release()
                    select(app, S1Engine.Cpu, "$step (${seconds}s). ${issue ?: "S1-mini model removed"}. Staying on CPU.")
                }
            }
        }
    }

    private fun refreshExpiry() {
        expiry?.cancel(false)
        expiry = worker.schedule({ release() }, 60, TimeUnit.SECONDS)
    }

    private fun release() {
        accelerator?.close()
        accelerator = null
        expiry?.cancel(false)
        if (loaded) S1Native.release()
        loaded = false
    }

    fun unload() {
        cancelBenchmark()
        synchronized(lock) { if (active != null) S1Native.abort() }
        worker.execute { release() }
        status.value = ""
    }

    private fun enoughMemory(app: Context): Boolean {
        if (!S1Model.installed(app)) return false
        val info = ActivityManager.MemoryInfo()
        app.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info)
        if (info.lowMemory || info.availMem < (if (loaded || accelerator != null) 512L else 1536L) * 1024 * 1024) {
            release()
            return false
        }
        return true
    }

    private fun ready(app: Context, prefix: ByteArray? = null): Boolean {
        if (current(app).enabled) {
            if (!enoughMemory(app)) return false
            if (accelerator == null || prefix != null) {
                val remote = accelerator ?: AcceleratorConnection(app, current(app).engine).also { accelerator = it }
                val ack = remote.request(prefix, 12000, prepare = true) { !current(app).enabled }
                if (ack == null) {
                    release()
                    if (!current(app).enabled) return false
                    select(app, S1Engine.Cpu, "${remote.failure ?: "Accelerator could not load the model"}. Switched to CPU.")
                    return readyCpu(app, prefix)
                }
                val adreno = ack.singleOrNull() == '2'.code.toByte()
                Log.d("HexDevPlus", "${remote.engine.label} prefill=${prefix != null} adreno840=$adreno")
            }
            refreshExpiry()
            return true
        }
        return readyCpu(app, prefix)
    }

    private fun readyCpu(app: Context, prefix: ByteArray? = null): Boolean {
        if (accelerator != null) release()
        if (!enoughMemory(app)) return false
        if (!loaded) loaded = loadCpu(app, threads(app))
        if (loaded) {
            refreshExpiry()
            if (prefix != null) S1Native.run(prefix, 12000, prepare = true)
        }
        return loaded
    }

    // Live keyboard requests take priority over a long diagnostics run.
    @Volatile private var liveSession = Any()

    fun prepare(app: Context, style: Style) {
        liveSession = Any()
        if (benchmark.value == null && !current(app).testing) worker.execute {
            runCatching {
                val prefix = if (DevPlusCleanup.baseline(app)) null
                    else TranscriptGuard.prefill(style)
                ready(app, prefix)
            }
        }
    }

    // Called by the transcription worker. A GPU failure used to skip this
    // section entirely. A recovery gets its own deadline even if the GPU hung.
    fun refine(app: Context, text: String, mode: CleanupMode, style: Style, cancelled: () -> Boolean): String? {
        // A recording may already have been open when diagnostics started.
        liveSession = Any()
        fun stopped() = cancelled() || Thread.currentThread().isInterrupted ||
            benchmark.value != null || current(app).testing || !S1Model.installed(app)
        if (stopped() || TranscriptGuard.reserved(text)) return null
        val selected = current(app)
        val prompt = TranscriptGuard.prompt(text, style)
        return S1Rewrite.run(text, mode, selected.enabled, ::stopped,
            attempt = { vulkan -> attempt(app, prompt, vulkan, ::stopped) },
            disableGpu = { issue ->
                synchronized(this) {
                    if (backend.value === selected) select(app, S1Engine.Cpu, "$issue Switched to CPU.")
                }
            },
            report = { status.value = it }, accelerator = selected.engine.label)
    }

    // Fixed prompts only. Use attempt directly so a failed accelerator cannot
    // select a different engine or contribute a CPU fallback to the timings.
    fun performanceReport(app: Context, cancelled: () -> Boolean): String {
        val session = liveSession
        val selected = current(app)
        if (!S1Model.installed(app)) return "S1-mini skipped. Model missing."
        if (selected.testing || benchmark.value != null || worker.activeCount != 0)
            return "S1-mini skipped. Worker busy."
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        fun stopped() = cancelled() || Thread.currentThread().isInterrupted || liveSession !== session ||
            backend.value !== selected || benchmark.value != null || System.nanoTime() >= deadline
        return try {
            S1PrefixCheck.report(selected.engine.label, ::stopped, { System.nanoTime() / 1_000_000 }) { prompt, prepare ->
                attempt(app, prompt, selected.enabled, ::stopped, prepare)
            }
        } catch (_: CancellationException) {
            when {
                cancelled() || Thread.currentThread().isInterrupted -> throw CancellationException()
                System.nanoTime() >= deadline -> "S1-mini stopped. Time limit reached."
                else -> "S1-mini stopped. Worker busy or engine changed."
            }
        }
    }

    // Called on the diagnostics executor. Keep the same backend throughout.
    // An experimental long prompt timing out must never switch live cleanup to CPU.
    fun compareRambles(app: Context, windows: Boolean, progress: (String) -> Unit, cancelled: () -> Boolean): String {
        val session = liveSession
        val selected = current(app)
        if (!S1Model.installed(app)) return "Download S1-mini in Dictation before comparing rambles."
        if (selected.testing || benchmark.value != null) return "Finish the current S1-mini test first."
        fun stopped() = cancelled() || liveSession !== session || backend.value !== selected || benchmark.value != null
        fun pass(prompt: ByteArray, prepare: Boolean) = attempt(app, prompt, selected.enabled, ::stopped, prepare)
        progress("Warming up S1-mini on ${selected.engine.label}…")
        val warm = pass(TranscriptGuard.prompt("Please check the date."), false)
        if (stopped()) throw CancellationException()
        if (warm.text.isNullOrBlank()) return warm.issue ?: "S1-mini could not finish the warm-up."
        fun clock() = System.nanoTime() / 1_000_000
        if (windows) return RamblerLengths.windows(selected.engine.label, ::stopped, progress, ::clock, ::pass)
        return RamblerLengths.compare(::stopped, progress, ::clock, ::pass)
            .report(selected.engine.label)
    }

    private fun attempt(app: Context, prompt: ByteArray, vulkan: Boolean,
                        cancelled: () -> Boolean, prepare: Boolean = false): S1Rewrite.Attempt {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(S1Benchmark.BUDGET_MS.toLong())
        fun remaining() = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
        val engine = if (vulkan) current(app).engine.label else "CPU"
        fun timeout(): S1Rewrite.Attempt {
            val stage = if (vulkan) accelerator?.stage?.let { " Last stage was $it." }.orEmpty() else ""
            return S1Rewrite.Attempt(issue = "$engine timed out after 12 s.$stage")
        }
        val token = Any()
        val future = worker.submit<S1Rewrite.Attempt> {
            if (cancelled() || remaining() <= 0) return@submit timeout()
            if (vulkan) {
                if (!current(app).enabled) return@submit S1Rewrite.Attempt(issue = "Accelerator unavailable.")
                if (!enoughMemory(app)) return@submit S1Rewrite.Attempt(issue = "Low memory.")
                // A cold request can load and run in one IPC. The same deadline
                // covers binding, model load and generation, even without prefill.
                val remote = accelerator ?: AcceleratorConnection(app, current(app).engine).also { accelerator = it }
                val result = try {
                    remote.request(prompt, remaining(), prepare) { cancelled() || !current(app).enabled }
                        ?.decodeToString(throwOnInvalidSequence = true)
                } catch (_: java.nio.charset.CharacterCodingException) { null }
                if (result.isNullOrBlank() || cancelled() || !current(app).enabled || remaining() <= 0) {
                    val failure = if (remaining() <= 0) timeout() else
                        S1Rewrite.Attempt(issue = remote.failure ?: "$engine returned no usable text.")
                    release()
                    return@submit failure
                }
                refreshExpiry()
                return@submit S1Rewrite.Attempt(result)
            }
            if (!readyCpu(app)) return@submit S1Rewrite.Attempt(issue = "CPU could not load S1-mini.")
            synchronized(lock) {
                if (cancelled() || remaining() <= 0) return@submit timeout()
                active = token
            }
            try {
                val result = S1Native.run(prompt, remaining().coerceAtLeast(1).toInt(), prepare)
                    ?.decodeToString(throwOnInvalidSequence = true)
                S1Rewrite.Attempt(result)
            } finally {
                synchronized(lock) { active = null }
            }
        }
        try {
            while (!cancelled() && remaining() > 0) {
                val result = try {
                    future.get(minOf(15L, remaining().coerceAtLeast(1)), TimeUnit.MILLISECONDS)
                } catch (_: TimeoutException) { continue }
                return if (remaining() <= 0) timeout() else result
            }
            return timeout()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return S1Rewrite.Attempt(issue = "Cleanup interrupted.")
        } catch (_: Exception) {
            return S1Rewrite.Attempt(issue = "$engine could not finish.")
        } finally {
            future.cancel(false)
            synchronized(lock) { if (active === token) S1Native.abort() }
        }
    }
}
