package ly.anoma.hex.speech

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.io.FileOutputStream
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

/** Only the explicit Settings action can open a connection. No text, audio or hints are passed here. */
internal object S1Model {
    private const val url = "https://github.com/tjmehta/s1-mini-gguf-q6k/releases/download/v1/s1-mini-q6_k.gguf"
    private const val hash = "dfcec929637557c5d25296fed8021789146f35e581607d19dcdbeebb8ec30bc9"
    private const val size = 622733760L
    fun file(app: Context) = File(app.noBackupFilesDir, "s1-mini-q6k-${hash.take(16)}.gguf")

    // Only the two paths owned by the retired Dev Plus downloader. Never scan
    // shared storage or touch recordings, dictionaries or the replacement file.
    fun retireOldModel(root: File) {
        val name = "qwen3-1.7b-b139949c5bd74937.gguf"
        for (path in listOf(name, "$name.part")) File(root, path).let { if (it.isFile) it.delete() }
    }

    private fun partial(app: Context) = File(file(app).path + ".part")
    fun installed(app: Context) = file(app).length() == size
    fun partialSize(app: Context) = partial(app).length()

    data class State(val note: String = "", val busy: Boolean = false)
    val state = MutableStateFlow(State())
    @Volatile private var paused = false

    fun pause() { paused = true }

    @Synchronized fun remove(context: Context) {
        if (state.value.busy) return
        S1Worker.useCpu(context.applicationContext)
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
        }, "hex-s1-download").start()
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
                            state.value = State("Downloading ${total * 100 / size}% of 623 MB", true)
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
