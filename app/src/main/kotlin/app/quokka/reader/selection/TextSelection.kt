package app.quokka.reader.selection

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.widget.Magnifier
import androidx.core.graphics.withSave
import app.quokka.engine.position.Passage
import app.quokka.reader.layout.BlockLayout
import app.quokka.reader.layout.Typography
import app.quokka.reader.viewport.Viewport
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/** What the selection sheet follows. */
sealed interface SelectionState {
    /** Nothing is selected. */
    data object None : SelectionState

    /** A finger is moving an end of the selection; the sheet waits until it lifts. */
    data object Adjusting : SelectionState

    /** A selection at rest. [highlight] is the highlight that holds all of it, if one does. */
    data class Settled(val range: TextRange, val text: String, val words: Int, val language: String?, val highlight: String?) : SelectionState
}

/**
 * Where a settled selection is in the window, so its actions can float beside it: [bottom] is the
 * bottom of the handle the finger let go of, the end it moved last, and [top] the top of that
 * handle's line, each null while out of sight. [x] is where the actions center: on a one-line
 * selection, its middle; on a longer one, where the finger let go.
 */
data class SelectionAnchor(val top: Int?, val bottom: Int?, val x: Int)

/** A highlight, placed in the reading stream. */
data class Mark(val id: String, val range: TextRange)

/** What the selection needs from the reading surface. Pixels are on screen. */
internal interface SelectionSurface {
    /** The text being selected in. */
    val passage: Passage

    val colors: Typography.Colors

    /** Rows of the screen the system bars cover, at the top and at the bottom. */
    val insetTop: Int
    val insetBottom: Int

    /** The block under row [y] of the screen, and the row inside it. */
    fun hit(y: Int): Viewport.Hit

    fun layout(index: Int): BlockLayout

    /** Pixels from the top of the screen to the top of block [index]. Only cheap for blocks near the screen. */
    fun topOf(index: Int): Int

    /** Scrolls the text by [dy] pixels toward the end and returns how far it moved. */
    fun scroll(dy: Int): Int

    /**
     * Whether scrolling moves this whole view under a finger held still, as a passage in a
     * scrolling sheet does, rather than the text inside the view.
     */
    val scrollMovesView: Boolean get() = false

    /** Whether the surface is being zoomed by a pinch; handles and actions wait until it finishes. */
    val pinching: Boolean get() = false
}

/**
 * Text selection on the reading surface: a long-press selects a word, the handles at its ends
 * drag it across lines and blocks with the magnifier showing what is under the finger, and a tap
 * clears it. Highlights are drawn here too, softly behind the glyphs, and a tap on one selects it.
 *
 * [onAnchor] follows where the settled selection is in the window, or null while none is in sight
 * at rest; [onChange] follows the selection itself.
 */
internal class TextSelection(
    private val view: View,
    private val surface: SelectionSurface,
    private val onAnchor: (SelectionAnchor?) -> Unit,
    private val onChange: (SelectionState) -> Unit,
) {
    var range: TextRange? = null
        private set

    /** Highlights in stream order. */
    var marks: List<Mark> = emptyList()
        set(value) {
            field = value
            view.invalidate()
        }

    /** True while a finger is moving an end of the selection; it then owns the touch stream. */
    val dragging get() = drag != null

    /** A finger moving one end of the selection while [anchor] stays selected; it touches the text [dx], [dy] from the caret it moves. */
    private class Drag(val anchor: TextRange, val dx: Float, val dy: Float, var x: Float, var y: Float)

    private var drag: Drag? = null

    /**
     * Whether the finger last moved the selection's start rather than its end. The actions float
     * just below the end it let go of, a short move for the thumb however long the selection is. A
     * selection no finger shaped, such as a highlight tapped, has them below its end.
     */
    private var movedStart = false

    /** The finger that went down last; after a long-press it moves the selection's end. */
    private var pointer = MotionEvent.INVALID_POINTER_ID

    private val words = HashMap<Int, Words>()
    private val magnifier = Magnifier.Builder(view).build()

    private val density = view.resources.displayMetrics.density
    private val handleTouch = 48 * density
    private val clearance = (8 * density).roundToInt()
    private val edgeZone = 56 * density
    private val edgeSpeed = 18 * density

    private val handles: Array<Drawable> = view.context.obtainStyledAttributes(
        intArrayOf(android.R.attr.textSelectHandleLeft, android.R.attr.textSelectHandleRight),
    ).use { attributes -> Array(2) { checkNotNull(attributes.getDrawable(it)).mutate() } }

    private val selectionPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val selectionOutline = Path()
    private val markOutline = Path()
    private val scratch = Path()

    /** The carets of the selection's ends as drawn in the last frame, on screen; null when off screen. */
    private var startCaret: Caret? = null
    private var endCaret: Caret? = null

    /** Pixels [keepAbove] scrolled since the last frame was drawn. */
    private var revealed = 0

    /** The anchor [onAnchor] last heard. */
    private var anchor: SelectionAnchor? = null
    private val location = IntArray(2)

    /** Before every frame of the window: the view itself may have moved, as a passage in a scrolling sheet does. */
    private val beforeFrame = ViewTreeObserver.OnPreDrawListener {
        place()
        true
    }
    private var observing = false

    private val autoScroll = Runnable { stepAutoScroll() }
    private var autoScrolling = false

    /** Forgets everything; a new book is open. */
    fun reset() {
        marks = emptyList()
        words.clear()
        if (range != null || drag != null) clear()
    }

    fun clear() {
        range = null
        endDrag()
        observe(false)
        place()
        view.invalidate()
        onChange(SelectionState.None)
    }

    /** Selects [range] at rest, and tells the sheet. */
    fun select(range: TextRange) {
        endDrag()
        this.range = range
        movedStart = false
        view.invalidate()
        settle()
    }

    // region Gestures

    /**
     * Lets a finger move an end of the selection: one that goes down on a handle, or one still
     * down after a long-press selected a word. Returns whether [event] was the selection's; the
     * selection then owns the finger until it lifts.
     */
    fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            pointer = event.getPointerId(0)
            if (!grab(event.x, event.y)) return false
            view.parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }
        if (drag == null) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(pointer)
                if (index >= 0) moveTo(event.getX(index), event.getY(index))
            }
            MotionEvent.ACTION_POINTER_UP -> if (event.getPointerId(event.actionIndex) == pointer) release()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> release()
        }
        return true
    }

    /** Selects the word under a long-press at ([x], [y]) and lets the finger extend it. Returns false when no word is there. */
    fun selectWordAt(x: Float, y: Float, slop: Int): Boolean {
        val hit = surface.hit(y.roundToInt())
        val piece = surface.layout(hit.index).pieces.nearest(x, hit.y)?.takeIf { it.holds(x, hit.y, slop) } ?: return false
        val offset = piece.offsetAt(x, hit.y)
        val line = piece.lineAround(offset)
        words.clear()
        val word = words(hit.index).at(offset, line.first, line.last) ?: return false
        val selected = TextRange(TextPoint(hit.index, word.start), TextPoint(hit.index, word.end))
        range = selected
        movedStart = false
        drag = Drag(selected, 0f, 0f, x, y)
        // The finger stays down, and moving it extends the selection.
        view.parent?.requestDisallowInterceptTouchEvent(true)
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        place()
        view.invalidate()
        onChange(SelectionState.Adjusting)
        return true
    }

    /** Starts dragging a handle when ([x], [y]) is on one. Returns whether it was. */
    private fun grab(x: Float, y: Float): Boolean {
        val range = range ?: return false
        val start = startCaret?.takeIf { handleBounds(it, start = true).contains(x, y) }
        val end = endCaret?.takeIf { handleBounds(it, start = false).contains(x, y) }
        val movesEnd = when {
            start != null && end != null -> abs(x - end.x) <= abs(x - start.x)
            end != null -> true
            start != null -> false
            else -> return false
        }
        val caret = if (movesEnd) end!! else start!!
        val fixed = if (movesEnd) range.start else range.end
        words.clear()
        movedStart = !movesEnd
        drag = Drag(TextRange(fixed, fixed), caret.x - x, (caret.top + caret.bottom) / 2f - y, x, y)
        place()
        onChange(SelectionState.Adjusting)
        return true
    }

    /** Follows the finger at ([x], [y]) while dragging. */
    private fun moveTo(x: Float, y: Float) {
        val drag = drag ?: return
        drag.x = x
        drag.y = y
        follow(drag)
        if (!autoScrolling && edgeSpeed(y) != 0) {
            autoScrolling = true
            view.postOnAnimation(autoScroll)
        }
    }

    /** The finger lifted: the selection settles and the sheet shows. */
    private fun release() {
        if (drag == null) return
        endDrag()
        if (range != null) settle()
    }

    /** Selects the highlight a tap at ([x], [y]) is on. Returns false when it isn't on one. */
    fun selectMarkAt(x: Float, y: Float, slop: Int): Boolean {
        val hit = surface.hit(y.roundToInt())
        val piece = surface.layout(hit.index).pieces.nearest(x, hit.y)?.takeIf { it.holds(x, hit.y, slop) } ?: return false
        val point = TextPoint(hit.index, piece.offsetAt(x, hit.y))
        val mark = marks.lastOrNull { point >= it.range.start && point <= it.range.end } ?: return false
        select(mark.range)
        return true
    }

    private fun follow(drag: Drag) {
        val point = pointAt(drag.x + drag.dx, drag.y + drag.dy)
        val anchor = drag.anchor
        val next = when {
            point > anchor.end -> TextRange(anchor.start, snapEnd(point))
            point < anchor.start -> TextRange(snapStart(point), anchor.end)
            else -> anchor
        }.let(surface.passage::tidy)
        if (!next.isEmpty && next != range) {
            range = next
            view.performHapticFeedback(HapticFeedbackConstants.TEXT_HANDLE_MOVE)
            view.invalidate()
        }
        val selected = range ?: return
        val movesEnd = point >= anchor.start
        movedStart = !movesEnd
        val moving = if (movesEnd) selected.end else selected.start
        val caret = surface.layout(moving.index).pieces.caret(moving.offset, end = movesEnd) ?: return
        val top = surface.topOf(moving.index)
        magnifier.show(caret.x, top + (caret.top + caret.bottom) / 2f)
    }

    /** The place between two characters nearest to ([x], [y]) on screen. Over a picture, the start of that block, which tidying moves to text. */
    private fun pointAt(x: Float, y: Float): TextPoint {
        val hit = surface.hit(y.roundToInt())
        val piece = surface.layout(hit.index).pieces.nearest(x, hit.y) ?: return TextPoint(hit.index, 0)
        return TextPoint(hit.index, piece.offsetAt(x, hit.y))
    }

    private fun snapStart(point: TextPoint) = TextPoint(point.index, words(point.index).snapStart(point.offset))

    private fun snapEnd(point: TextPoint) = TextPoint(point.index, words(point.index).snapEnd(point.offset))

    private fun words(index: Int) = words.getOrPut(index) {
        val block = surface.passage.block(index)
        Words(if (block.isSelectable()) block.plainText() else "", locale(surface.passage.languageOf(index)))
    }

    private fun settle() {
        val range = range ?: return
        observe(true)
        view.invalidate()
        place()
        val passage = surface.passage
        val text = passage.text(range)
        val language = passage.languageAt(range.start)
        val highlight = marks.firstOrNull { range in it.range }?.id
        onChange(SelectionState.Settled(range, text, Words(text, locale(language)).count(), language, highlight))
    }

    private fun endDrag() {
        drag = null
        magnifier.dismiss()
        view.removeCallbacks(autoScroll)
        autoScrolling = false
    }

    /** Pixels to scroll this frame while the finger is at row [y]: faster the nearer it is to the screen's edge. */
    private fun edgeSpeed(y: Float): Int {
        val top = surface.insetTop + edgeZone
        val bottom = view.height - surface.insetBottom - edgeZone
        return when {
            y < top -> -ceil(edgeSpeed * ((top - y) / edgeZone).coerceAtMost(1f)).toInt()
            y > bottom -> ceil(edgeSpeed * ((y - bottom) / edgeZone).coerceAtMost(1f)).toInt()
            else -> 0
        }
    }

    private fun stepAutoScroll() {
        val drag = drag
        val dy = drag?.let { edgeSpeed(it.y) } ?: 0
        val moved = if (drag == null || dy == 0) 0 else surface.scroll(dy)
        if (drag == null || moved == 0) {
            autoScrolling = false
            return
        }
        // The finger stayed where it was on screen, so over a view that moved it is further along.
        if (surface.scrollMovesView) drag.y += moved
        follow(drag)
        view.postOnAnimation(autoScroll)
    }

    /**
     * Moves the text up so the settled selection ends above row [limit] of the screen, where the
     * sheet's top is, with [below] pixels under the handle the finger let go of for the actions
     * there, as far as its start stays below the status bar. Called as the sheet moves, so the text
     * rises with it.
     */
    fun keepAbove(limit: Int, below: Int) {
        if (range == null || drag != null) return
        val end = endCaret ?: return
        val start = startCaret ?: return
        val by = if (movedStart) start else end
        val handle = handles[1].intrinsicHeight
        // The carets are where the last frame drew them, before any scroll made since.
        val overlap = maxOf(end.bottom + handle + clearance, by.bottom + handle + below) - limit - revealed
        val room = start.top - surface.insetTop - revealed
        val dy = minOf(overlap, room)
        if (dy > 0) revealed += surface.scroll(dy)
    }

    // endregion

    // region Drawing

    /** Call before drawing the blocks of a frame. */
    fun beginFrame() {
        startCaret = null
        endCaret = null
        revealed = 0
    }

    /** Call once a frame is drawn: tells [onAnchor] where the selection now is. */
    fun endFrame() = place()

    /**
     * Call when the text moved, pinched or laid out again, before the frame draws, so the actions
     * move with the selection in the same frame. Pass [windowX] and [windowY] when the caller
     * already knows the view's new place in the window.
     */
    fun moved(windowX: Int? = null, windowY: Int? = null) {
        if (range == null && anchor == null) return
        if (windowX != null && windowY != null) place(windowX, windowY) else place()
    }

    /**
     * Paints highlights and the selection behind the glyphs of block [index], drawn at [top]. A
     * highlight under the selection gives way to it, so selected text looks the same everywhere.
     */
    fun paintBehind(canvas: Canvas, index: Int, block: BlockLayout, top: Float) {
        val pieces = block.pieces
        if (pieces.isEmpty()) return
        val length = pieces.last().end
        val colors = surface.colors
        val range = range?.takeIf { it.covers(index) }
        selectionOutline.reset()
        if (range != null) pieces.outline(top, range.startIn(index), range.endIn(index, length), selectionOutline, scratch)

        markOutline.reset()
        for (mark in marks) {
            if (mark.range.covers(index)) pieces.outline(top, mark.range.startIn(index), mark.range.endIn(index, length), markOutline, scratch)
        }
        if (!markOutline.isEmpty) {
            markPaint.color = colors.highlight
            canvas.withSave {
                if (!selectionOutline.isEmpty) clipOutPath(selectionOutline)
                drawPath(markOutline, markPaint)
            }
        }
        if (range == null) return
        selectionPaint.color = colors.selection
        canvas.drawPath(selectionOutline, selectionPaint)
        if (index == range.start.index) startCaret = pieces.caret(range.start.offset, end = false)?.onScreen(top)
        if (index == range.end.index) endCaret = pieces.caret(range.end.offset, end = true)?.onScreen(top)
    }


    /** Draws the handles at the selection's ends that the last frame showed. */
    fun drawHandles(canvas: Canvas) {
        if (range == null) return
        startCaret?.let { drawHandle(canvas, it, start = true) }
        endCaret?.let { drawHandle(canvas, it, start = false) }
    }

    private fun drawHandle(canvas: Canvas, caret: Caret, start: Boolean) {
        val handle = handles[if (start) 0 else 1]
        handle.setTint(surface.colors.accent)
        val left = (caret.x - hotspot(handle, start)).roundToInt()
        handle.setBounds(left, caret.bottom, left + handle.intrinsicWidth, caret.bottom + handle.intrinsicHeight)
        handle.draw(canvas)
    }

    /** Where a handle meets its caret: the system's handles point up from three quarters across (start) or one quarter (end). */
    private fun hotspot(handle: Drawable, start: Boolean) = if (start) handle.intrinsicWidth * 3 / 4f else handle.intrinsicWidth / 4f

    /** The middle of each handle's touch target, as the last frame drew them; null for a handle off screen. */
    fun handleCenters(): Pair<PointF?, PointF?> {
        if (range == null) return null to null
        fun center(caret: Caret?, start: Boolean) = caret?.let { handleBounds(it, start).run { PointF(centerX(), centerY()) } }
        return center(startCaret, start = true) to center(endCaret, start = false)
    }

    /** A handle's touch target: the handle, grown to a finger's size. */
    private fun handleBounds(caret: Caret, start: Boolean): RectF {
        val handle = handles[if (start) 0 else 1]
        val left = caret.x - hotspot(handle, start)
        val bounds = RectF(left, caret.bottom.toFloat(), left + handle.intrinsicWidth, (caret.bottom + handle.intrinsicHeight).toFloat())
        bounds.inset(-max(0f, (handleTouch - bounds.width()) / 2), -max(0f, (handleTouch - bounds.height()) / 2))
        return bounds
    }

    private fun Caret.onScreen(top: Float) = Caret(x, top.roundToInt() + this.top, top.roundToInt() + bottom)

    // endregion

    // region Anchor

    /** Tells [onAnchor] where the selection is, when that changed since it last heard. */
    private fun place() {
        view.getLocationInWindow(location)
        place(location[0], location[1])
    }

    private fun place(windowX: Int, windowY: Int) {
        val next = locate(windowX, windowY)
        if (next == anchor) return
        anchor = next
        onAnchor(next)
    }

    /** Where the settled selection is in the window right now, reading only blocks in sight; null when none is in sight at rest. */
    private fun locate(windowX: Int, windowY: Int): SelectionAnchor? {
        val range = range ?: return null
        if (drag != null || surface.pinching || view.width == 0 || view.height == 0 || !view.isAttachedToWindow) return null
        val top = surface.insetTop
        val bottom = view.height - surface.insetBottom
        if (bottom <= top) return null
        val firstHit = surface.hit(top)
        val lastHit = surface.hit(bottom - 1)
        if (range.end.index < firstHit.index || range.start.index > lastHit.index) return null
        var inSight = false
        var start: Caret? = null
        var end: Caret? = null
        var i = firstHit.index
        var blockTop = top - firstHit.y
        while (i <= lastHit.index) {
            val block = surface.layout(i)
            if (range.covers(i)) {
                val pieces = block.pieces
                if (pieces.isNotEmpty()) {
                    val length = pieces.last().end
                    if (!inSight) {
                        val first = pieces.caret(range.startIn(i), end = false)
                        val last = pieces.caret(range.endIn(i, length), end = true)
                        if (first != null && last != null) {
                            inSight = blockTop + last.bottom > top && blockTop + first.top < bottom
                        }
                    }
                    if (i == range.start.index) start = pieces.caret(range.start.offset, end = false)?.onScreen(blockTop.toFloat())
                    if (i == range.end.index) end = pieces.caret(range.end.offset, end = true)?.onScreen(blockTop.toFloat())
                }
            }
            blockTop += block.height
            i++
        }
        if (!inSight) return null
        return anchorFor(
            start = start,
            end = end,
            movedStart = movedStart,
            top = top,
            bottom = bottom,
            viewWidth = view.width,
            handleHeight = handles[1].intrinsicHeight,
            windowX = windowX,
            windowY = windowY,
        )
    }

    private fun observe(on: Boolean) {
        if (on == observing) return
        observing = on
        if (on) view.viewTreeObserver.addOnPreDrawListener(beforeFrame) else view.viewTreeObserver.removeOnPreDrawListener(beforeFrame)
    }

    // endregion

    private fun locale(language: String?): Locale = language?.let(Locale::forLanguageTag) ?: Locale.getDefault()
}
