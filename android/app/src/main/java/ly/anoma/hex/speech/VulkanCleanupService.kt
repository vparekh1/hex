package ly.anoma.hex.speech

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.*
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

private const val PROGRESS = 1

/** The driver lives in a private process. Only a local cache directory and fixed diagnostic
 * labels are used. No path from the caller is ever passed to native code. */
internal open class VulkanCleanupService : Service() {
    companion object {
        private val inference = Executors.newSingleThreadExecutor { task ->
            Thread(null, task, "hex-s1-vulkan", 8L * 1024 * 1024)
        }
        private var configured: S1Engine? = null
        private var probeMode: Boolean? = null // inference thread only
    }

    private val npu get() = this is HexagonCleanupService

    // Only DSP code from our signed APK. Replace the cached copy on each
    // model load so an app update or eviction cannot leave stale instructions.
    private fun dspDirectory(): ByteArray {
        val dir = File(codeCacheDir, "s1-htp")
        check(dir.isDirectory || dir.mkdirs())
        val name = "libggml-htp-v81.so"
        val tmp = File.createTempFile("dsp", ".tmp", dir)
        try {
            tmp.outputStream().use { out ->
                check(tmp.setReadOnly())
                assets.open("s1-htp/$name.bin").use { it.copyTo(out) }
            }
            check(tmp.renameTo(File(dir, name)))
        } finally { if (tmp.exists()) tmp.delete() }
        return dir.absolutePath.encodeToByteArray()
    }

    private fun releaseModel() {
        if (configured != null) S1Native.release()
        configured = null
        probeMode = null
    }

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val inbox by lazy {
        Messenger(Handler(Looper.getMainLooper()) { msg ->
            if (msg.sendingUid != Process.myUid()) return@Handler true
            val id = msg.what
            val reply = msg.replyTo ?: return@Handler true
            val input = msg.data.getByteArray("prompt")
            val engine = when {
                npu -> S1Engine.Hexagon
                msg.data.getBoolean("draft") -> S1Engine.Draft
                else -> S1Engine.Vulkan
            }
            val prepare = msg.data.getBoolean("prepare")
            val probe = msg.data.getBoolean("probe")
            val deadline = msg.data.getLong("deadline")
            fun respond(progress: Boolean, note: String?, output: ByteArray? = null) {
                runCatching {
                    reply.send(Message.obtain(null as Handler?, id).apply {
                        arg1 = if (progress) PROGRESS else 0
                        data = Bundle().apply { putString("note", note); putByteArray("result", output) }
                    })
                }
            }
            inference.execute {
                val running = AtomicBoolean(false)
                val monitor = object : Runnable {
                    override fun run() {
                        if (!running.get() || SystemClock.elapsedRealtime() >= deadline) return
                        val stage = runCatching { S1Native.vulkanStatus() }.getOrNull() ?: return
                        respond(true, stage)
                        main.postDelayed(this, 1000)
                    }
                }
                var failure: String? = null
                var output: ByteArray? = null
                try {
                    fun remaining() = deadline - SystemClock.elapsedRealtime()
                    if (remaining() <= 0) failure = "Deadline expired before startup"
                    else if (!S1Model.installed(this)) failure = "S1-mini model file is missing"
                    else {
                        if (engine != configured) {
                            releaseModel()
                            if (probe) respond(true, "Loading ${engine.label}")
                            val dir = if (npu) dspDirectory() else null
                            check(S1Native.setup(4, engine != S1Engine.Vulkan, dir))
                            configured = engine
                        }
                        if (!npu && (probeMode != probe || (probe && input == null))) {
                            if (probe) respond(true, "Loading the Vulkan library")
                            val path = runCatching {
                                val dir = File(codeCacheDir, "s1-vk-1.3.0-v1-${Build.FINGERPRINT.hashCode()}")
                                if (dir.isDirectory || dir.mkdirs()) dir.absolutePath else ""
                            }.getOrDefault("")
                            S1Native.configureVulkan(path.encodeToByteArray(), probe)
                            probeMode = probe
                        }
                        // Report only fixed stage names and counters, including for
                        // normal requests. This never enables probe-only disk writes.
                        running.set(true)
                        if (!npu) main.postDelayed(monitor, if (probe) 0L else 1000L)
                        if (!S1Native.load(S1Model.file(this).absolutePath.encodeToByteArray())) {
                            failure = if (npu) "Could not open a Hexagon v81 session on this firmware."
                                else "GPU startup failed. " + S1Native.vulkanStatus()
                        } else if (remaining() <= 0) failure = "Deadline expired while loading S1-mini"
                        else if (input == null) output = byteArrayOf(1)
                        else {
                            val cap = if (probe) VulkanCheck.BUDGET_MS else 12_000L
                            output = S1Native.run(input, remaining().coerceIn(1L, cap).toInt(), prepare)
                            if (output == null) failure = if (npu) "NPU returned no result."
                                else "GPU returned no result. " + S1Native.vulkanStatus()
                        }
                    }
                } catch (_: LinkageError) {
                    failure = if (npu) "Qualcomm FastRPC or the NPU library is unavailable."
                        else "Android could not load the Vulkan library or its entry points"
                } catch (_: OutOfMemoryError) {
                    failure = "The accelerator service ran out of memory"
                } catch (e: Exception) {
                    failure = "Accelerator service error (${e.javaClass.simpleName})"
                } finally {
                    running.set(false)
                    main.removeCallbacks(monitor)
                    val note = failure ?: if (probe && !npu) runCatching { S1Native.vulkanStatus() }.getOrNull() else null
                    respond(false, note, output)
                }
            }
            true
        })
    }

    override fun onBind(intent: Intent): IBinder = inbox.binder

    override fun onDestroy() {
        inference.execute { runCatching { releaseModel() } }
        super.onDestroy()
    }
}

internal class HexagonCleanupService : VulkanCleanupService()

/** Used serially on the cleanup worker. Main-thread callbacks only deliver replies. */
internal class AcceleratorConnection(private val app: Context, val engine: S1Engine) : ServiceConnection {
    private val connected = CompletableFuture<Messenger>()
    private var bound = false
    private var sequence = 0
    @Volatile private var dead = false
    @Volatile private var pending: CompletableFuture<ByteArray?>? = null
    @Volatile var failure: String? = null
        private set
    @Volatile var stage = "Connecting to ${engine.label} service"
        private set

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        connected.complete(Messenger(binder))
    }
    override fun onNullBinding(name: ComponentName) = disconnected()
    override fun onBindingDied(name: ComponentName) = disconnected()
    override fun onServiceDisconnected(name: ComponentName) = disconnected()
    private fun disconnected() {
        dead = true
        connected.cancel(false)
        pending?.complete(null)
    }
    fun close() {
        disconnected()
        if (bound) app.unbindService(this)
        bound = false
    }

    fun request(prompt: ByteArray?, timeout: Long, prepare: Boolean = false,
                progress: ((String) -> Unit)? = null, cancelled: () -> Boolean): ByteArray? {
        failure = null
        fun fail(note: String): ByteArray? { failure = note; return null }
        fun lost() = fail("${engine.label} service disconnected. Last stage: $stage")
        fun expired() = fail("Time limit reached. Last stage: $stage")
        if (dead) return lost()
        if (timeout <= 0) return expired()
        if (cancelled()) return null
        val deadline = SystemClock.elapsedRealtime() + timeout
        val result = CompletableFuture<ByteArray?>()
        pending = result
        try {
            if (!bound) {
                bound = app.bindService(Intent(app,
                    if (engine == S1Engine.Hexagon) HexagonCleanupService::class.java else VulkanCleanupService::class.java), this, Context.BIND_AUTO_CREATE)
                if (!bound) return fail("Android refused the ${engine.label} service connection")
            }
            val remote = connected.get(minOf(5000L, timeout), TimeUnit.MILLISECONDS)
            if (dead) return lost()
            if (cancelled()) return null
            stage = when {
                prompt == null -> "Loading S1-mini"
                prepare -> "Preparing instructions"
                else -> "Starting the rewrite"
            }
            val id = ++sequence
            val response = Messenger(Handler(Looper.getMainLooper()) { msg ->
                if (msg.what == id && msg.sendingUid == Process.myUid() && pending === result && !result.isDone) {
                    val note = msg.data.getString("note")
                    if (msg.arg1 == PROGRESS) {
                        if (note != null) { stage = note; progress?.invoke(note) }
                    } else {
                        val bytes = msg.data.getByteArray("result")
                        if (bytes == null) failure = note ?: "${engine.label} service returned an empty reply"
                        else if (note != null) stage = note
                        result.complete(bytes)
                    }
                }
                true
            })
            remote.send(Message.obtain(null as Handler?, id).apply {
                replyTo = response
                data = Bundle().apply {
                    putByteArray("prompt", prompt)
                    putLong("deadline", deadline)
                    putBoolean("prepare", prepare)
                    putBoolean("draft", engine == S1Engine.Draft)
                    putBoolean("probe", progress != null)
                }
            })
            while (!dead && !cancelled()) {
                val wait = deadline - SystemClock.elapsedRealtime()
                if (wait <= 0) return expired()
                try {
                    val bytes = result.get(minOf(wait, 100L), TimeUnit.MILLISECONDS)
                    return if (dead) lost() else bytes
                } catch (_: TimeoutException) { /* Observe cancellation between polls. */ }
            }
            if (dead) return lost()
        } catch (_: TimeoutException) {
            return fail("${engine.label} service did not connect within 5 seconds")
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return fail("GPU request interrupted")
        } catch (e: Exception) {
            if (dead) return lost()
            return fail("${engine.label} service connection failed (${e.javaClass.simpleName})")
        } finally {
            pending = null
        }
        return null
    }
}
