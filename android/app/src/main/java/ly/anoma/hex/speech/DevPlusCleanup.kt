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

    private external fun loadModel(path: String): Boolean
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
        worker.execute { ready(app) }
        if (options.cleanupMode.usesQwen) QwenWorker.prepare(app)
    }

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
                loaded = loadModel(modelFolder(app).absolutePath)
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
              cancelled: () -> Boolean = { false }): String? {
        if (!BuildConfig.DEBUG || text.isBlank() || text.length > 8192) return null
        val app = context.applicationContext
        return options.cleanupMode.applyTo({ tagText(app, text, options, faster) }) { tagged ->
            QwenWorker.refine(app, tagged, options.cleanupMode, cancelled)
        }
    }

    private fun tagText(app: Context, text: String, options: SpeechOptions, faster: Boolean): String? {
        val future = worker.submit<String?> {
            if (!ready(app)) return@submit null
            val terms = (options.vocabulary + options.recognitionHints).distinct().joinToString("\n")
            runModel(text, terms, faster, options.style == Style.Casual)
        }
        return try {
            future.get(2200, TimeUnit.MILLISECONDS).also {
                Log.d(tag, if (it == null) "Using rule fallback" else "CleanupTagger v3.1 completed")
            }
        } catch (_: TimeoutException) {
            future.cancel(false)
            Log.w(tag, "Cleanup timed out")
            null
        } catch (_: InterruptedException) {
            future.cancel(false)
            Thread.currentThread().interrupt()
            null
        } catch (_: Exception) {
            Log.w(tag, "Using rule fallback")
            null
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
