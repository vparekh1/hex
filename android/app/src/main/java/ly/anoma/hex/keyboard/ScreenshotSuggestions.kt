package ly.anoma.hex.keyboard

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import java.util.concurrent.Executors

internal object ScreenshotRules {
    val permission get() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES
        else Manifest.permission.READ_EXTERNAL_STORAGE
    fun allowed(context: Context) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    /** Android and ColorOS use Pictures/Screenshots or DCIM/Screenshots. Ignore old pictures synced today. */
    fun captureTime(path: String, name: String, added: Long, taken: Long, since: Long, now: Long,
                    lifetime: Long = JustCopied.FRESH_MS): Long? {
        val folder = path.trim('/').lowercase()
        if (folder !in setOf("pictures/screenshots", "dcim/screenshots", "screenshots") &&
            !(folder in setOf("pictures", "dcim") && name.startsWith("Screenshot", ignoreCase = true))) return null
        val at = if (taken > 0) taken else added
        return at.takeIf { since > 0 && it > since && now - it in 0 until lifetime }
    }
}

/** Stored separately from the system clipboard timestamp. Clearing, deleting or evicting an image must
 * never bring it back on the next scan. MediaStore can timestamp multiple captures in the same second. */
internal data class ScreenshotCursor(val at: Long = 0L, val id: Long = 0L) {
    fun select(items: List<ClipboardItem>) = items.filter {
        val row = it.image?.screenshotId ?: return@filter false
        it.copiedAt > at || (it.copiedAt == at && row > id)
    }.distinctBy { it.image?.screenshotId }
        .sortedWith(compareByDescending<ClipboardItem> { it.copiedAt }.thenByDescending { it.image?.screenshotId })
        .take(ClipboardRules.RECENT)

    companion object {
        fun after(item: ClipboardItem) = ScreenshotCursor(item.copiedAt, checkNotNull(item.image?.screenshotId))
    }
}

/** Preview-only mode observes while an eligible editor is visible. History mode also watches while the
 * IME service is idle and catches up on the last hour when Android restarts it. */
internal class ScreenshotSuggestions(context: Context, private val refresh: () -> Unit) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "Hex screenshot suggestions") }
    private val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    private var since = 0L
    @Volatile private var saveSince = 0L
    private var version = 0L
    private var running = false
    private var observing = false
    var latest: ClipboardItem? = null
        private set

    private val observer = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) {
            if (since != 0L || saveSince != 0L) schedule(250)
        }
    }

    fun watch(start: Long, history: Long = 0L) {
        val allowed = (start > 0 || history > 0) && ScreenshotRules.allowed(app)
        if (!allowed && since == 0L && saveSince == 0L) return
        since = if (allowed) start else 0L
        saveSince = if (allowed) history else 0L
        if (since == 0L) {
            main.removeCallbacks(expire)
            latest = null
        }
        if (!allowed) {
            version++
            main.removeCallbacks(scan)
            if (observing) app.contentResolver.unregisterContentObserver(observer)
            observing = false
            return
        }
        if (!observing) observing = runCatching {
            app.contentResolver.registerContentObserver(collection, true, observer)
        }.isSuccess
        schedule(0)
    }

    fun close() {
        watch(0)
        worker.shutdownNow()
    }

    private fun schedule(delay: Long) {
        version++
        main.removeCallbacks(scan)
        main.postDelayed(scan, delay)
    }

    private val expire = Runnable { latest = null; refresh() }
    private val scan = Runnable { query() }

    private fun query() {
        if (running || (since == 0L && saveSince == 0L)) return
        running = true
        val token = version
        val start = since
        val save = saveSince
        worker.execute {
            val rows = runCatching { recent(start, save) }.getOrDefault(emptyList())
            main.post {
                running = false
                if (since == 0L && saveSince == 0L) return@post
                if (token != version) {
                    schedule(100)
                    return@post
                }
                if (save > 0) {
                    ClipboardHistory.saveScreenshots(app, rows.filter { it.copiedAt > save }) { saveSince == save }
                }
                val result = if (start > 0) JustCopied.fresh(rows, System.currentTimeMillis(), start) else null
                if (result != latest) {
                    latest = result
                    main.removeCallbacks(expire)
                    if (result != null) main.postDelayed(expire,
                        (result.copiedAt + JustCopied.FRESH_MS - System.currentTimeMillis()).coerceAtLeast(0))
                    refresh()
                }
            }
        }
    }

    private fun recent(start: Long, save: Long): List<ClipboardItem> {
        val since = if (start == 0L || save == 0L) maxOf(start, save) else minOf(start, save)
        val lifetime = if (save > 0) ClipboardRules.LIFETIME_MS else JustCopied.FRESH_MS
        val rows = mutableListOf<ClipboardItem>()
        val now = System.currentTimeMillis()
        val columns = arrayOf("_id", "mime_type", "relative_path", "_display_name", "date_added", "datetaken")
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION,
                "date_added >= ? AND is_pending = 0 AND is_trashed = 0 AND (relative_path LIKE ? OR _display_name LIKE ?)")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                arrayOf((maxOf(since, now - lifetime) / 1000).toString(), "%Screenshots/", "Screenshot%"))
            putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf("date_added", "_id"))
            putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
            putInt(ContentResolver.QUERY_ARG_LIMIT, if (save > 0) 64 else 8)
        }
        app.contentResolver.query(collection, columns, args, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val at = ScreenshotRules.captureTime(cursor.getString(2).orEmpty(), cursor.getString(3).orEmpty(),
                    cursor.getLong(4) * 1000, cursor.getLong(5), since, now, lifetime) ?: continue
                val image = ClipImage.screenshot(cursor.getLong(0), cursor.getString(1).orEmpty()) ?: continue
                rows.add(ClipboardItem("", at, image = image))
            }
        }
        return rows
    }
}
