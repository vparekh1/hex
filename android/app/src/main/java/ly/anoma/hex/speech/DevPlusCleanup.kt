package ly.anoma.hex.speech

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import ly.anoma.hex.BuildConfig
import java.io.File
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** A single worker owns all native state. No audio, text or hints leave the process. */
internal object DevPlusCleanup {
    private const val tag = "HexDevPlus"
    private val worker = ScheduledThreadPoolExecutor(1) { task ->
        Thread(null, task, "hex-cleanup-v3", 4L * 1024 * 1024)
    }.apply { removeOnCancelPolicy = true }

    private external fun loadModel(path: String, half: Boolean): Boolean
    private external fun runModel(text: String, terms: String, faster: Boolean, casual: Boolean): String?
    private external fun unloadModel()

    // Accessed only on the model worker.
    private var loaded = false
    private var expiry: ScheduledFuture<*>? = null

    fun prepare(context: Context, options: SpeechOptions) {
        if (!BuildConfig.DEBUG || !options.clean || options.translate || options.style == Style.Verbatim) return
        if (options.spoken != DictationLanguage.English && DictationLanguage.English !in options.candidates) return
        val app = context.applicationContext
        if (options.cleanupMode == CleanupMode.Standard) return
        if (options.cleanupMode != CleanupMode.Intelligent || options.intelligentSmart) worker.execute { ready(app) }
        if (options.cleanupMode.usesS1) S1Worker.prepare(app)
    }

    // Private, debug-only A/B switch. Check on a background worker before load.
    fun baseline(app: Context) = File(app.noBackupFilesDir, "cleanup-baseline").isFile

    private fun ready(app: Context): Boolean {
        return try {
            val info = ActivityManager.MemoryInfo()
            app.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info)
            if (info.lowMemory || info.availMem < 512L * 1024 * 1024) {
                release()
                return false
            }
            if (!loaded) {
                System.loadLibrary("hexcleanup")
                val path = modelFolder(app).absolutePath
                val soc = android.os.Build.SOC_MODEL
                val elite = soc.contains("SM8850", ignoreCase = true) ||
                    soc.contains("8 Elite Gen 5", ignoreCase = true)
                val half = elite && !baseline(app) && loadModel(path, true)
                loaded = half || loadModel(path, false)
                if (loaded) Log.d(tag, "Smart fp16=$half")
                if (!loaded) Log.w(tag, "Cleanup model refused to load")
            }
            if (loaded) {
                expiry?.cancel(false)
                expiry = worker.schedule({ release() }, 120, TimeUnit.SECONDS)
            }
            loaded
        } catch (_: Exception) {
            Log.w(tag, "Cleanup model unavailable")
            false
        } catch (_: LinkageError) {
            Log.w(tag, "Cleanup library unavailable")
            false
        }
    }

    private fun release() {
        if (loaded) unloadModel()
        loaded = false
    }

    /** Called on MicCapture's transcription worker. A late answer is discarded, never pasted later. */
    fun clean(context: Context, text: String, options: SpeechOptions, faster: Boolean,
              boundary: RamblerContext.Boundary? = null, expired: () -> Boolean = { false },
              stats: RamblerStats? = null, note: (String) -> Unit = {}, cancelled: () -> Boolean = { false }): String? {
        if (!BuildConfig.DEBUG || text.isBlank() || text.length > 8192) return null
        val app = context.applicationContext
        val direct = options.cleanupMode == CleanupMode.Intelligent && !options.intelligentSmart && S1Model.installed(app)
        val fallback = if (direct) "recognized" else "Smart"
        return options.cleanupMode.applyTo({
            if (cancelled() || expired()) null else if (direct) text else timed("Smart", stats) {
                tagText(app, text, options, faster) { cancelled() || expired() }
            }.also {
                if (it.isNullOrBlank() && options.cleanupMode.usesS1 && !cancelled()) {
                    S1Worker.status.value = "Smart did not finish. Skipped S1-mini and used Android rules."
                    note("Cleanup used Android rules.")
                }
            }
        }) { tagged ->
            val mode = options.cleanupMode
            val selected = S1Worker.current(app)
            val input = boundary?.input(tagged) ?: tagged
            stats?.lastWindow = input.count { it.isWhitespace() } + 1
            if (stats != null && !boundary?.prefix.isNullOrBlank() && !expired()) stats.overlaps++
            val result = timed(mode.name, stats) {
                S1Worker.refine(app, input, mode) { cancelled() || expired() }?.let { output ->
                    if (boundary == null) output else boundary.extract(tagged, output)
                }
            }
            if (result != null && stats != null) stats.accepted++
            if (!cancelled()) when {
                result == null && expired() -> {
                    S1Worker.status.value = "${mode.name} reached its time limit. Kept $fallback text."
                    note(S1Worker.status.value)
                }
                result == null -> note("${mode.name} could not use this rewrite. Kept $fallback text.")
                selected.enabled && !S1Worker.current(app).enabled -> note("${selected.engine.label} unavailable. Used CPU.")
                boundary?.revised == true -> note("${mode.name} revised the preceding text.")
                mode == CleanupMode.Rambler && result == tagged.trim() -> note("Rambler left the wording unchanged.")
            }
            result
        }
    }

    // Time the wait experienced after ASR, including queueing. Never record content.
    private inline fun timed(stage: String, stats: RamblerStats?, run: () -> String?): String? {
        val start = System.nanoTime()
        return run().also { result ->
            val ms = (System.nanoTime() - start) / 1_000_000
            if (stats != null) {
                if (stage == "Smart") stats.smartMs += ms else stats.rewriteMs += ms
            }
            Log.d(tag, "$stage wait_ms=$ms accepted=${result != null}")
        }
    }

    private fun tagText(app: Context, text: String, options: SpeechOptions, faster: Boolean, stopped: () -> Boolean): String? {
        val future = worker.submit<String?> {
            if (stopped() || !ready(app) || stopped()) return@submit null
            val terms = (options.vocabulary + options.recognitionHints).distinct().joinToString("\n")
            runModel(text, terms, faster, options.style == Style.Casual)
        }
        val deadline = System.nanoTime() + 2_200_000_000L
        try {
            while (!stopped() && System.nanoTime() < deadline) {
                try {
                    return future.get(15, TimeUnit.MILLISECONDS)
                } catch (_: TimeoutException) { /* Observe Stop while native inference runs. */ }
            }
            future.cancel(false)
            return null
        } catch (_: InterruptedException) {
            future.cancel(false)
            Thread.currentThread().interrupt()
            return null
        } catch (_: Exception) {
            Log.w(tag, "Using rule fallback")
            return null
        }
    }

    // APK assets are authenticated by the APK signature. Publish only a complete copy.
    private fun modelFolder(app: Context): File {
        val root = app.noBackupFilesDir
        val dir = File(root, "cleanup-v3-e8e468e3e36b")
        if (dir.isDirectory) return dir
        val temp = File(root, dir.name + ".tmp")
        temp.deleteRecursively()
        check(temp.mkdir())
        try {
            for (name in listOf("runtime.json", "tokenizer.json", "cleanup_tagger_v3.int8.onnx")) {
                app.assets.open("cleanup-v3/$name").use { input ->
                    File(temp, name).outputStream().use { output -> input.copyTo(output) }
                }
            }
            check(temp.renameTo(dir))
            return dir
        } finally {
            temp.deleteRecursively()
        }
    }
}
