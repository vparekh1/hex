package ly.anoma.hex.speech

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.*
import android.system.Os
import ly.anoma.hex.diagnostics.wavSamples
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.zip.ZipFile

internal const val PROBE_TDT = 1
internal const val WARM_TDT = 2
internal const val RUN_TDT = 3
internal const val TDT_PROGRESS = 4

internal fun tdtDirectory(context: Context) = File(context.noBackupFilesDir, "parakeet-0.70.0")
internal fun tdtCache(context: Context) = File(context.codeCacheDir, "parakeet-0.70.0")

/** Extract only the authenticated model data. Preserve relative ONNX external data paths. */
internal fun unpackTdt(archive: File, directory: File) {
    val staging = File(directory.parentFile, directory.name + ".part")
    staging.deleteRecursively()
    check(staging.mkdir())
    try {
        ZipFile(archive).use { zip ->
            var remaining = 3_000_000_000L
            for (entry in zip.entries()) {
                if (entry.isDirectory) continue
                val out = File(staging, entry.name).canonicalFile
                require(out.path.startsWith(staging.canonicalPath + File.separator))
                require(entry.size in 0..remaining)
                remaining -= entry.size
                out.parentFile!!.mkdirs()
                check(out.createNewFile())
                out.outputStream().buffered().use { sink ->
                    zip.getInputStream(entry).use { check(it.copyTo(sink, 128 * 1024) == entry.size) }
                }
            }
        }
        tdtFiles(staging)
        check(staging.renameTo(directory))
    } finally {
        staging.deleteRecursively()
    }
}

internal fun tdtFiles(dir: File): Map<String, File> {
    val models = dir.walkTopDown().filter { it.isFile && it.extension == "onnx" }.toList()
    check(models.size == 3)
    return listOf("encoder", "decoder", "joint").associateWith { part ->
        models.single { it.relativeTo(dir).path.contains(part, ignoreCase = true) }
    }
}

/** Binder and QNN native state never share the keyboard process. All graph operations
 * are serialized, including release. Only the probe is allowed to compile a new graph. */
internal class ParakeetService : Service() {
    companion object {
        private val executor = Executors.newSingleThreadExecutor { task ->
            Thread(null, task, "hex-parakeet", 8L * 1024 * 1024)
        }
    }

    private var engine: ParakeetTdt? = null

    private fun open(probe: Boolean, progress: (String) -> Unit): ParakeetTdt {
        val dir = tdtDirectory(this)
        val cache = tdtCache(this)
        if (probe) {
            if (!dir.isDirectory) {
                progress("Verifying download")
                val archive = checkNotNull(NpuSpeech.store.verified(this))
                progress("Unpacking model")
                unpackTdt(archive, dir)
            }
            cache.deleteRecursively()
            check(cache.mkdirs())
        }
        val graphs = tdtFiles(dir)
        val libs = applicationInfo.nativeLibraryDir
        Os.setenv("ADSP_LIBRARY_PATH", libs, true)
        val env = OrtEnvironment.getEnvironment()
        env.setTelemetry(false)
        val tokens = assets.open("parakeet.tokens").bufferedReader().use { tdtVocabulary(it.readLines()) }
        return ParakeetTdt(env, tokens) { part ->
            val cached = File(cache, "$part.onnx")
            val path = if (probe) graphs.getValue(part) else cached
            progress(if (probe) "Compiling $part" else "Opening $part")
            check(path.isFile)
            OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(1)
                options.setInterOpNumThreads(1)
                options.addConfigEntry("session.disable_cpu_ep_fallback", "1")
                if (probe) {
                    options.addConfigEntry("ep.context_enable", "1")
                    options.addConfigEntry("ep.context_embed_mode", "0")
                    options.addConfigEntry("ep.context_file_path", cached.absolutePath)
                }
                options.addQnn(mapOf(
                    "backend_path" to "$libs/libQnnHtp.so",
                    "enable_htp_fp16_precision" to "1",
                    "htp_performance_mode" to "high_performance"
                ))
                env.createSession(path.absolutePath, options)
            }
        }
    }

    private fun release() {
        val old = engine
        engine = null
        old?.close()
    }

    private val requests = Messenger(Handler(Looper.getMainLooper()) { msg ->
        if (msg.sendingUid != Process.myUid() || msg.replyTo == null) return@Handler true
        val to = msg.replyTo
        val command = msg.what
        val data = msg.data
        fun send(code: Int, value: String) {
            try {
                to.send(Message.obtain(null as Handler?, code).apply {
                    this.data = Bundle().apply { putString("value", value) }
                })
            } catch (_: RemoteException) { /* request abandoned */ }
        }
        executor.execute {
            var stage = "Opening NPU"
            fun progress(note: String) {
                stage = note
                send(TDT_PROGRESS, note)
            }
            try {
                if (command == PROBE_TDT) {
                    release()
                    // Reopen the cache and validate the exact path future dictations will use.
                    if (!data.getBoolean("reuse")) open(true, ::progress).close()
                }
                val model = engine ?: open(false, ::progress).also { engine = it }
                when (command) {
                    WARM_TDT -> send(1, "Ready")
                    PROBE_TDT -> {
                        progress("Checking speech")
                        val clip = assets.open("speed-test.wav").use { checkNotNull(wavSamples(it.readBytes())) }
                        val start = SystemClock.elapsedRealtime()
                        check(passesParakeetProbe(model.transcribe(clip)))
                        send(1, "11 s test clip transcribed in ${SystemClock.elapsedRealtime() - start} ms. Excludes cleanup.")
                    }
                    RUN_TDT -> {
                        progress("Transcribing")
                        val raw = checkNotNull(data.getByteArray("audio"))
                        val pcm = ShortArray(raw.size / 2)
                        ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)
                        val text = model.transcribe(pcm, data.getStringArrayList("terms").orEmpty())
                        send(1, text)
                    }
                }
            } catch (error: Throwable) {
                val reason = if (error is OrtException) error.code.name else error.javaClass.simpleName
                send(0, "$stage failed ($reason).")
                release()
            }
        }
        true
    })

    override fun onBind(intent: Intent) = requests.binder
    override fun onDestroy() {
        executor.execute { release() }
        super.onDestroy()
    }
}
