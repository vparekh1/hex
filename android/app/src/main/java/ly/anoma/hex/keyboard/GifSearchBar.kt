package ly.anoma.hex.keyboard

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import ly.anoma.hex.R
import ly.anoma.hex.useInter
import kotlin.math.roundToInt

internal class GifSearchSession(val remote: Boolean, val original: String) {
    // DictationField allocates positive IDs for app editors. A search recording
    // has a distinct destination even when two searches run in the same chat.
    private companion object { val tickets = java.util.concurrent.atomic.AtomicInteger() }
    val ticket = tickets.decrementAndGet()
    val info = EditorInfo().apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        initialSelStart = original.length
        initialSelEnd = original.length
    }
    fun result(submit: Boolean, text: CharSequence) = if (submit) text.toString().trim() else original
}

/** A local editor inside the IME. Even a stale connection can only edit this
 * query. The app's InputConnection never participates in search. */
internal class GifSearchBar(context: Context, val session: GifSearchSession,
                            private val finish: (Boolean) -> Unit) : LinearLayout(context) {
    private fun dp(n: Int) = (resources.displayMetrics.density * n).roundToInt()
    private val ink = context.getColor(R.color.ink)
    private val box = object : EditText(context) {
        var changed: (() -> Unit)? = null
        override fun onSelectionChanged(start: Int, end: Int) {
            super.onSelectionChanged(start, end)
            changed?.invoke()
        }
    }
    private val local = object : BaseInputConnection(box, true) {
        override fun getEditable(): Editable = box.text
        override fun performEditorAction(actionCode: Int): Boolean {
            if (actionCode != EditorInfo.IME_ACTION_SEARCH) return false
            post { if (isAttachedToWindow) finish(true) }
            return true
        }
        override fun sendKeyEvent(event: KeyEvent) = box.dispatchKeyEvent(event)
    }

    val target = InputConnectionTarget({ local }, { local.performEditorAction(EditorInfo.IME_ACTION_SEARCH) }) { key ->
        local.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
        local.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
    }
    fun result(submit: Boolean) = session.result(submit, box.text)
    fun copyText() = ClipboardKeys.copied(local.getSelectedText(0)) { box.text }
    fun paste(text: CharSequence) = local.commitText(text.toString(), 1)
    fun hardware(event: KeyEvent) = box.dispatchKeyEvent(event)

    private fun button(icon: Int, label: String, action: () -> Unit) = ImageButton(context).apply {
        setImageResource(icon)
        setColorFilter(ink)
        contentDescription = label
        background = null
        setOnClickListener { action() }
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        isSaveEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        val label = if (session.remote) "Search Tenor GIFs" else "Search offline GIFs"
        addView(button(R.drawable.ic_back, "Back to GIFs") { finish(false) }, LayoutParams(dp(44), -1))
        val pill = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(context.getColor(R.color.key))
                cornerRadius = dp(20).toFloat()
            }
        }
        box.apply {
            isSingleLine = true
            showSoftInputOnFocus = false
            isSaveEnabled = false
            inputType = session.info.inputType
            imeOptions = session.info.imeOptions
            filters = arrayOf(InputFilter.LengthFilter(Tenor.MAX_QUERY))
            background = null
            setPadding(dp(15), 0, 0, 0)
            useInter(450)
            textSize = 16f
            setTextColor(ink)
            setHintTextColor(context.getColor(R.color.quiet))
            hint = label
            setText(session.original)
            setSelection(length())
            setOnEditorActionListener { _, _, _ -> finish(true); true }
        }
        pill.addView(box, LayoutParams(0, -1, 1f))
        pill.addView(button(R.drawable.ic_cancel, "Clear search") { box.text.clear() }, LayoutParams(dp(40), -1))
        addView(pill, LayoutParams(0, dp(40), 1f))
        addView(button(R.drawable.ic_action_search, label) { finish(true) }, LayoutParams(dp(48), -1))
    }

    fun connect(engine: KeyboardEngine) {
        box.requestFocus()
        val update = Runnable {
            val start = box.selectionStart
            val end = box.selectionEnd
            if (box.changed != null && start >= 0 && end >= 0)
                engine.updateSelection(engine.selectionStart, engine.selectionEnd, start, end)
        }
        box.changed = { removeCallbacks(update); post(update) }
    }

    fun disconnect() {
        box.changed = null
        local.closeConnection()
        box.text.clear()
    }
}
