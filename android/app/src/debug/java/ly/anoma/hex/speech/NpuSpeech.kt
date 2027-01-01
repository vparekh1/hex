package ly.anoma.hex.speech

import android.content.*
import android.os.*
import androidx.compose.runtime.*
import kotlinx.coroutines.flow.MutableStateFlow
import ly.anoma.hex.Entry
import ly.anoma.hex.Rule
import ly.anoma.hex.Toggle
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** App process. The probe and speech calls share one bounded connection. Only
 * setup can compile the graphs. Never make the recorder wait for the probe. */
internal object NpuSpeech {
    internal val store = ModelStore("parakeet-v3", 2_267_581_804L,
        "a894e1b553c518d61ba00bac82e9b055efe04252035002546926108231799cae",
        "https://qaihub-public-assets.s3.us-west-2.amazonaws.com/qai-hub-models/models/parakeet_tdt/releases/v0.70.0/parakeet_tdt-onnx-float.zip",
        "zip", wifiFirst = true)
    fun refresh(app: Context) { if (S1Worker.elite) store.refresh(app) }
    private const val revision = "tdt-v3-0.70.0-ort129-qnn251-hybrid1"
    private fun prefs(app: Context) = app.getSharedPreferences("parakeet-npu", Context.MODE_PRIVATE)
    private val verified get() = revision + Build.FINGERPRINT
    private val change = MutableStateFlow(0)
    private val note = MutableStateFlow("")
    private val testing = MutableStateFlow(false)
    private val generation = AtomicInteger()
    private val worker by lazy { ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true } }
    private var idle: ScheduledFuture<*>? = null
    private var connection: Connection? = null

    fun enabled(app: Context) = S1Worker.elite && prefs(app).getString("enabled", null) == verified &&
        ModelStore.english.installed(app) != null

    private fun select(app: Context, on: Boolean, reason: String) {
        prefs(app).edit().putString("enabled", if (on) verified else null).apply()
        note.value = reason
        change.value++
    }

    fun disable(app: Context) {
        if (!S1Worker.elite) return
        generation.incrementAndGet()
        select(app, false, "")
        if (store.downloading || store.state.value == ModelStore.State.WaitingForWifi) store.delete(app)
        worker.execute { close() }
    }

    private fun close() {
        idle?.cancel(false)
        connection?.close()
        connection = null
    }

    private class Connection(private val app: Context) : ServiceConnection {
        val remote = CompletableFuture<Messenger>()
        @Volatile var lost = false
        private val bound = app.bindService(Intent(app, ParakeetService::class.java), this, Context.BIND_AUTO_CREATE)
        init { check(bound) }
        override fun onServiceConnected(name: ComponentName, binder: IBinder) { remote.complete(Messenger(binder)) }
        override fun onServiceDisconnected(name: ComponentName) { lost = true; remote.cancel(false) }
        override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)
        override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)
        fun close() {
            lost = true
            runCatching { app.unbindService(this) }
        }
    }

    private fun call(app: Context, command: Int, data: Bundle, closeCall: ((String) -> Unit)? = null, cancelled: () -> Boolean): String? {
        val probe = command == PROBE_TDT
        if (!probe && (!enabled(app) || cancelled())) return null
        val stage = AtomicReference("Connecting")
        val deadline = SystemClock.elapsedRealtime() + when (command) {
            PROBE_TDT -> 240_000L
            WARM_TDT -> 5000L
            else -> 3000L
        }
        val answer = CompletableFuture<String>()
        try {
            idle?.cancel(false)
            if (connection?.lost == true) close()
            val channel = connection ?: Connection(app).also { connection = it }
            val messenger = channel.remote.get(2500, TimeUnit.MILLISECONDS)
            val callback = Messenger(Handler(Looper.getMainLooper()) { response ->
                if (response.sendingUid == Process.myUid() && !answer.isDone) {
                    val value = response.data.getString("value").orEmpty()
                    when (response.what) {
                        TDT_PROGRESS -> { stage.set(value); if (probe) note.value = value }
                        1 -> {
                            response.data.getString("tie")?.let { closeCall?.invoke(it) }
                            answer.complete(value)
                        }
                        else -> { stage.set(value); answer.completeExceptionally(IllegalStateException()) }
                    }
                }
                true
            })
            messenger.send(Message.obtain(null as Handler?, command).apply {
                replyTo = callback
                this.data = data
            })
            while (!channel.lost && SystemClock.elapsedRealtime() < deadline) {
                if (cancelled() || !probe && !enabled(app)) { close(); return null }
                try {
                    val result = answer.get(50, TimeUnit.MILLISECONDS)
                    idle = worker.schedule({ close() }, 90, TimeUnit.SECONDS)
                    return result
                } catch (_: TimeoutException) { /* poll for cancellation or service death */ }
            }
            stage.set(stage.get() + if (channel.lost) " stopped" else " timed out")
        } catch (_: Exception) {
            // Never expose a driver exception that might contain audio, tokens or filenames.
        } finally {
            answer.cancel(false)
        }
        close()
        if (!cancelled()) {
            prefs(app).edit().remove("compiled").apply()
            select(app, false, "$stage · Using Faster English on CPU. Switch on to retry.")
        }
        return null
    }

    private fun probe(app: Context) {
        if (!testing.compareAndSet(false, true)) return
        val version = generation.get()
        note.value = "Preparing one-time check"
        worker.execute {
            try {
                close()
                val reuse = prefs(app).getString("compiled", null) == verified && tdtCache(app).resolve("encoder.onnx").isFile
                val result = call(app, PROBE_TDT, Bundle().apply { putBoolean("reuse", reuse) }) { generation.get() != version }
                if (result == null) prefs(app).edit().remove("compiled").apply()
                if (result != null && generation.get() == version && SpeechPreferences(app).fastEnglish && ModelStore.english.installed(app) != null) {
                    store.delete(app)
                    prefs(app).edit().putString("compiled", verified).apply()
                    select(app, true, result)
                }
            } finally {
                testing.value = false
                change.value++
            }
        }
    }

    fun prepare(app: Context) {
        if (!enabled(app) || testing.value) return
        worker.execute {
            if (connection == null || connection?.lost == true) call(app.applicationContext, WARM_TDT, Bundle()) { false }
            else {
                idle?.cancel(false)
                idle = worker.schedule({ close() }, 90, TimeUnit.SECONDS)
            }
        }
    }

    fun decode(app: Context, pcm: ShortArray, count: Int, hints: List<String>, closeCall: ((String) -> Unit)?, cancelled: () -> Boolean): String? {
        if (!enabled(app) || testing.value || count !in 1280..ParakeetFeatures.limit || cancelled()) return null
        val task = worker.submit<String?> {
            val bytes = ByteArray(count * 2)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm, 0, count)
            val data = Bundle().apply {
                putByteArray("audio", bytes)
                putBoolean("rememberTerms", closeCall != null)
                putStringArrayList("terms", ArrayList(hints.filter { it.length in 1..80 }.take(NpuHints.LIMIT)))
            }
            call(app.applicationContext, RUN_TDT, data, closeCall, cancelled)
        }
        return try {
            task.get(4500, TimeUnit.MILLISECONDS)?.takeIf { it.isNotBlank() && !cancelled() && enabled(app) }
        } catch (_: Exception) {
            task.cancel(true)
            if (!cancelled()) {
                select(app, false, "Speech timed out · Using Faster English on CPU. Switch on to retry.")
                worker.execute { close() }
            }
            null
        }
    }

    @Composable fun Settings(context: Context, fallbackReady: Boolean) {
        if (!S1Worker.elite) return
        val app = context.applicationContext
        val state by store.state.collectAsState()
        val status by note.collectAsState()
        val busy by testing.collectAsState()
        val revision by change.collectAsState()
        val installed = remember(revision) { tdtDirectory(app).isDirectory }
        val on = remember(revision) { enabled(app) }
        val ready = installed || state == ModelStore.State.Ready
        Rule()
        val info = when {
            busy -> "Keep Hex open. $status…"
            !fallbackReady -> "Download Faster English first for CPU fallback."
            status.isNotBlank() -> status
            on -> "English · Parakeet 0.6B with Hexagon NPU encoder and CPU decoding. Switch off for Faster English."
            !ready -> "Optional NVIDIA Parakeet TDT 0.6B v3 for English. Download over Wi-Fi first."
            else -> "Switch on to check the NPU encoder and CPU decoder with a built-in speech clip. Allow up to four minutes. Faster English stays available."
        }
        Toggle("Parakeet on NPU", info, on, enabled = !busy && (on || fallbackReady && ready),
            noteLines = Int.MAX_VALUE) { if (it) probe(app) else disable(app) }
        if (!busy && (fallbackReady || ready || state != ModelStore.State.Available)) {
            Rule()
            when {
                ready -> Entry("Parakeet 0.6B v3", if (installed) "Stored on this device." else "Download ready.",
                    "Remove", {
                        disable(app)
                        prefs(app).edit().remove("compiled").apply()
                        store.delete(app)
                        note.value = "Removing Parakeet"
                        testing.value = true
                        worker.execute {
                            try {
                                tdtDirectory(app).deleteRecursively()
                                tdtCache(app).deleteRecursively()
                            } finally {
                                note.value = ""
                                testing.value = false
                                change.value++
                            }
                        }
                    })
                state is ModelStore.State.Loading -> Entry("Downloading Parakeet", "${(state as ModelStore.State.Loading).percent}%",
                    "Cancel", { store.delete(app) })
                state == ModelStore.State.WaitingForWifi -> Entry("Waiting for Wi-Fi", "${store.megabytes} MB", "Cancel", { store.delete(app) })
                else -> Entry("Parakeet 0.6B v3", when (state) {
                    ModelStore.State.Retry(ModelStore.Problem.Space) -> "Free storage and try again."
                    is ModelStore.State.Retry -> "Download or verification failed. Try again."
                    else -> "${store.megabytes} MB from Qualcomm. Allow 7 GB free for setup."
                }, "Download", {
                    if (app.noBackupFilesDir.usableSpace < 7_000_000_000L) {
                        note.value = "Free at least 7 GB for download and compilation."
                    } else {
                        note.value = ""
                        store.download(app)
                    }
                }, noteLines = 4)
            }
        }
    }
}
