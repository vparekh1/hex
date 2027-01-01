package ly.anoma.hex.keyboard

import android.content.ClipDescription
import android.content.Context
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.net.Uri
import android.provider.OpenableColumns
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputContentInfo
import androidx.core.content.FileProvider
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

internal data class Reaction(val id: String, val title: String, val category: String, val tags: String = "") {
    fun matches(query: String) = query.trim().split(' ').all { "$title $tags $category".contains(it, true) }
}

internal object GifLibrary {
    val io by lazy { Executors.newSingleThreadExecutor { Thread(it, "Hex GIFs") } }
    private fun prefs(context: Context) = context.getSharedPreferences("gif-library", Context.MODE_PRIVATE)
    private fun directory(context: Context) = File(context.filesDir, "gifs")
    private val custom = Regex("[a-f0-9-]{36}")
    private val builtin = Regex("[0-9]{1,3}")
    fun accepts(editor: EditorInfo?) =
        editor?.contentMimeTypes?.any { ClipDescription.compareMimeTypes("image/gif", it) } == true

    fun mine(context: Context) = prefs(context).all.mapNotNull { (id, title) ->
        if (id.matches(custom) && title is String) Reaction(id, title, "Mine") else null
    }.sortedBy { it.title }

    fun all(context: Context): List<Reaction> {
        val pack = context.assets.open("reactions/index.tsv").bufferedReader().useLines { lines ->
            lines.map { line ->
                val (id, name, group, tags) = line.split('\t')
                Reaction(id, name, group, tags)
            }.toList()
        }
        return mine(context) + pack
    }

    fun list(context: Context, key: String) =
        prefs(context).getString(key, "").orEmpty().split(',').filter { it.isNotBlank() }

    fun mark(context: Context, id: String, favorite: Boolean) {
        val key = if (favorite) "Saved" else "Recent"
        val ids = list(context, key)
        val updated = if (favorite && id in ids) ids - id else listOf(id) + (ids - id)
        prefs(context).edit().putString(key, updated.take(if (favorite) 64 else 16).joinToString(",")).apply()
    }

    /** Only explicit document picker selections. Check the decoded format, canvas
     * and animation as well as bounding the copy. Never retain the source URI. */
    @Synchronized fun add(context: Context, uri: Uri): Boolean {
        if (uri.scheme != "content" || uri.authority == context.packageName + ".clipboard" || mine(context).size >= 32) return false
        val resolver = context.contentResolver
        val id = UUID.randomUUID().toString()
        val file = File(directory(context), "$id.gif")
        var ok = false
        try {
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }?.substringBeforeLast('.')?.replace(Regex("[^\\p{L}\\p{N} ]"), " ")?.trim()?.take(48)
            file.parentFile?.mkdirs()
            val copied = resolver.openInputStream(uri)?.use { input ->
                file.outputStream().use { ClipboardImages.copyLimited(input, it, 6 * 1024 * 1024) }
            }
            if (copied != true) return false
            preview(file)
            prefs(context).edit().putString(id, name?.ifBlank { null } ?: "My GIF").apply()
            ok = true
            return true
        } catch (_: Exception) { return false }
        finally { if (!ok) file.delete() }
    }

    fun preview(file: File): AnimatedImageDrawable {
        val drawable = ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) { decoder, info, _ ->
            val side = maxOf(info.size.width, info.size.height)
            require(info.mimeType == "image/gif" && info.isAnimated && side in 1..2048)
            decoder.setTargetSampleSize((side / 180).coerceAtLeast(1))
        }
        return drawable as AnimatedImageDrawable
    }

    /** Worker only. The IME grants the editor access to one GIF at send time. */
    @Synchronized fun file(context: Context, id: String): File {
        val folder = directory(context)
        val dest = File(folder, "$id.gif")
        if (id.matches(custom)) {
            require(prefs(context).contains(id) && dest.isFile)
            return dest
        }
        require(id.matches(builtin))
        if (!dest.isFile) {
            folder.mkdirs()
            val tmp = File.createTempFile("reaction", ".tmp", folder)
            try {
                context.assets.open("reactions/$id.gif").use { input -> tmp.outputStream().use { input.copyTo(it) } }
                check(tmp.renameTo(dest))
            } finally { tmp.delete() }
        }
        return dest
    }

    @Synchronized fun remove(context: Context, id: String) {
        if (!custom.matches(id)) return
        val edit = prefs(context).edit().remove(id)
        for (key in listOf("Recent", "Saved")) edit.putString(key, (list(context, key) - id).joinToString(","))
        edit.apply()
        File(directory(context), "$id.gif").delete()
    }

    fun send(context: Context, file: File, editor: EditorInfo?, connection: InputConnection?): Boolean {
        if (connection == null || !accepts(editor)) return false
        return runCatching {
            val uri = FileProvider.getUriForFile(context, context.packageName + ".clipboard", file)
            val content = InputContentInfo(uri, ClipDescription("GIF", arrayOf("image/gif")))
            connection.commitContent(content, InputConnection.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)
        }.getOrDefault(false)
    }
}
