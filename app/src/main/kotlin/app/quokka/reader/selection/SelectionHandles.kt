package app.quokka.reader.selection

import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import kotlin.math.roundToInt

/**
 * A selection handle as drawn, in the window's pixels: [start] tells the selection's start from its
 * end, and [color] is its tint. The action bar draws the same handle over itself, so a handle that
 * reaches into the bar stays whole and in front of it.
 */
data class HandleSpot(val start: Boolean, val left: Int, val top: Int, val right: Int, val bottom: Int, val color: Int)

/** The phone's own text selection handles, hanging under each end of a selection as in every text field. */
internal class SelectionHandles(context: Context) {
    private val drawables: Array<Drawable> = context.obtainStyledAttributes(
        intArrayOf(android.R.attr.textSelectHandleLeft, android.R.attr.textSelectHandleRight),
    ).use { attributes -> Array(2) { checkNotNull(attributes.getDrawable(it)).mutate() } }

    /** How far the end's handle hangs below its caret. */
    val height: Int get() = drawables[1].intrinsicHeight

    /** The handle hanging from a caret at [x] whose line ends at [bottom], in the same pixels as the caret. */
    fun spot(x: Float, bottom: Int, start: Boolean, color: Int): HandleSpot {
        val drawable = drawable(start)
        // The system's handles point up from three quarters across (start) or one quarter (end).
        val left = (x - drawable.intrinsicWidth * (if (start) 3 / 4f else 1 / 4f)).roundToInt()
        return HandleSpot(start, left, bottom, left + drawable.intrinsicWidth, bottom + drawable.intrinsicHeight, color)
    }

    /** Draws [spot] on [canvas], whose pixels are the spot's moved by [dx], [dy]. */
    fun draw(canvas: Canvas, spot: HandleSpot, dx: Int = 0, dy: Int = 0) {
        val drawable = drawable(spot.start)
        drawable.setTint(spot.color)
        drawable.setBounds(spot.left + dx, spot.top + dy, spot.right + dx, spot.bottom + dy)
        drawable.draw(canvas)
    }

    private fun drawable(start: Boolean) = drawables[if (start) 0 else 1]
}
