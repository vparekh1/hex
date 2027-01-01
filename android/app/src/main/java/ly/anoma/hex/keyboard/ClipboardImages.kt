package ly.anoma.hex.keyboard

import android.content.ClipDescription
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.MediaStore
import android.util.Size
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputContentInfo
import android.widget.ImageView
import androidx.core.content.FileProvider
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.DigestOutputStream
import java.util.UUID
import java.util.concurrent.Executors

/** Only files in the private clipboard directory can be shared, individually, through commitContent. */
internal class ClipboardImageProvider : FileProvider()

/** A private clipboard file or an ephemeral MediaStore ID. Never use a clipboard URI as a path. */
@ConsistentCopyVisibility
internal data class ClipImage private constructor(val mime: String, val file: String?, val screenshotId: Long?,
                                                   val digest: String? = null) {
    val screenshot get() = screenshotId != null

    fun uri(context: Context): Uri = if (screenshotId != null) {
        ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, screenshotId)
    } else {
        FileProvider.getUriForFile(context, context.packageName + ".clipboard",
            File(ClipboardImages.directory(context), checkNotNull(file)))
    }

    companion object {
        private val extensions = mapOf("image/jpeg" to "jpg", "image/png" to "png", "image/webp" to "webp",
            "image/gif" to "gif", "image/heic" to "heic", "image/heif" to "heif", "image/avif" to "avif")
        private val validName = Regex("[a-f0-9]{32}[.][a-z]{3,4}")
        fun stored(name: String, digest: String? = null): ClipImage? {
            if (!name.matches(validName)) return null
            val mime = extensions.entries.firstOrNull { it.value == name.substringAfterLast('.') }?.key ?: return null
            return ClipImage(mime, name, null, digest)
        }
        fun create(mime: String, digest: String? = null): ClipImage? {
            val extension = extensions[mime] ?: return null
            return ClipImage(mime, UUID.randomUUID().toString().replace("-", "") + "." + extension, null, digest)
        }
        fun screenshot(id: Long, mime: String) =
            if (id > 0 && mime in extensions) ClipImage(mime, null, id) else null
    }
}

internal object ClipboardImages {
    const val MAX_BYTES = 12 * 1024 * 1024
    private const val EDGE = 192
    // Serialization keeps removal ordered with imports. Thumbnail work never waits on a clipboard provider.
    val files by lazy { Executors.newSingleThreadExecutor { Thread(it, "Hex clipboard images") } }
    private val previews by lazy { Executors.newSingleThreadExecutor { Thread(it, "Hex clipboard thumbnails") } }
    private val main by lazy { Handler(Looper.getMainLooper()) }
    fun directory(context: Context) = File(context.filesDir, "clipboard-images")

    fun copyLimited(input: InputStream, output: OutputStream, limit: Int = MAX_BYTES): Boolean {
        val buffer = ByteArray(32 * 1024)
        var total = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return total > 0
            if (count == 0 || count > limit - total) return false
            output.write(buffer, 0, count)
            total += count
        }
    }

    /** Require a grant from the copying app even when Hex has its own photo or contact permissions. */
    fun save(context: Context, uri: Uri): ClipImage? {
        if (uri.scheme != "content" || uri.authority.isNullOrBlank() ||
            context.checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) !=
            PackageManager.PERMISSION_GRANTED) return null
        return store(context, uri)
    }

    // Only the MediaStore ID from a matching screenshot row is accepted here. An arbitrary clipboard URI
    // always goes through save() and needs its own explicit grant, even with full photo access.
    fun saveScreenshot(context: Context, image: ClipImage): ClipImage? {
        if (!image.screenshot || !ScreenshotRules.allowed(context)) return null
        return store(context, image.uri(context))
    }

    private fun store(context: Context, uri: Uri): ClipImage? {
        val dir = directory(context)
        dir.mkdirs()
        val temp = File.createTempFile("pending", ".tmp", dir)
        try {
            val hash = MessageDigest.getInstance("SHA-256")
            val copied = context.contentResolver.openInputStream(uri)?.use { input ->
                DigestOutputStream(temp.outputStream(), hash).use { copyLimited(input, it) }
            }
            if (copied != true) return null
            val bounds = bounds(temp) ?: return null
            val digest = android.util.Base64.encodeToString(hash.digest(), android.util.Base64.NO_WRAP)
            val image = ClipImage.create(bounds.outMimeType ?: return null, digest) ?: return null
            if (decode(temp, bounds) == null) return null
            return image.takeIf { temp.renameTo(File(dir, checkNotNull(it.file))) }
        } finally {
            temp.delete()
        }
    }

    private fun bounds(file: File): BitmapFactory.Options? {
        val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, info)
        return info.takeIf { it.outWidth in 1..32768 && it.outHeight in 1..32768 &&
            it.outWidth.toLong() * it.outHeight <= 64_000_000L }
    }

    private fun decode(file: File, info: BitmapFactory.Options): Bitmap? {
        val options = BitmapFactory.Options().apply { inSampleSize = 1 }
        while (maxOf(info.outWidth, info.outHeight) / options.inSampleSize > EDGE) options.inSampleSize *= 2
        return BitmapFactory.decodeFile(file.path, options)
    }

    fun bind(view: ImageView, image: ClipImage?) {
        view.tag = image
        view.setImageDrawable(null)
        if (image == null) return
        val app = view.context.applicationContext
        previews.execute {
            val bitmap = runCatching {
                if (image.file != null) {
                    val source = File(directory(app), image.file)
                    bounds(source)?.let { decode(source, it) }
                } else app.contentResolver.loadThumbnail(image.uri(app), Size(EDGE, EDGE), null)
            }.getOrNull()
            main.post { if (view.tag == image) view.setImageBitmap(bitmap) }
        }
    }

    fun accepts(editor: EditorInfo?, image: ClipImage) =
        editor?.contentMimeTypes?.any { ClipDescription.compareMimeTypes(image.mime, it) } == true

    fun insert(context: Context, editor: EditorInfo?, connection: InputConnection?, image: ClipImage): Boolean {
        if (connection == null || !accepts(editor, image)) return false
        return runCatching {
            val description = ClipDescription("Image", arrayOf(image.mime))
            val content = InputContentInfo(image.uri(context), description)
            connection.commitContent(content, InputConnection.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)
        }.getOrDefault(false)
    }
}
