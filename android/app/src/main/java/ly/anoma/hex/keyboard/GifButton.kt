package ly.anoma.hex.keyboard

import android.content.Context
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.Gravity
import android.widget.TextView
import ly.anoma.hex.R
import ly.anoma.hex.useInter

/** Fits the existing GIF key, leaving all three prediction slots alone. */
internal class GifButton(context: Context, private val open: (GifReaction?) -> Unit) : TextView(context) {
    private var reaction: GifReaction? = null

    init {
        text = "GIF"
        useInter(700)
        gravity = Gravity.CENTER
        includeFontPadding = false
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
        contentDescription = context.getString(R.string.keyboard_gifs)
        isFocusable = true
        visibility = GONE
        setOnClickListener { open(reaction) }
        setOnLongClickListener { open(null); true }
        isLongClickable = false
    }

    fun suggest(next: GifReaction?) {
        if (next == reaction) return
        cancelLongPress()
        reaction = next
        isLongClickable = next != null
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, if (next == null) 13f else 10f)
        text = if (next == null) "GIF" else SpannableString("${next.emoji}\nGIF").apply {
            setSpan(RelativeSizeSpan(1.7f), 0, next.emoji.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        contentDescription = if (next == null) context.getString(R.string.keyboard_gifs)
            else "Search GIFs for ${next.search}. Hold for all GIFs."
    }
}
