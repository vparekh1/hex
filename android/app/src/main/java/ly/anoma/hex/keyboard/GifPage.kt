package ly.anoma.hex.keyboard

import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import ly.anoma.hex.R
import kotlin.math.roundToInt

/** Inside the existing IME menu. Search keys never enter the host editor. */
internal class GifPage(private val ime: HexKeyboard, private val body: LinearLayout, private val close: () -> Unit) {
    private val app = ime.applicationContext
    private val context = body.context
    private fun dp(n: Int) = (context.resources.displayMetrics.density * n).roundToInt()
    private var category = "All"
    private var offset = 0
    private var query = ""
    private var search = false
    private var catalog = emptyList<Reaction>()
    private val playing = mutableListOf<AnimatedImageDrawable>()
    @Volatile private var generation = 0

    fun open() {
        release()
        val request = generation
        val editor = ime.currentInputEditorInfo
        if (!GifLibrary.accepts(editor)) {
            body.addView(label("This app doesn’t accept GIFs here."))
            return
        }
        body.addView(label("Loading GIFs…"))
        GifLibrary.io.execute {
            val items = runCatching { GifLibrary.all(app) }.getOrDefault(emptyList())
            body.post {
                if (request == generation && ime.currentInputEditorInfo === editor && allowed()) {
                    catalog = items
                    render()
                }
            }
        }
    }

    private fun allowed() = ime.imageField && ime.feedback.gifKeyboard
    private fun stop() {
        generation++
        playing.forEach { it.stop() }
        playing.clear()
        body.removeAllViews()
    }

    fun release() {
        stop()
        category = "All"
        offset = 0
        query = ""
        search = false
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
                setOnClickListener { click() }
            }
        }

    private fun render() {
        stop()
        if (!allowed()) return
        (body.parent as? android.widget.ScrollView)?.scrollTo(0, 0)
        val saved = GifLibrary.list(app, "Saved")
        val tabs = LinearLayout(context)
        body.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(tabs)
        })
        tabs.addView(label(if (search) "Done" else "Search", search) {
            search = !search
            category = "All"
            offset = 0
            render()
        })
        if (search || query.isNotEmpty()) {
            tabs.addView(label(query.ifEmpty { "Find a GIF" }, true) { query = ""; offset = 0; render() })
            tabs.addView(label("⌫") { query = query.dropLast(1); offset = 0; render() })
        }
        if (search) {
            for (letters in listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")) {
                val row = LinearLayout(context)
                for (key in letters) row.addView(label(key.toString()) {
                    query = (query + key).take(24)
                    offset = 0
                    render()
                }.apply { setPadding(0, 0, 0, 0) }, LinearLayout.LayoutParams(0, dp(36), 1f))
                body.addView(row)
            }
        } else for (group in listOf("All", "Recent", "Saved", "Mine", "Joy", "Reply", "Love", "Mood")) {
            tabs.addView(label(group, category == group && query.isEmpty()) {
                category = group
                query = ""
                offset = 0
                render()
            })
        }
        val items = when (category) {
            "All" -> catalog
            "Saved", "Recent" -> GifLibrary.list(app, category).mapNotNull { id -> catalog.find { it.id == id } }
            else -> catalog.filter { it.category == category }
        }.filter { it.matches(query) }
        if (offset >= items.size) offset = 0
        if (items.isEmpty()) body.addView(label(when (category) {
            "Saved" -> "Hold a GIF to save it."
            "Recent" -> "GIFs you send will appear here."
            "Mine" -> "Import GIFs in Labs › Keyboard."
            else -> "No matching GIFs"
        }))
        for (batch in items.drop(offset).take(9).chunked(3)) {
            val row = LinearLayout(context)
            body.addView(row)
            for (index in 0..2) {
                val view = ImageView(context).apply {
                    setPadding(dp(3), dp(3), dp(3), dp(3))
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }
                row.addView(view, LinearLayout.LayoutParams(0, dp(88), 1f))
                val item = batch.getOrNull(index) ?: continue
                view.contentDescription = item.title + if (item.id in saved) ", saved" else ""
                view.isFocusable = true
                load(item, view)
            }
        }
        val footer = LinearLayout(context).apply { gravity = Gravity.CENTER }
        if (offset > 0) footer.addView(label("‹ Earlier") { offset -= 9; render() })
        footer.addView(label("Hold to save"))
        if (items.size > offset + 9) footer.addView(label("More ›", true) { offset += 9; render() })
        body.addView(footer)
    }

    private fun load(item: Reaction, view: ImageView) {
        val request = generation
        val editor = ime.currentInputEditorInfo
        GifLibrary.io.execute {
            if (request != generation) return@execute
            val (file, animation) = runCatching {
                val file = GifLibrary.file(app, item.id)
                file to GifLibrary.preview(file)
            }.getOrNull() ?: return@execute
            body.post {
                if (request != generation || !allowed() || ime.currentInputEditorInfo !== editor) return@post
                playing.add(animation)
                view.setImageDrawable(animation)
                animation.start()
                view.setOnLongClickListener {
                    if (allowed()) {
                        GifLibrary.mark(app, item.id, true)
                        val saved = item.id in GifLibrary.list(app, "Saved")
                        Toast.makeText(context, if (saved) "GIF saved" else "GIF unsaved", Toast.LENGTH_SHORT).show()
                        render()
                    }
                    true
                }
                view.setOnClickListener {
                    if (request != generation || !allowed() || ime.currentInputEditorInfo !== editor) return@setOnClickListener
                    if (GifLibrary.send(app, file, editor, ime.currentInputConnection)) {
                        GifLibrary.mark(app, item.id, false)
                        ime.engine.pasted()
                        close()
                    } else Toast.makeText(context, "This app couldn’t insert the GIF.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
