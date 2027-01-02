package ly.anoma.hex.keyboard

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.os.Bundle
import android.os.CancellationSignal
import android.widget.ProgressBar
import android.widget.Toast
import ly.anoma.hex.BuildConfig
import java.util.UUID

/** An IME can't receive an activity result itself. Only the IME that opened
 * this private, short-lived activity can consume its one-time read handle. */
class RecordingPickerActivity : Activity() {
    private val opening = CancellationSignal()
    private val token get() = intent.getStringExtra("request")

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (request == null || request?.id != token) return finish()
        if (state != null) return
        val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/*", "video/*"))
            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivityForResult(picker, 1)
        } catch (_: RuntimeException) {
            fail()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 1 || resultCode != RESULT_OK || request?.id != token) return finish()
        val uri = data?.data?.takeIf { it.scheme == "content" } ?: return fail()
        // Open before finishing, while the picker grant is active. Never take
        // a persistent grant or pass a URI string to a network-capable decoder.
        setContentView(ProgressBar(this))
        Thread({
            val file = try { contentResolver.openAssetFileDescriptor(uri, "r", opening) }
                catch (_: Exception) { null }
            runOnUiThread {
                val owner = request
                if (isFinishing || isDestroyed || owner == null || owner.id != token) {
                    runCatching { file?.close() }
                    finish()
                } else if (file == null) fail()
                else {
                    request = null
                    finish()
                    owner.receive(file)
                }
            }
        }, "Hex open recording").start()
    }

    private fun fail() {
        Toast.makeText(this, "Couldn’t open the recording. Try a local file.", Toast.LENGTH_SHORT).show()
        finish()
    }

    override fun onDestroy() {
        opening.cancel()
        if (isFinishing && request?.id == token) request = null
        super.onDestroy()
    }

    companion object {
        private class Request(val id: String, val receive: (AssetFileDescriptor) -> Unit)
        // Accessed on the main thread. A new pick invalidates any stale result.
        private var request: Request? = null

        internal fun open(context: Context, receive: (AssetFileDescriptor) -> Unit): String? {
            if (!BuildConfig.DEBUG) return null
            val id = UUID.randomUUID().toString()
            request = Request(id, receive)
            return try {
                context.startActivity(Intent(context, RecordingPickerActivity::class.java)
                    .putExtra("request", id)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
                id
            } catch (_: RuntimeException) {
                request = null
                Toast.makeText(context, "Couldn’t open the file picker.", Toast.LENGTH_SHORT).show()
                null
            }
        }

        internal fun forget(id: String?) {
            if (request?.id == id) request = null
        }
    }
}
