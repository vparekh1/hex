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
internal class VulkanCleanupService : Service() {
    companion object {
        private val inference = Executors.newSingleThreadExecutor { task ->
            Thread(null, task, "hex-qwen-vulkan", 8L * 1024 * 1024)
        }
        private var probeMode: Boolean? = null // inference thread only
    }

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val inbox by lazy {
        Messenger(Handler(Looper.getMainLooper()) { msg ->
            if (msg.sendingUid != Process.myUid()) return@Handler true
            val id = msg.what
            val reply = msg.replyTo ?: return@Handler true
            val input = msg.data.getByteArray("prompt")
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
                        val stage = runCatching { QwenNative.vulkanStatus() }.getOrNull() ?: return
                        respond(true, stage)
                        main.postDelayed(this, 1000)
                    }
                }
                var failure: String? = null
                var output: ByteArray? = null
                try {
                    fun remaining() = deadline - SystemClock.elapsedRealtime()
                    if (remaining() <= 0) failure = "Deadline expired before GPU startup"
                    else if (!QwenModel.installed(this)) failure = "Qwen model file is missing"
                    else {
                        if (probeMode != probe || (probe && input == null)) {
                            if (probe) respond(true, "Loading the Vulkan library")
                            val path = runCatching {
                                val dir = File(codeCacheDir, "qwen-vk-1.3.0-v1-${Build.FINGERPRINT.hashCode()}")
                                if (dir.isDirectory || dir.mkdirs()) dir.absolutePath else ""
                            }.getOrDefault("")
                            QwenNative.configureVulkan(path.encodeToByteArray(), probe)
                            probeMode = probe
                        }
                        // Report only fixed stage names and counters, including for
                        // normal requests. This never enables probe-only disk writes.
                        running.set(true)
                        main.postDelayed(monitor, if (probe) 0L else 1000L)
                        if (!QwenNative.load(QwenModel.file(this).absolutePath.encodeToByteArray())) {
                            failure = "GPU startup failed. " + QwenNative.vulkanStatus()
                        } else if (remaining() <= 0) failure = "Deadline expired while loading Qwen"
                        else if (input == null) output = byteArrayOf(1)
                        else {
                            val cap = if (probe) VulkanCheck.BUDGET_MS else 12_000L
                            output = QwenNative.run(input, remaining().coerceIn(1L, cap).toInt(), prepare)
                            if (output == null) failure = "GPU returned no result. " + QwenNative.vulkanStatus()
                        }
                    }
                } catch (_: LinkageError) {
                    failure = "Android could not load the Vulkan library or its entry points"
                } catch (_: OutOfMemoryError) {
                    failure = "The GPU service ran out of memory"
                } catch (e: Exception) {
                    failure = "GPU service error (${e.javaClass.simpleName})"
                } finally {
                    running.set(false)
                    main.removeCallbacks(monitor)
                    val note = failure ?: if (probe) runCatching { QwenNative.vulkanStatus() }.getOrNull() else null
                    respond(false, note, output)
                }
            }
            true
        })
    }

    override fun onBind(intent: Intent): IBinder = inbox.binder

    override fun onDestroy() {
        inference.execute { runCatching { QwenNative.release() } }
        super.onDestroy()
    }
}

/** Used serially on the cleanup worker. Main-thread callbacks only deliver replies. */
internal class VulkanConnection(private val app: Context) : ServiceConnection {
    private val connected = CompletableFuture<Messenger>()
    private var bound = false
    private var sequence = 0
    @Volatile private var dead = false
    @Volatile private var pending: CompletableFuture<ByteArray?>? = null
    @Volatile var failure: String? = null
        private set
    @Volatile var stage = "Connecting to GPU service"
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
        fun lost() = fail("GPU service disconnected. Last stage: $stage")
        fun expired() = fail("Time limit reached. Last stage: $stage")
        if (dead) return lost()
        if (timeout <= 0) return expired()
        if (cancelled()) return null
        val deadline = SystemClock.elapsedRealtime() + timeout
        val result = CompletableFuture<ByteArray?>()
        pending = result
        try {
            if (!bound) {
                bound = app.bindService(Intent(app, VulkanCleanupService::class.java), this, Context.BIND_AUTO_CREATE)
                if (!bound) return fail("Android refused the GPU service connection")
            }
            val remote = connected.get(minOf(5000L, timeout), TimeUnit.MILLISECONDS)
            if (dead) return lost()
            if (cancelled()) return null
            stage = when {
                prompt == null -> "Loading Qwen"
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
                        if (bytes == null) failure = note ?: "GPU service returned an empty reply"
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
            return fail("GPU service did not connect within 5 seconds")
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return fail("GPU request interrupted")
        } catch (e: Exception) {
            if (dead) return lost()
            return fail("GPU service connection failed (${e.javaClass.simpleName})")
        } finally {
            pending = null
        }
        return null
    }
}
