package ly.anoma.hex.speech

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.*
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** A driver crash should disconnect a private bound service, never take the IME down with it.
 * Only the Dev Plus debug manifest declares this service. No paths or library names cross IPC. */
internal class VulkanCleanupService : Service() {
    companion object {
        private val inference = Executors.newSingleThreadExecutor { task ->
            Thread(null, task, "hex-qwen-vulkan", 8L * 1024 * 1024)
        }
    }

    private val inbox by lazy {
        Messenger(Handler(Looper.getMainLooper()) { msg ->
            if (msg.sendingUid != Process.myUid()) return@Handler true
            val id = msg.what
            val reply = msg.replyTo ?: return@Handler true
            val input = msg.data.getByteArray("prompt")
            val prepare = msg.data.getBoolean("prepare")
            val deadline = msg.data.getLong("deadline")
            inference.execute {
                val output = runCatching {
                    val remaining = { deadline - SystemClock.elapsedRealtime() }
                    if (remaining() <= 0 || !QwenModel.installed(this) ||
                        !QwenNative.load(QwenModel.file(this).absolutePath.encodeToByteArray())) null
                    else if (input == null) byteArrayOf(1)
                    else if (remaining() <= 0) null
                    else QwenNative.run(input, remaining().coerceIn(1L, 90000L).toInt(), prepare)
                }.getOrNull()
                runCatching {
                    reply.send(Message.obtain(null as Handler?, id).apply {
                        data = Bundle().apply { putByteArray("result", output) }
                    })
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

    fun request(prompt: ByteArray?, timeout: Long, prepare: Boolean = false, cancelled: () -> Boolean): ByteArray? {
        if (dead || timeout <= 0 || cancelled()) return null
        val deadline = SystemClock.elapsedRealtime() + timeout
        val result = CompletableFuture<ByteArray?>()
        pending = result
        try {
            if (!bound) {
                bound = app.bindService(Intent(app, VulkanCleanupService::class.java), this, Context.BIND_AUTO_CREATE)
                if (!bound) return null
            }
            val remote = connected.get(minOf(5000L, timeout), TimeUnit.MILLISECONDS)
            if (dead || cancelled()) return null
            val id = ++sequence
            val response = Messenger(Handler(Looper.getMainLooper()) { msg ->
                if (msg.what == id && msg.sendingUid == Process.myUid()) result.complete(msg.data.getByteArray("result"))
                true
            })
            remote.send(Message.obtain(null as Handler?, id).apply {
                replyTo = response
                data = Bundle().apply {
                    putByteArray("prompt", prompt)
                    putLong("deadline", deadline)
                    putBoolean("prepare", prepare)
                }
            })
            while (!dead && !cancelled()) {
                val wait = deadline - SystemClock.elapsedRealtime()
                if (wait <= 0) break
                try { return result.get(minOf(wait, 100L), TimeUnit.MILLISECONDS) }
                catch (_: TimeoutException) { /* Observe cancellation between polls. */ }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (_: Exception) {
            // A dead Binder or failed bind is a recoverable GPU failure.
        } finally {
            pending = null
        }
        return null
    }
}
