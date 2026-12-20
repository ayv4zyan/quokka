package app.quokka.reader

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.animation.AnimationUtils
import app.quokka.reader.layout.BlockFactory
import app.quokka.reader.layout.BlockLayout
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The re-entry mark: a short accent rule in the margin beside the line where reading stopped,
 * shown when the reader comes back to the book. It holds while they read on, then fades: after
 * [HOLD_MS], or as soon as they have scrolled a screen away from it.
 */
class ReentryMark(private val view: View) {
    /** The marked line's stream index, or -1 when nothing is marked. */
    var index = -1
        private set

    /** A character on the marked line. */
    var offset = 0
        private set

    /** Pixels scrolled since the mark appeared. */
    private var travel = 0

    /** When the mark began to fade, or 0 while it holds. */
    private var fadingSince = 0L
    private val fade = Runnable { fade() }
    private val expire = Runnable { clear() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bounds = RectF()

    fun mark(index: Int, offset: Int) {
        this.index = index
        this.offset = offset
        travel = 0
        fadingSince = 0L
        view.removeCallbacks(fade)
        view.removeCallbacks(expire)
        view.postDelayed(fade, HOLD_MS)
        view.invalidate()
    }

    fun clear() {
        view.removeCallbacks(fade)
        view.removeCallbacks(expire)
        index = -1
    }

    /** The reader scrolled the book by [moved] pixels, on a screen [screen] pixels tall. */
    fun scrolled(moved: Int, screen: Int) {
        if (index < 0) return
        travel += moved
        if (abs(travel) >= screen) fade()
    }

    private fun fade() {
        if (index < 0 || fadingSince != 0L) return
        view.removeCallbacks(fade)
        fadingSince = AnimationUtils.currentAnimationTimeMillis()
        view.postDelayed(expire, FADE_MS)
        view.invalidate()
    }

    /** Draws the mark beside its line in [block], whose top is [top] on screen, on the side where lines start. */
    fun draw(canvas: Canvas, block: BlockLayout, top: Int, factory: BlockFactory, rtl: Boolean) {
        if (block.lineCount == 0) return
        val alpha = if (fadingSince == 0L) 1f else 1f - (AnimationUtils.currentAnimationTimeMillis() - fadingSince) / FADE_MS.toFloat()
        if (alpha <= 0f) {
            clear()
            return
        }
        if (fadingSince != 0L) view.postInvalidateOnAnimation()
        val typography = factory.typography
        val line = block.lineOf(offset)
        val center = top + (block.lineTop(line) + block.lineBottom(line)) / 2f
        val halfHeight = typography.textSize * 0.45f
        val halfWidth = 1.5f * typography.density
        val x = if (rtl) factory.left + factory.measure + typography.margin / 2f else factory.left - typography.margin / 2f
        bounds.set(x - halfWidth, center - halfHeight, x + halfWidth, center + halfHeight)
        paint.color = typography.colors.accent
        paint.alpha = (alpha * 255).roundToInt()
        canvas.drawRoundRect(bounds, halfWidth, halfWidth, paint)
    }

    companion object {
        const val HOLD_MS = 8_000L
        private const val FADE_MS = 600L
    }
}
