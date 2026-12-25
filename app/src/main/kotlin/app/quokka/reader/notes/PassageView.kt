package app.quokka.reader.notes

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Insets
import android.graphics.PointF
import android.graphics.RectF
import android.util.TypedValue
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import androidx.core.view.ViewCompat
import app.quokka.engine.epub.EpubArchive
import app.quokka.engine.model.BlockRange
import app.quokka.engine.position.Excerpt
import app.quokka.engine.position.Position
import app.quokka.engine.position.ReadingStream
import app.quokka.engine.position.excerptFor
import app.quokka.reader.layout.BlockFactory
import app.quokka.reader.access.ReadingAccess
import app.quokka.reader.access.ReadingSurface
import app.quokka.reader.layout.BlockLayout
import app.quokka.reader.layout.LinkFollower
import app.quokka.reader.layout.LinkSpan
import app.quokka.reader.layout.Pictures
import app.quokka.reader.layout.Tap
import app.quokka.reader.layout.Typography
import app.quokka.reader.pictures.OpenPicture
import app.quokka.reader.pictures.Viewable
import app.quokka.reader.search.FoundMarks
import app.quokka.reader.selection.SelectionAnchor
import app.quokka.reader.selection.SelectionState
import app.quokka.reader.selection.SelectionSurface
import app.quokka.reader.selection.TextRange
import app.quokka.reader.selection.TextSelection
import app.quokka.reader.selection.caret
import app.quokka.reader.selection.languageOf
import app.quokka.reader.viewport.Viewport
import app.quokka.style.FaceFonts
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * An [Excerpt] shown whole, as tall as its text, in a sheet that scrolls it: a note, or a
 * document outside the reading order. It has the reader's typography and selection, and its
 * links lead where the reader's do.
 */
@SuppressLint("ViewConstructor") // Made in code for one excerpt; never inflated from a layout.
class PassageView(
    context: Context,
    /** The book's reading stream, where links lead. */
    private val stream: ReadingStream,
    val excerpt: Excerpt,
    /** The book's EPUB, open while reading, for the passage's pictures. */
    archive: EpubArchive,
    private val textSizeSp: Float,
    private var colors: Typography.Colors,
    private var fonts: FaceFonts,
) : View(context), LinkFollower {
    interface Listener {
        /** A note, or a document outside the reading order, that the passage links to. */
        fun onExcerpt(excerpt: Excerpt)

        /** A link into the reading stream. */
        fun onJump(position: Position)

        fun onExternalLink(url: String)

        /** A picture, or a table too narrow for its words, to open fullscreen. */
        fun onPicture(open: OpenPicture)

        fun onSelection(state: SelectionState)

        /** The settled selection moved in the window, or out of sight: null. */
        fun onSelectionAnchor(anchor: SelectionAnchor?)
    }

    /** The sheet's scroll, which moves this whole view. */
    interface Scroll {
        /** The rows of this view the sheet shows. */
        val shownTop: Int
        val shownBottom: Int

        /** Scrolls the sheet by [dy] pixels toward the passage's end and returns how far it moved. */
        fun scrollBy(dy: Int): Int
    }

    var listener: Listener? = null
    var scroll: Scroll? = null

    private val pictures = Pictures(archive, resources.displayMetrics.density, colors.text, colors.page) { postInvalidateOnAnimation() }
    private val tapSlop = (12 * resources.displayMetrics.density).roundToInt()

    private var laidOutWidth = 0
    private var typography: Typography? = null
    private var factory: BlockFactory? = null
    private var blocks: Array<BlockLayout> = emptyArray()

    /** Top of each block, plus the passage's bottom. */
    private var tops = IntArray(1)

    private val selection = TextSelection(
        this,
        object : SelectionSurface {
            override val passage get() = excerpt
            override val colors get() = this@PassageView.colors
            override val backdrop get() = this@PassageView.backdrop
            override val insetTop get() = scroll?.shownTop ?: 0
            override val insetBottom get() = max(0, height - (scroll?.shownBottom ?: height))
            override fun hit(y: Int): Viewport.Hit {
                val index = blockAt(y)
                return if (index < 0) Viewport.Hit(0, 0) else Viewport.Hit(index, y - tops[index])
            }
            override fun layout(index: Int) = blocks[index]
            override fun topOf(index: Int) = tops[index]
            override fun scroll(dy: Int) = scroll?.scrollBy(dy) ?: 0
            override val scrollMovesView get() = true
        },
        onAnchor = { listener?.onSelectionAnchor(it) },
    ) { listener?.onSelection(it) }

    private val gestures = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                performClick()
                tap(e.x, e.y)
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                selection.selectWordAt(e.x, e.y, tapSlop)
            }
        },
    )

    /** The passage as TalkBack reads it; the sheet scrolls it. */
    private val access = ReadingAccess(
        this,
        object : ReadingSurface {
            override val count get() = blocks.size
            override fun layout(index: Int) = blocks[index]
            override fun topOf(index: Int) = tops[index]
            override fun hit(y: Int): Viewport.Hit {
                val index = blockAt(y)
                return if (index < 0) Viewport.Hit(0, 0) else Viewport.Hit(index, y - tops[index])
            }
            override val shown get() = blocks.indices
            override val readingTop = 0
            override val readingBottom get() = height
            override fun locale(index: Int): Locale = excerpt.languageOf(index)?.let(Locale::forLanguageTag) ?: Locale.getDefault()
            override fun perform(tap: Tap, index: Int) = this@PassageView.perform(tap, index)
            override val selected get() = selection.range
            override fun select(range: TextRange?) = if (range == null) clearSelection() else selection.select(range)
            override val scrolls = false
            override fun scroll(dy: Int) = 0
            override fun canScroll(forward: Boolean) = false
        },
    )

    init {
        ViewCompat.setAccessibilityDelegate(this, access)
    }

    /** Moves TalkBack's focus to block [index], where the passage opened. */
    fun readFrom(index: Int) = access.focusFrom(index)

    /** Where block [index] starts, in pixels from the passage's top. */
    fun topOf(index: Int): Int = tops[index.coerceIn(0, tops.size - 1)]

    /** The color of the sheet behind the passage. */
    var backdrop = 0

    /** Sets the passage in [fonts] on a page of [colors]: the reader's new face or theme. */
    fun restyle(fonts: FaceFonts, colors: Typography.Colors) {
        if (fonts === this.fonts && colors == this.colors) return
        this.fonts = fonts
        this.colors = colors
        pictures.recolor(colors.text, colors.page)
        laidOutWidth = 0
        requestLayout()
        invalidate()
    }

    /** How far to scroll the passage so block [index] reads first: its first line, as far below the top as a passage's first line is. */
    fun scrollTo(index: Int): Int {
        val block = blocks.getOrNull(index) ?: return 0
        val typography = typography ?: return 0
        val first = if (block.lineCount > 0) block.lineTop(0) else 0
        return max(0, tops[index] + first - firstLine(typography))
    }

    private fun firstLine(typography: Typography) = typography.lineHeight / 3

    /** Search's mark on the match the reader went to in this passage. */
    private val found = FoundMarks(this)

    /** Marks [range], a match the reader went to from search, for a moment that then fades. */
    fun markFound(range: TextRange) = found.land(range)

    /** The match marked as the one the reader went to, while its mark shows. */
    val landedMatch: TextRange? get() = found.landed

    /** What is selected in the passage, or null. */
    val selected get() = selection.range

    fun clearSelection() {
        if (selection.range != null) selection.clear()
    }

    /** The sheet scrolled or moved this view to ([windowX], [windowY]): keeps the actions moving with the selection in the same frame. */
    fun moved(windowX: Int, windowY: Int) {
        if (typography != null) selection.moved(windowX, windowY)
    }

    /**
     * Scrolls the sheet, if it must, so the selection ends above row [y] of the window, where the
     * selection sheet's top is, keeping [below] pixels under the handle the finger let go of for the
     * actions there.
     */
    fun keepSelectionAbove(y: Int, below: Int) {
        val location = IntArray(2)
        getLocationInWindow(location)
        selection.keepAbove(y - location[1], below)
    }

    /** The middle of character [offset] of block [index], in this view, or null when it isn't selectable text. */
    internal fun centerOf(index: Int, offset: Int): PointF? {
        val pieces = blocks.getOrNull(index)?.pieces ?: return null
        val start = pieces.caret(offset, end = false) ?: return null
        val end = pieces.caret(offset + 1, end = true) ?: return null
        return PointF((start.x + end.x) / 2, tops[index] + (start.top + start.bottom) / 2f)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        if (width != laidOutWidth) layOut(width)
        setMeasuredDimension(width, tops.last())
    }

    /** Lays the whole passage out at [width]; a note is short, so all of it at once. */
    private fun layOut(width: Int) {
        laidOutWidth = width
        val metrics = resources.displayMetrics
        val typography = Typography(
            chosenSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, textSizeSp, metrics),
            density = metrics.density,
            locale = stream.book.metadata.language?.let(Locale::forLanguageTag),
            colors = colors,
            fonts = fonts,
        )
        this.typography = typography
        // Pictures fit in the sheet, which takes at most part of the screen.
        val factory = BlockFactory(
            excerpt, typography, pictures, width, metrics.heightPixels / 2, Insets.NONE,
            topPadding = firstLine(typography),
            bottomPadding = typography.lineHeight,
        )
        this.factory = factory
        blocks = Array(excerpt.size) { factory.layout(it) }
        tops = IntArray(blocks.size + 1)
        for (i in blocks.indices) tops[i + 1] = tops[i] + blocks[i].height
        access.reset()
    }

    /** The block at row [y], the first or last one beyond the passage's ends, or -1 when empty. */
    private fun blockAt(y: Int): Int {
        if (blocks.isEmpty()) return -1
        var low = 0
        var high = blocks.lastIndex
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            if (tops[mid] <= y) low = mid else high = mid - 1
        }
        return low
    }

    override fun onDraw(canvas: Canvas) {
        if (typography == null || blocks.isEmpty()) return
        selection.beginFrame()
        if (selection.magnifying) {
            selection.drawText(canvas, ::drawVisible)
        } else {
            drawVisible(canvas)
        }
        selection.drawHandles(canvas)
        selection.endFrame()
    }

    private fun drawVisible(canvas: Canvas) {
        val visible = scroll
        val first = if (visible != null) blockAt(visible.shownTop) else 0
        val last = if (visible != null) blockAt(visible.shownBottom) else blocks.lastIndex
        for (i in first..last) {
            val top = tops[i].toFloat()
            selection.paintBehind(canvas, i, blocks[i], top)
            found.paintBehind(canvas, i, blocks[i], top, colors)
            blocks[i].draw(canvas, top)
        }
    }

    /** A finger exploring the passage with TalkBack on. */
    override fun dispatchHoverEvent(event: MotionEvent) = access.hover(event) || super.dispatchHoverEvent(event)

    @SuppressLint("ClickableViewAccessibility") // Taps call performClick from the gesture detector.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (typography == null) return false
        if (selection.onTouchEvent(event)) return true
        gestures.onTouchEvent(event)
        return true
    }

    private fun tap(x: Float, y: Float) {
        if (selection.range != null) {
            selection.clear()
            return
        }
        val index = blockAt(y.roundToInt())
        if (index < 0) return
        blocks[index].tap(x, y.roundToInt() - tops[index], tapSlop)?.let { perform(it, index) }
    }

    /** Does what a tap on block [index] reaching [tap] does. */
    private fun perform(tap: Tap, index: Int) {
        when (tap) {
            is Tap.Jump -> follow(tap.range, note = false, index)
            is Tap.Note -> follow(tap.range, note = true, index)
            is Tap.Web -> listener?.onExternalLink(tap.url)
            is Tap.Picture -> listener?.onPicture(OpenPicture(Viewable.Pixels(tap.picture), tap.alt, inWindow(tap.bounds, index)))
            is Tap.Table -> {
                val wide = checkNotNull(factory).drawWide(index, tap.table)
                listener?.onPicture(OpenPicture(Viewable.Drawing(wide), tap.table.plainText(), inWindow(tap.bounds, index)))
            }
            is Tap.Formula -> {
                val drawing = checkNotNull(factory).drawFormula(tap.formula)
                listener?.onPicture(OpenPicture(Viewable.Drawing(drawing), tap.alt, inWindow(tap.bounds, index)))
            }
            // A note's passage ends with its text, never with the book's finish card.
            is Tap.Library -> Unit
        }
    }

    /** TalkBack followed a link it found in the passage. */
    override fun follow(link: LinkSpan) = perform(link.tap, link.block)

    /** [bounds] in block [index], moved into the window. */
    private fun inWindow(bounds: RectF, index: Int): RectF {
        val location = IntArray(2)
        getLocationInWindow(location)
        return RectF(bounds).apply { offset(location[0].toFloat(), (location[1] + tops[index]).toFloat()) }
    }

    /** Opens what a link from block [index] to [target] leads to: another excerpt in the sheet, or a place in the text. */
    private fun follow(target: BlockRange, note: Boolean, index: Int) {
        val next = stream.excerptFor(target, note, excerpt.source(index))
        if (next != null) listener?.onExcerpt(next) else listener?.onJump(Position(target.chapter, target.start))
    }

    /** The sheet let this passage go: its selection ends and its pictures are released. */
    fun close() {
        selection.close()
        found.clear()
        pictures.close()
    }
}
