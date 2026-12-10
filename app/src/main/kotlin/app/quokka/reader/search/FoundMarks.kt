package app.quokka.reader.search

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import android.view.animation.AnimationUtils
import app.quokka.engine.search.Place
import app.quokka.engine.search.SearchResults
import app.quokka.reader.layout.BlockLayout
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
        landed = null
        matches = null
    }

    /** Paints the marks in block [index], drawn at [top], behind its glyphs, in [accent]. */
    fun paintBehind(canvas: Canvas, index: Int, block: BlockLayout, top: Float, accent: Int) {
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
                paint.color = withAlpha(accent, SOFT_ALPHA)
                canvas.drawPath(outline, paint)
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
        paint.color = withAlpha(accent, (LANDED_ALPHA * strength).roundToInt())
        canvas.drawPath(outline, paint)
    }

    /** How strongly the landed mark shows: 1 while it holds, falling to 0 as it fades. */
    private fun strength(): Float {
        if (fadingSince == 0L) return 1f
        val t = (AnimationUtils.currentAnimationTimeMillis() - fadingSince) / FADE_MS.toFloat()
        return 1f - t.coerceIn(0f, 1f)
    }

    private fun withAlpha(color: Int, alpha: Int) = color and 0x00FFFFFF or (alpha shl 24)

    companion object {
        /** How long the mark on the match the reader went to holds before it fades. */
        const val HOLD_MS = 1_500L
        private const val FADE_MS = 900L

        /** Soft enough to read through without drawing the eye from the line being read. */
        private const val SOFT_ALPHA = 0x30

        /** Clearly the place the reader went to, yet lighter than the text. */
        private const val LANDED_ALPHA = 0x70
    }
}
