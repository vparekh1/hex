package ly.anoma.hex.keyboard

import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.AnimatedImageDrawable
import android.view.ViewTreeObserver
import android.widget.ImageView

/** The clipboard and GIF panels are ScrollViews. Only request a thumbnail when its
 * tile actually enters the viewport, and pause an animation while it is clipped out. */
internal class MediaTile(context: Context) : ImageView(context) {
    private val bounds = Rect()
    private val scroll = ViewTreeObserver.OnScrollChangedListener { refresh() }
    private val layout = ViewTreeObserver.OnGlobalLayoutListener { refresh() }
    private var pending: (() -> Unit)? = null
    private var visible = false

    // Preview workers must be able to abandon a scrolled-away tile without calling View APIs.
    @Volatile var attached = false
        private set

    fun loadWhenVisible(load: () -> Unit) {
        pending = load
        if (isAttachedToWindow) refresh()
    }

    fun showPreview(animation: AnimatedImageDrawable) {
        setImageDrawable(animation)
        if (visible) animation.start()
    }

    private fun refresh() {
        val now = isShown && getLocalVisibleRect(bounds)
        if (now != visible) {
            visible = now
            (drawable as? AnimatedImageDrawable)?.let {
                if (now) it.start() else {
                    if (it.isRunning) KeyboardWork.pauses++
                    it.stop()
                }
            }
        }
        if (now) {
            val load = pending
            pending = null
            load?.invoke()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        viewTreeObserver.addOnScrollChangedListener(scroll)
        viewTreeObserver.addOnGlobalLayoutListener(layout)
    }

    override fun onDetachedFromWindow() {
        attached = false
        viewTreeObserver.removeOnScrollChangedListener(scroll)
        viewTreeObserver.removeOnGlobalLayoutListener(layout)
        visible = false
        (drawable as? AnimatedImageDrawable)?.stop()
        super.onDetachedFromWindow()
    }
}
