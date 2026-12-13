package app.quokka.reader.search

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import android.view.animation.AnimationUtils
import android.view.animation.PathInterpolator
import androidx.core.graphics.withSave
import app.quokka.R
import app.quokka.engine.search.Place
import app.quokka.engine.search.SearchResults
import app.quokka.reader.layout.BlockLayout
import app.quokka.reader.layout.Typography
import app.quokka.reader.selection.TextRange
import app.quokka.reader.selection.outline
import kotlin.math.roundToInt

/** A search's matches in the reading stream, by stream index, in plain arrays: a common word has tens of thousands. */
class StreamMatches(results: SearchResults) {
    private val indexes: IntArray
    private val starts: IntArray
    private val ends: IntArray

    init {
        val inStream = results.matches.filter { it.place is Place.Text }
        indexes = IntArray(inStream.size) { (inStream[it].place as Place.Text).index }
        starts = IntArray(inStream.size) { inStream[it].start }
        ends = IntArray(inStream.size) { inStream[it].end }
    }

    val size get() = indexes.size

    fun index(i: Int) = indexes[i]

    fun start(i: Int) = starts[i]

    fun end(i: Int) = ends[i]

    /** The first match in stream block [index] or after it; [size] when there is none. */
    fun first(index: Int): Int {
        var low = 0
        var high = indexes.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (indexes[mid] < index) low = mid + 1 else high = mid
        }
        return low
    }
}

/**
 * Search marks on a passage's text, drawn behind the glyphs in the page's accent color: every
 * match on screen, softly, while the search sheet is up; and the match the reader went to, more
 * strongly, for a moment that then fades.
 *
 * While the search sheet is up the page dims as it does under every other sheet, all but the
 * matches, which stay as bright as the sheet: the dimming says the sheet is in charge, and the
 * matches left out of it say why the page still shows.
 */
class FoundMarks(private val view: View) {
    /** The matches to mark softly, or null when the search sheet is down. */
    var matches: StreamMatches? = null
        set(value) {
            field = value
            view.invalidate()
        }

    /** The match the reader went to, while its mark shows. */
    var landed: TextRange? = null
        private set

    /** When the landed mark began to fade, or 0 while it holds. */
    private var fadingSince = 0L
    private val fade = Runnable {
        fadingSince = AnimationUtils.currentAnimationTimeMillis()
        view.invalidate()
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outline = Path()
    private val scratch = Path()

    /** How far the page is dimmed under the search sheet, from 0 to 1. */
    private var dim = 0f
    private var dimming: ValueAnimator? = null

    /** This frame's matches on screen, which the dimming leaves out. */
    private val lit = Path()
    private val dimPaint = Paint().apply { color = view.context.getColor(R.color.theme_scrim) }

    /** Dims the page, all but its matches, while the search sheet is [shown]; follows the sheet in and out. */
    fun dimUnder(shown: Boolean) {
        val target = if (shown) 1f else 0f
        if (dimming == null && dim == target) return
        dimming?.cancel()
        dimming = ValueAnimator.ofFloat(dim, target).apply {
            duration = DIM_MS
            interpolator = DIM_INTERPOLATOR
            addUpdateListener {
                dim = it.animatedValue as Float
                view.invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (dimming === animation) dimming = null
                }
            })
            start()
        }
    }

    /** Call before a frame's blocks draw. */
    fun beginFrame() {
        if (dim > 0f || !lit.isEmpty) lit.reset()
    }

    /** Dims the page drawn on [canvas], [width] by [height], all but the matches this frame drew. */
    fun drawDim(canvas: Canvas, width: Int, height: Int) {
        if (dim <= 0f) return
        dimPaint.alpha = (SCRIM_ALPHA * dim * 255).roundToInt()
        if (lit.isEmpty) {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
            return
        }
        canvas.withSave {
            clipOutPath(lit)
            drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
        }
    }

    /** Marks [range], the match the reader went to; the mark holds for [HOLD_MS], then fades. */
    fun land(range: TextRange) {
        landed = range
        fadingSince = 0L
        view.removeCallbacks(fade)
        view.postDelayed(fade, HOLD_MS)
        view.invalidate()
    }

    fun clear() {
        view.removeCallbacks(fade)
        dimming?.cancel()
        dimming = null
        dim = 0f
        lit.reset()
        landed = null
        matches = null
    }

    /** Paints the marks in block [index], drawn at [top], behind its glyphs, in the page's [colors]. */
    fun paintBehind(canvas: Canvas, index: Int, block: BlockLayout, top: Float, colors: Typography.Colors) {
        if (matches == null && landed == null) return
        val pieces = block.pieces
        if (pieces.isEmpty()) return
        matches?.let { matches ->
            outline.reset()
            var i = matches.first(index)
            while (i < matches.size && matches.index(i) == index) {
                pieces.outline(top, matches.start(i), matches.end(i), outline, scratch)
                i++
            }
            if (!outline.isEmpty) {
                paint.color = colors.match
                canvas.drawPath(outline, paint)
                if (dim > 0f) lit.addPath(outline)
            }
        }
        val landed = landed?.takeIf { it.covers(index) } ?: return
        val strength = strength()
        if (strength <= 0f) {
            this.landed = null
            return
        }
        if (fadingSince != 0L) view.postInvalidateOnAnimation()
        outline.reset()
        pieces.outline(top, landed.startIn(index), landed.endIn(index, pieces.last().end), outline, scratch)
        paint.color = colors.landedMatch
        paint.alpha = (paint.alpha * strength).roundToInt()
        canvas.drawPath(outline, paint)
    }

    /** How strongly the landed mark shows: 1 while it holds, falling to 0 as it fades. */
    private fun strength(): Float {
        if (fadingSince == 0L) return 1f
        val t = (AnimationUtils.currentAnimationTimeMillis() - fadingSince) / FADE_MS.toFloat()
        return 1f - t.coerceIn(0f, 1f)
    }

    companion object {
        /** How long the mark on the match the reader went to holds before it fades. */
        const val HOLD_MS = 1_500L
        private const val FADE_MS = 900L

        /** As dark as Material's scrim under a modal sheet, the other sheets' scrim, and as quick as a sheet comes. */
        private const val SCRIM_ALPHA = 0.32f
        private const val DIM_MS = 300L
        private val DIM_INTERPOLATOR = PathInterpolator(0.2f, 0f, 0f, 1f)
    }
}
