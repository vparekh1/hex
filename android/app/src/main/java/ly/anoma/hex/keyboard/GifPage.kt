package ly.anoma.hex.keyboard

import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewTreeObserver
import android.view.inputmethod.EditorInfo
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import ly.anoma.hex.R
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** Inside the existing IME menu. Search keys never enter the host editor. */
internal class GifPage(private val ime: HexKeyboard, private val body: LinearLayout, private val close: () -> Unit) {
    private companion object {
        const val columns = 3
        val network = Executors.newFixedThreadPool(3) { Thread(it, "Hex Tenor") }
    }
    private val app = ime.applicationContext
    private val context = body.context
    private fun dp(n: Int) = (context.resources.displayMetrics.density * n).roundToInt()
    private var editor: EditorInfo? = null
    private var results: List<TenorGif>? = null
    private var busy = false
    private var category = "All"
    private var query = ""
    private var catalog = emptyList<Reaction>()
    @Volatile private var generation = 0

    fun open(remote: Boolean = ime.feedback.tenorGifs, term: String = "") {
        release()
        val request = generation
        editor = ime.currentInputEditorInfo
        if (remote && ime.feedback.tenorGifs) category = "Tenor"
        query = term
        body.addView(label("Loading GIFs…"))
        GifLibrary.io.execute {
            val items = runCatching { GifLibrary.all(app) }.getOrDefault(emptyList())
            body.post {
                if (current(request)) {
                    catalog = items
                    render()
                }
            }
        }
    }

    private fun allowed() = ime.imageField && ime.feedback.gifKeyboard && editor === ime.currentInputEditorInfo
    private fun current(request: Int) = request == generation && allowed()
    private fun online(request: Int) = current(request) && ime.feedback.tenorGifs
    private fun stop() {
        generation++
        busy = false
        body.removeAllViews()
    }

    fun release() {
        stop()
        editor = null
        results = null
        category = "All"
        query = ""
        catalog = emptyList()
    }

    private fun label(value: String, active: Boolean = false, click: (() -> Unit)? = null) =
        TextView(context).apply {
            text = value
            gravity = Gravity.CENTER
            setTextColor(context.getColor(if (active) R.color.ink else R.color.quiet))
            textSize = if (active) 15f else 14f
            minimumHeight = dp(40)
            setPadding(dp(8), 0, dp(8), 0)
            if (active) background = GradientDrawable().apply {
                setColor(context.getColor(R.color.ink) and 0xffffff or 0x20000000)
                cornerRadius = dp(20).toFloat()
            }
            if (click != null) {
                isFocusable = true
                val request = generation
                setOnClickListener { if (current(request)) click() }
            }
        }

    private fun show(group: String) {
        category = group
        query = ""
        results = null
        render()
    }

    private fun render(keepScroll: Boolean = false) {
        stop()
        if (!allowed()) return
        if (!keepScroll) (body.parent as? android.widget.ScrollView)?.scrollTo(0, 0)
        val remote = category == "Tenor"
        if (!remote || ime.feedback.tenorGifs) {
            body.addView(label(query.ifEmpty { if (remote) "Search Tenor GIFs" else "Search offline GIFs" }, true) {
                ime.startGifSearch(remote, query)
            }.apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(16), 0, dp(16), 0)
                compoundDrawablePadding = dp(10)
                setCompoundDrawablesRelativeWithIntrinsicBounds(context.getDrawable(R.drawable.ic_action_search)?.mutate()
                    ?.apply { setTint(currentTextColor) }, null, null, null)
            }, LinearLayout.LayoutParams(-1, dp(40)).apply { setMargins(dp(10), dp(3), dp(10), dp(3)) })
        }
        val tabs = LinearLayout(context)
        body.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(tabs)
        })
        for (group in listOf("Tenor", "All", "Recent", "Saved", "Mine", "Joy", "Reply", "Love", "Mood")) {
            tabs.addView(label(if (group == "All") "Offline" else group, category == group && query.isEmpty()) { show(group) })
        }
        if (!GifLibrary.accepts(editor)) body.addView(label("This field doesn’t accept GIFs. Tap a GIF to copy it."))
        if (remote) {
            if (!ime.feedback.tenorGifs) {
                body.addView(label("Tenor receives your GIF searches and image requests. You can turn this off in Labs."))
                body.addView(label("Enable Tenor GIFs", true) {
                    ime.feedback.tenorGifs = true
                    show("Tenor")
                })
                return
            }
            body.addView(label("Powered by Tenor"))
            if (results == null) {
                fetchResults()
                return
            }
        }
        val sources = results.orEmpty().associateBy { it.id }
        val items = when (category) {
            "Tenor" -> sources.values.map { Reaction(it.id, it.title, "Tenor") }
            "All" -> catalog.filter { it.matches(query) }
            "Saved", "Recent" -> GifLibrary.list(app, category).mapNotNull { id -> catalog.find { it.id == id } }
            else -> catalog.filter { it.category == category }
        }
        if (items.isEmpty()) {
            body.addView(label(when (category) {
                "Saved" -> "Hold a GIF to save it."
                "Recent" -> "GIFs you send will appear here."
                "Mine" -> "Import GIFs in Labs › Keyboard."
                else -> "No matching GIFs"
            }))
        } else {
            body.addView(GifGrid(items, sources, GifLibrary.list(app, "Saved").toSet()))
            body.addView(label("Hold to save"))
        }
    }

    // Reserve each row's height up front so scrolling never replaces results or shifts
    // the viewport. Keep only nearby tiles and their decoded previews in memory.
    private inner class GifGrid(
        private val items: List<Reaction>,
        private val sources: Map<String, TenorGif>,
        private val saved: Set<String>,
    ) : LinearLayout(body.context) {
        private val request = generation
        private val rowHeight = dp(88)
        private val bounds = Rect()
        private val scroll = ViewTreeObserver.OnScrollChangedListener { updateRows() }
        private val layout = ViewTreeObserver.OnGlobalLayoutListener { updateRows() }
        private var retained = IntRange.EMPTY

        init {
            orientation = VERTICAL
            repeat((items.size + columns - 1) / columns) {
                addView(LinearLayout(context), -1, rowHeight)
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            viewTreeObserver.addOnScrollChangedListener(scroll)
            viewTreeObserver.addOnGlobalLayoutListener(layout)
        }

        override fun onDetachedFromWindow() {
            viewTreeObserver.removeOnScrollChangedListener(scroll)
            viewTreeObserver.removeOnGlobalLayoutListener(layout)
            // A detached preview request is cancelled. Rebind on a later attach.
            for (index in retained) (getChildAt(index) as LinearLayout).removeAllViews()
            retained = IntRange.EMPTY
            super.onDetachedFromWindow()
        }

        private fun updateRows() {
            if (!isShown || !getLocalVisibleRect(bounds)) return
            val first = (bounds.top / rowHeight - 2).coerceAtLeast(0)
            val last = ((bounds.bottom - 1) / rowHeight + 2).coerceAtMost(childCount - 1)
            if (first == retained.first && last == retained.last) return
            val next = first..last
            for (index in retained) {
                if (index !in next) (getChildAt(index) as LinearLayout).removeAllViews()
            }
            for (index in next) {
                if (index !in retained) bindRow(getChildAt(index) as LinearLayout, index * columns)
            }
            retained = next
        }

        private fun bindRow(row: LinearLayout, start: Int) {
            repeat(columns) { index ->
                val view = MediaTile(context).apply {
                    setPadding(dp(3), dp(3), dp(3), dp(3))
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }
                row.addView(view, LayoutParams(0, rowHeight, 1f))
                val item = items.getOrNull(start + index) ?: return@repeat
                val source = sources[item.id]
                view.contentDescription = item.title + if (item.id in saved) ", saved" else ""
                view.isFocusable = true
                KeyboardWork.animations++
                view.loadWhenVisible {
                    if (current(request) && (source == null || online(request))) {
                        KeyboardWork.animationRequests++
                        load(item, view, source)
                    }
                }
            }
        }
    }

    private fun fetchResults() {
        val request = generation
        val term = query
        val status = label("Loading GIFs…")
        body.addView(status)
        network.execute {
            val found = runCatching { Tenor.search(term) { request == generation } }.getOrNull()
            body.post {
                if (!online(request)) return@post
                if (found == null) {
                    status.text = "Couldn’t load Tenor. Offline GIFs are still available."
                    body.addView(label("Retry", true) { render() })
                } else {
                    results = found
                    render()
                }
            }
        }
    }

    private fun load(item: Reaction, view: MediaTile, remote: TenorGif?) {
        val request = generation
        fun active() = request == generation && view.attached
        val cached = remote == null || catalog.any { it.id == item.id }
        val worker = if (cached) GifLibrary.io else network
        view.setImageResource(android.R.drawable.ic_menu_gallery)
        worker.execute {
            if (!active()) return@execute
            var file: File? = null
            var bytes: ByteArray? = null
            val animation = runCatching {
                if (remote == null || cached) {
                    GifLibrary.preview(GifLibrary.file(app, item.id).also { file = it })
                } else {
                    val preview = Tenor.download(remote.preview, true, ::active)
                    if (remote.full == remote.preview) bytes = preview
                    GifLibrary.preview(preview)
                }
            }.getOrNull()
            if (!active()) return@execute
            body.post {
                if (!active() || !current(request) || remote != null && !online(request)) return@post
                if (animation == null) {
                    view.contentDescription = "Retry loading " + item.title
                    view.setImageResource(android.R.drawable.ic_popup_sync)
                    view.setOnClickListener {
                        if (current(request) && (remote == null || online(request))) {
                            view.contentDescription = item.title
                            view.setOnClickListener(null)
                            load(item, view, remote)
                        }
                    }
                    return@post
                }
                view.showPreview(animation)
                fun select(save: Boolean) {
                    if (busy || !current(request) || remote != null && !online(request)) return
                    val local = file
                    if (local != null) commit(item, local, save)
                    else if (remote != null) download(item, remote, bytes, save, view)
                }
                view.setOnLongClickListener { select(true); true }
                view.setOnClickListener { select(false) }
            }
        }
    }

    private fun download(item: Reaction, remote: TenorGif, preview: ByteArray?, save: Boolean, view: ImageView) {
        val request = generation
        busy = true
        view.alpha = 0.45f
        network.execute {
            val bytes = runCatching { preview ?: Tenor.download(remote.full, false) { request == generation } }.getOrNull()
            GifLibrary.io.execute {
                val file = if (bytes != null && request == generation)
                    runCatching { GifLibrary.store(app, item.id, bytes) }.getOrNull() else null
                body.post {
                    if (!current(request)) return@post
                    busy = false
                    view.alpha = 1f
                    if (!online(request)) return@post
                    if (file != null) commit(item, file, save)
                    else Toast.makeText(context, "Couldn’t load GIF. Try again.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun commit(item: Reaction, file: File, save: Boolean) {
        if (save) {
            GifLibrary.mark(app, item.id, true, item.title)
            val saved = item.id in GifLibrary.list(app, "Saved")
            val retained = (GifLibrary.list(app, "Saved") + GifLibrary.list(app, "Recent")).toSet()
            catalog = catalog.filter { it.category != "Tenor" || it.id in retained }
            if (saved && catalog.none { it.id == item.id }) catalog = catalog + item
            Toast.makeText(context, if (saved) "GIF saved" else "GIF unsaved", Toast.LENGTH_SHORT).show()
            render(keepScroll = true)
        } else if (!GifLibrary.accepts(editor)) {
            if (GifLibrary.copy(app, file)) {
                GifLibrary.mark(app, item.id, false, item.title)
                Toast.makeText(context, "GIF copied", Toast.LENGTH_SHORT).show()
                close()
            } else Toast.makeText(context, "Couldn’t copy GIF.", Toast.LENGTH_SHORT).show()
        } else if (GifLibrary.send(app, file, editor, ime.currentInputConnection)) {
            GifLibrary.mark(app, item.id, false, item.title)
            ime.engine.pasted()
            close()
        } else Toast.makeText(context, "This app couldn’t insert the GIF.", Toast.LENGTH_SHORT).show()
    }
}
