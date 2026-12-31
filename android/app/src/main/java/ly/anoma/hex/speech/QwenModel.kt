package ly.anoma.hex.speech

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.io.FileOutputStream
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

/** Only the explicit Settings action can open a connection. No text, audio or hints are passed here. */
internal object QwenModel {
    private const val url = "https://huggingface.co/unsloth/Qwen3-1.7B-GGUF/resolve/" +
        "d7f544eead698dbd1f15126ef60b45a1e1933222/Qwen3-1.7B-Q4_K_M.gguf"
    private const val hash = "b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897"
    private const val size = 1107409472L
    fun file(app: Context) = File(app.noBackupFilesDir, "qwen3-1.7b-${hash.take(16)}.gguf")
    private fun partial(app: Context) = File(file(app).path + ".part")
    fun installed(app: Context) = file(app).length() == size
    fun partialSize(app: Context) = partial(app).length()

    data class State(val note: String = "", val busy: Boolean = false)
    val state = MutableStateFlow(State())
    @Volatile private var paused = false

    fun pause() { paused = true }

    @Synchronized fun remove(context: Context) {
        if (state.value.busy) return
        QwenWorker.useCpu(context.applicationContext)
        for (f in listOf(file(context), partial(context))) {
            if (f.exists() && !f.delete()) {
                state.value = State("Could not remove model. Try again.")
                return
            }
        }
        state.value = State("Model removed.")
    }

    @Synchronized fun download(context: Context) {
        val app = context.applicationContext
        if (state.value.busy || installed(app)) return
        paused = false
        state.value = State("Connecting…", true)
        Thread({
            val result = try { fetch(app) } catch (_: Exception) {
                if (paused) "Paused." else "Download interrupted. Check your connection and storage, then retry."
            }
            state.value = State(result)
        }, "hex-qwen-download").start()
    }

    private fun fetch(app: Context): String {
        val part = partial(app)
        if (part.length() > size) check(part.delete())
        val offset = part.length()
        if (app.noBackupFilesDir.usableSpace < size - offset + 64L * 1024 * 1024)
            return "Insufficient space. Free up storage and retry."
        val buffer = ByteArray(256 * 1024)
        if (offset < size) {
            val connection = URL(url).openConnection() as HttpsURLConnection
            try {
                connection.connectTimeout = 20000
                connection.readTimeout = 30000
                connection.setRequestProperty("Accept-Encoding", "identity")
                if (offset > 0) connection.setRequestProperty("Range", "bytes=$offset-")
                val append = when (connection.responseCode) {
                    206 -> {
                        check(connection.getHeaderField("Content-Range")?.startsWith("bytes $offset-") == true)
                        true
                    }
                    200 -> false
                    else -> error("Unexpected download status")
                }
                var total = if (append) offset else 0L
                connection.inputStream.use { input ->
                    FileOutputStream(part, append).use { output ->
                        while (!paused) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            check(total <= size)
                            output.write(buffer, 0, n)
                            state.value = State("Downloading ${total * 100 / size}% of 1.11 GB", true)
                        }
                        output.fd.sync()
                    }
                }
            } finally { connection.disconnect() }
        }
        if (paused) return "Paused."
        check(part.length() == size)
        state.value = State("Checking model integrity…", true)
        val digest = MessageDigest.getInstance("SHA-256")
        part.inputStream().use { input ->
            while (true) {
                if (paused) return "Paused."
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        if (digest.digest().joinToString("") { "%02x".format(it) } != hash) {
            part.delete()
            return "Model failed verification. Download again."
        }
        check(part.renameTo(file(app)))
        return "Verified and ready offline."
    }
}
