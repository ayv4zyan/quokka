package app.quokka.reader

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Insets
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.util.TypedValue
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.widget.EdgeEffect
import android.widget.OverScroller
import androidx.core.graphics.withRotation
import androidx.core.graphics.withTranslation
import androidx.core.view.ViewCompat
import app.quokka.engine.epub.EpubArchive
import app.quokka.engine.model.BlockRange
import app.quokka.engine.model.Book
import app.quokka.engine.model.TextDirection
import app.quokka.engine.position.Excerpt
import app.quokka.engine.position.Locator
import app.quokka.engine.position.Locators
import app.quokka.engine.position.Position
import app.quokka.engine.position.ReadingStream
import app.quokka.engine.position.excerptFor
import app.quokka.pace.PaceSession
import app.quokka.pace.Window
import app.quokka.reader.access.ReadingAccess
import app.quokka.reader.access.ReadingSurface
import app.quokka.reader.layout.BlockFactory
import app.quokka.reader.layout.FinishCard
import app.quokka.reader.layout.LayoutCache
import app.quokka.reader.layout.LinkFollower
import app.quokka.reader.layout.LinkSpan
import app.quokka.reader.layout.Pictures
import app.quokka.reader.layout.Tap
import app.quokka.reader.layout.Typography
import app.quokka.reader.pictures.OpenPicture
import app.quokka.reader.pictures.Viewable
import app.quokka.reader.search.FoundMarks
import app.quokka.reader.search.StreamMatches
import app.quokka.reader.selection.Mark
import app.quokka.reader.selection.SelectionAnchor
import app.quokka.reader.selection.SelectionState
import app.quokka.reader.selection.SelectionSurface
import app.quokka.reader.selection.TextPoint
import app.quokka.reader.selection.TextRange
import app.quokka.reader.selection.TextSelection
import app.quokka.reader.selection.caret
import app.quokka.reader.selection.languageOf
import app.quokka.reader.viewport.BlockSource
import app.quokka.reader.viewport.ReadingPlace
import app.quokka.reader.viewport.ReadingState
import app.quokka.reader.viewport.Viewport
import app.quokka.style.Face
import app.quokka.style.FaceFonts
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The reading surface: one continuous scroll through the whole book.
 *
 * It draws the stream with Android's text system, scrolls with the platform's own fling and
 * stretch, and resizes the text with a pinch while the sentence under the fingers stays put.
 */
@SuppressLint("ViewConstructor") // Made in code with the reader's face and colors; never inflated from a layout.
class ReaderView(context: Context, private var fonts: FaceFonts, private var colors: Typography.Colors) : View(context), LinkFollower {
    interface Listener {
        fun onExternalLink(url: String)

        /** A note, or a document outside the reading order, that the text links to. */
        fun onExcerpt(excerpt: Excerpt)

        /** A picture, or a table too narrow for its words, to open fullscreen. */
        fun onPicture(open: OpenPicture)

        fun onTextSizeChanged(sizeSp: Float)

        /** A jump inside the book was made or undone; [canGoBack] tells whether one is left to undo. */
        fun onBackStackChanged(canGoBack: Boolean)

        /** Something was selected, its ends are moving, it settled, or it was cleared. */
        fun onSelection(state: SelectionState)

        /** The settled selection moved in the window, or out of sight: null. */
        fun onSelectionAnchor(anchor: SelectionAnchor?)

        /**
         * The reader scrolled the book by [requested] pixels, positive toward the end. It moved
         * [moved] of them: fewer when it ran into the start or the end of the book.
         */
        fun onScrolled(requested: Int, moved: Int)

        /** The reader's scroll came to rest: the finger lifted without a fling, or the fling ran out. */
        fun onScrollEnded()

        /** A tap on text that isn't a link, a note or a picture. */
        fun onTextTapped()

        /** What the screen shows changed: a scroll, a jump or a new layout. */
        fun onMoved()

        val controlsHidden: Boolean
        fun restoreControls(hidden: Boolean)

        /** The reading line settled, or the reader is leaving before it settles. */
        fun onSavePlace(place: ReadingState, atEnd: Boolean)

        /** The reader tapped the button back to the library that ends the book. */
        fun onLibrary()
    }

    /**
     * The book on screen: from the reader's line to [next], the first line below the screen, null
     * when the book ends on screen. [finished] when the card that ends the book shows its message.
     */
    class Shown(val first: Position, val next: Position?, val finished: Boolean)

    var listener: Listener? = null
    internal var pace: PaceSession? = null

    /** A tap, selection autoscroll or accessibility scroll never marks a touch as having moved text. */
    private var touchMoved = false

    internal fun readingWindow(time: Long): Window? {
        val viewport = laidOut?.viewport ?: return null
        val first = viewport.lineBelow(systemInsets.top) ?: return null
        val end = viewport.lineBelow(height - maxOf(systemInsets.bottom, coveredBottom))
        return Window(first, end, time)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        pace?.interrupt()
    }

    /** The book on screen. */
    val book: Book? get() = session?.stream?.book

    /** Body text size in scale-independent pixels; a pinch changes it. */
    var textSizeSp = DEFAULT_TEXT_SIZE
        private set

    /** The face the text is set in. */
    internal val face: Face get() = fonts.face

    private class Session(val stream: ReadingStream, val pictures: Pictures, val cache: LayoutCache, var finish: FinishCard) {
        val viewport = Viewport(stream, BlockSource { cache.get(it) })

        var saved: ReadingState? = null
        var savedAtEnd = false
    }

    private var session: Session? = null
    private val laidOut get() = session?.takeIf { it.cache.factory != null }
    private var systemInsets = Insets.NONE

    /** Where to go once the view has a size. */
    private var pending: ReadingPlace? = null

    /** Places the reader jumped away from, most recent last. */
    private var jumps = emptyList<ReadingPlace>()
    private var fromSearch = false
    private var preview: JumpPreview? = null

    /** A fade in the page color behind the status bar, so text scrolling under it never meets the clock and icons. */
    private val statusFade = Paint()

    private val mark = ReentryMark(this)

    /** Marks the reader's line once the book is laid out. */
    private var markOnLayout = false

    /** Search's marks on the text: matches on screen while the search sheet is up, and the one the reader went to. */
    private val found = FoundMarks(this)

    /** The line the re-entry mark is on, while it shows. */
    val markedLine: Position? get() = if (mark.index < 0) null else session?.stream?.position(mark.index, mark.offset)

    private val configuration = ViewConfiguration.get(context)
    private val touchSlop = configuration.scaledTouchSlop
    private val minFling = configuration.scaledMinimumFlingVelocity
    private val maxFling = configuration.scaledMaximumFlingVelocity
    private val tapSlop = (12 * resources.displayMetrics.density).roundToInt()

    private val selection = TextSelection(
        this,
        object : SelectionSurface {
            private val current get() = checkNotNull(session) { "A selection without a book" }
            override val passage get() = current.stream
            override val colors get() = checkNotNull(current.cache.factory).typography.colors
            override val insetTop get() = systemInsets.top
            override val insetBottom get() = systemInsets.bottom
            override fun hit(y: Int) = current.viewport.hit(y)
            override fun layout(index: Int) = current.cache.get(index)
            override fun topOf(index: Int) = current.viewport.topOf(index)
            override fun scroll(dy: Int) = scrollContent(dy)
            override val pinching get() = this@ReaderView.pinching
        },
        onAnchor = { listener?.onSelectionAnchor(it) },
    ) { listener?.onSelection(it) }

    /** The page as TalkBack reads it. */
    private val access = ReadingAccess(
        this,
        object : ReadingSurface {
            private val current get() = checkNotNull(laidOut) { "Reading a book that isn't laid out" }
            override val count get() = laidOut?.stream?.size ?: 0
            override fun layout(index: Int) = current.cache.get(index)
            override fun topOf(index: Int) = current.viewport.topOf(index)
            override fun hit(y: Int) = current.viewport.hit(y)
            override val shown get() = laidOut?.viewport?.let { it.hit(0).index..it.hit(height - 1).index } ?: IntRange.EMPTY
            override val readingTop get() = systemInsets.top
            override val readingBottom get() = height - maxOf(systemInsets.bottom, coveredBottom)
            override fun locale(index: Int): Locale = current.stream.languageOf(index)?.let(Locale::forLanguageTag) ?: Locale.getDefault()
            override fun perform(tap: Tap, index: Int) = this@ReaderView.perform(tap, index)
            override val selected get() = selection.range
            override fun select(range: TextRange?) = if (range == null) clearSelection() else selection.select(range)
            override val scrolls = true
            override fun scroll(dy: Int): Int {
                pace?.interrupt()
                return scrollByReader(dy)
            }
            override fun canScroll(forward: Boolean): Boolean {
                val viewport = laidOut?.viewport ?: return false
                if (!forward) return viewport.index > 0 || viewport.offset > 0
                val bottom = viewport.hit(height)
                return bottom.index < current.stream.size - 1 || bottom.y < current.cache.get(bottom.index).height
            }
        },
    )

    /** Rows at the bottom of the view that the chrome covers while it shows. */
    var coveredBottom = 0

    /**
     * How much of the status bar shows, from 0, hidden, to 1, shown. The top fade slides up out
     * of the way with it, so text fills the top of the screen while reading on and never collides
     * with the clock and icons while the bar is in sight.
     */
    var statusBarShown = 1f
        set(value) {
            val clamped = value.coerceIn(0f, 1f)
            if (field == clamped) return
            field = clamped
            invalidate()
        }

    /** Whether the page is at rest: no active touch, pinch, fling, or overscroll stretch. */
    val isSettled: Boolean
        get() = scroller.isFinished && topEdge.isFinished && bottomEdge.isFinished &&
            topEdge.distance == 0f && bottomEdge.distance == 0f &&
            activePointer == MotionEvent.INVALID_POINTER_ID && !pinching && preview == null

    private val scroller = OverScroller(context)
    private var flingY = 0
    private val flingStep = Runnable { stepFling() }
    private val topEdge = EdgeEffect(context)
    private val bottomEdge = EdgeEffect(context)

    private var velocityTracker: VelocityTracker? = null
    private var activePointer = MotionEvent.INVALID_POINTER_ID
    private var lastY = 0f
    private var dragging = false
    private var gestureStoppedFling = false
    private var gestureScaled = false

    // Pinch: while it lasts the page is drawn scaled around the fingers; on release the text is laid out again.
    private var pinching = false
    private var pinchScale = 1f
    private var pinchStartX = 0f
    private var pinchStartY = 0f
    private var pinchX = 0f
    private var pinchY = 0f

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                if (session?.cache?.factory == null) return false
                stopFling()
                dragging = false
                gestureScaled = true
                pinching = true
                pinchScale = 1f
                pinchStartX = detector.focusX
                pinchStartY = detector.focusY
                pinchX = pinchStartX
                pinchY = pinchStartY
                selection.moved()
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                pinchScale = (pinchScale * detector.scaleFactor).coerceIn(MIN_TEXT_SIZE / textSizeSp, MAX_TEXT_SIZE / textSizeSp)
                pinchX = detector.focusX
                pinchY = detector.focusY
                invalidate()
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) = finishPinch()
        },
    ).apply { isQuickScaleEnabled = false }

    private val tapDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (gestureStoppedFling || gestureScaled) return false
                performClick()
                return tap(e.x, e.y)
            }

            override fun onLongPress(e: MotionEvent) {
                if (gestureScaled || dragging || pinching) return
                selection.selectWordAt(e.x, e.y, tapSlop)
            }
        },
    )

    init {
        ViewCompat.setAccessibilityDelegate(this, access)
    }

    /** Shows [stream], at [at] or at the book's start. Pictures are read from [archive], which stays open while reading. */
    fun open(stream: ReadingStream, archive: EpubArchive, at: ReadingState?, textSizeSp: Float) {
        close()
        this.textSizeSp = textSizeSp.coerceIn(MIN_TEXT_SIZE, MAX_TEXT_SIZE)
        val pictures = Pictures(archive, resources.displayMetrics.density, colors.text, colors.page) { postInvalidateOnAnimation() }
        session = Session(stream, pictures, LayoutCache(stream.size), FinishCard(this, stream.book.metadata.title, colors))
        pending = at?.place
        jumps = at?.returns.orEmpty()
        fromSearch = at?.place?.fromSearch == true
        listener?.onBackStackChanged(jumps.isNotEmpty())
        selection.reset()
        access.reset()
        markOnLayout = at != null
        relayout()
    }

    /**
     * Sets the text in [fonts] on a page of [colors], keeping the reader's line in place.
     */
    fun restyle(fonts: FaceFonts, colors: Typography.Colors) {
        if (fonts === this.fonts && colors == this.colors) return
        val recolored = colors != this.colors
        this.fonts = fonts
        this.colors = colors
        val session = session ?: return
        // The card's art and button take the new colors with it, and drawings the new ink.
        if (recolored) {
            session.finish = FinishCard(this, session.stream.book.metadata.title, colors)
            session.pictures.recolor(colors.text, colors.page)
        }
        relayout()
    }

    /** Stops reading: background work ends and pictures are released. The archive belongs to the caller. */
    fun close() {
        pace?.resume(false)
        pace = null
        savePlace()
        stopFling()
        resetTouch()
        selection.close()
        mark.clear()
        markOnLayout = false
        found.clear()
        clearPreview()
        jumps = emptyList()
        session?.let {
            it.cache.close()
            it.pictures.close()
        }
        session = null
        pending = null
    }

    private val saveWhenStill = Runnable { savePlace() }

    /** Save immediately on pause and close. A repeated layout or pause at the same place costs no write. */
    fun savePlace() {
        removeCallbacks(saveWhenStill)
        val session = session ?: return
        if (session.cache.factory == null) return
        val here = ReadingState(currentPlace() ?: return, jumps)
        val atEnd = endShown
        if (session.saved == here && session.savedAtEnd == atEnd) return
        listener?.onSavePlace(here, atEnd)
        session.saved = here
        session.savedAtEnd = atEnd
    }

    private fun currentPlace(): ReadingPlace? {
        val session = session ?: return null
        if (session.cache.factory == null) return pending
        return session.viewport.readingPlace(systemInsets.top).copy(controlsHidden = listener?.controlsHidden == true, fromSearch = fromSearch)
    }

    /** The first line the reader can see in full, below the status bar. */
    fun currentLocator(): Locator? = laidOut?.viewport?.locator(systemInsets.top) ?: pending?.locator

    /** Puts the line holding [locator] just below the status bar without making a jump. */
    fun restore(locator: Locator) {
        pace?.interrupt(navigated = true)
        val session = session ?: return
        fromSearch = false
        clearPreview()
        mark.clear()
        markOnLayout = false
        if (session.cache.factory == null) {
            pending = ReadingPlace(locator)
            return
        }
        stopFling()
        session.viewport.restore(locator, systemInsets.top)
        scrolled()
    }

    private fun beginJump(search: Boolean, remember: Boolean = true) {
        pace?.interrupt(navigated = true)
        clearPreview()
        val continuesSearch = search && fromSearch && jumps.isNotEmpty()
        if (remember && !continuesSearch) {
            currentPlace()?.let { jumps = jumps + it }
        }
        fromSearch = search
        mark.clear()
        markOnLayout = false
        stopFling()
    }

    /**
     * Shows the line holding [position]. Only the first jump of a drag needs to [remember] the
     * current place for [goBack]. Returns false for a position outside the reading stream.
     */
    fun jumpTo(position: Position, remember: Boolean = true): Boolean {
        val session = session ?: return false
        if (session.stream.indexOf(position.chapter, position.block) == null) return false
        beginJump(search = false, remember = remember)
        if (session.cache.factory == null) {
            pending = ReadingPlace(Locators.locate(session.stream.book, position))
        } else {
            session.viewport.show(position, systemInsets.top)
            scrolled()
        }
        if (remember) listener?.onBackStackChanged(jumps.isNotEmpty())
        return true
    }

    /**
     * Goes to [to] from a search result. Its line sits a quarter of the way down the screen, below
     * the status bar, with the text that leads to it above, and above where the search sheet's top
     * comes when it opens again. Back returns to where the reader was before searching: results gone
     * to one after another, without reading on in between, share one step back.
     */
    fun jumpFromSearch(to: TextPoint): Boolean {
        val session = session ?: return false
        if (session.cache.factory == null) return false
        beginJump(search = true)
        val block = session.cache.get(to.index)
        val lineTop = if (block.lineCount == 0) 0 else block.lineTop(block.lineOf(to.offset))
        session.viewport.place(to.index, lineTop, systemInsets.top + (height - systemInsets.top) / 4)
        scrolled()
        listener?.onBackStackChanged(jumps.isNotEmpty())
        return true
    }

    /** Marks [range] as the match the reader went to, for a moment that then fades. */
    fun markFound(range: TextRange) = found.land(range)

    /** The match marked as the one the reader went to, while its mark shows. */
    val landedMatch: TextRange? get() = found.landed

    /** Marks [matches] softly on the text while the search sheet shows them; null takes the marks away. */
    fun showMatches(matches: StreamMatches?) {
        found.matches = matches
    }

    /** Dims the page, all but the matches on it, while the search sheet is [shown] over it. */
    fun dimUnderSearch(shown: Boolean) = found.dimUnder(shown)

    internal fun scrubAnchor() = laidOut?.viewport?.anchor()

    /** Preview another viewport without moving the live one, saving a position or moving TalkBack focus. */
    internal fun previewBack(progress: Float, fromLeft: Boolean) {
        val session = laidOut ?: return
        val origin = jumps.lastOrNull() ?: return
        if (preview?.settling == true) clearPreview()
        if (preview == null && progress > 0f) {
            pace?.interrupt()
            stopFling()
            val destination = session.viewport.preview(origin, systemInsets.top)
            preview = JumpPreview(this, destination, fromLeft)
        }
        preview?.move(progress)
    }

    internal fun cancelBackPreview() {
        preview?.settle(committed = false) { clearPreview() }
    }

    private fun clearPreview() {
        val previous = preview ?: return
        preview = null
        previous.stop()
        pace?.interrupt()
        laidOut?.let(::prefetchFor)
        invalidate()
    }

    /** Returning to the scrubber dot cancels a drag. A real Back also marks the line and restores the controls. */
    internal fun goBack(anchor: Viewport.Anchor? = null): Boolean {
        val origin = jumps.lastOrNull() ?: return false
        pace?.interrupt(navigated = true)
        jumps = jumps.dropLast(1)
        fromSearch = origin.fromSearch
        stopFling()
        if (preview?.settling == true || anchor != null) clearPreview()
        val viewport = laidOut?.viewport
        if (viewport == null) {
            pending = origin
        } else {
            // Commit immediately. During the last part of the animation the second viewport draws the outgoing text.
            preview?.let { it.other.restore(viewport.anchor()) }
            if (anchor != null) viewport.restore(anchor) else viewport.restore(origin, systemInsets.top)
            scrolled()
        }
        if (anchor == null) {
            found.clear()
            markReadingLine()
            listener?.restoreControls(origin.controlsHidden)
            preview?.settle(committed = true) { clearPreview() }
        }
        listener?.onBackStackChanged(jumps.isNotEmpty())
        return true
    }

    /** The book on screen, or null before it's laid out. */
    fun shown(): Shown? {
        val session = session ?: return null
        if (session.cache.factory == null) return null
        // Past the book's last line, only the card that ends it shows: the reader is on that line.
        val first = session.viewport.lineBelow(systemInsets.top) ?: session.stream.size.minus(1).let { last ->
            val block = session.cache.get(last)
            session.stream.position(last, if (block.lineCount == 0) 0 else block.lineStart(block.lineCount - 1))
        }
        return Shown(first, session.viewport.lineBelow(height), endShown)
    }

    /** Whether the screen shows the end of the book: the finish card's message, at least. */
    val endShown: Boolean
        get() {
            val session = session ?: return false
            if (session.cache.factory == null) return false
            val bottom = session.viewport.hit(height - 1)
            val seenAt = session.cache.get(bottom.index).finish?.seenAt ?: return false
            return bottom.y >= seenAt
        }

    /** Where the finish card's button back to the library is on screen, or null when the card isn't. */
    internal fun finishButton(): Rect? {
        if (!endShown) return null
        val session = session ?: return null
        val last = session.stream.size - 1
        val button = session.cache.get(last).finish?.buttonBounds ?: return null
        button.offset(0, session.viewport.topOf(last))
        return button
    }

    /**
     * Marks the reader's line in the margin with the [ReentryMark], so a reader coming back sees
     * where they stopped. A book opened at a saved place is marked by [open].
     */
    fun markReadingLine() {
        val session = session ?: return
        if (session.cache.factory == null) {
            markOnLayout = true
            return
        }
        val position = Locators.resolve(session.stream.book, currentLocator() ?: return)
        val index = session.stream.indexAtOrAfter(position)
        mark.mark(index, if (session.stream.indexOf(position.chapter, position.block) == index) position.offset else 0)
    }

    /** The character at ([x], [y]) on screen. */
    fun positionAt(x: Float, y: Float): Position? {
        val session = session ?: return null
        if (session.cache.factory == null) return null
        val hit = session.viewport.hit(y.roundToInt())
        return session.stream.position(hit.index, session.cache.get(hit.index).offsetAt(x, hit.y))
    }

    /** Where the line holding [position] starts on screen, or null when it is outside the stream. */
    fun lineTopOf(position: Position): Int? {
        val session = session ?: return null
        if (session.cache.factory == null) return null
        val index = session.stream.indexOf(position.chapter, position.block) ?: return null
        val block = session.cache.get(index)
        if (block.lineCount == 0) return session.viewport.topOf(index)
        return session.viewport.topOf(index) + block.lineTop(block.lineOf(position.offset))
    }

    /** Highlights to draw behind the text, in stream order. */
    fun showHighlights(marks: List<Mark>) {
        selection.marks = marks
    }

    /** What is selected, or null. */
    val selected: TextRange? get() = selection.range

    fun clearSelection() {
        if (selection.range != null) selection.clear()
    }

    /**
     * Moves the text up, if it must, so the selection ends above row [y], the top of a sheet rising
     * over it, keeping [below] pixels under the handle the finger let go of for the actions there.
     */
    fun keepSelectionAbove(y: Int, below: Int) = selection.keepAbove(y, below)

    /** Where the selection's start and end handles are on screen, as the last frame drew them; null when one is off screen. */
    internal fun selectionHandles(): Pair<PointF?, PointF?> = selection.handleCenters()

    /** The middle of the character at [position] on screen, or null when it isn't selectable text. Only cheap near the screen. */
    internal fun centerOf(position: Position): PointF? {
        val session = session ?: return null
        if (session.cache.factory == null) return null
        val index = session.stream.indexOf(position.chapter, position.block) ?: return null
        val pieces = session.cache.get(index).pieces
        val start = pieces.caret(position.offset, end = false) ?: return null
        val end = pieces.caret(position.offset + 1, end = true) ?: return null
        val top = session.viewport.topOf(index)
        return PointF((start.x + end.x) / 2, top + (start.top + start.bottom) / 2f)
    }

    /** How wide [count] characters from [position] are drawn, or null when they aren't selectable text. Only cheap near the screen. */
    internal fun advanceOf(position: Position, count: Int): Float? {
        val session = session ?: return null
        if (session.cache.factory == null) return null
        val index = session.stream.indexOf(position.chapter, position.block) ?: return null
        val pieces = session.cache.get(index).pieces
        val start = pieces.caret(position.offset, end = false) ?: return null
        val end = pieces.caret(position.offset + count, end = true) ?: return null
        return abs(end.x - start.x)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = relayout()

    /**
     * Text scrolls under the system bars and the display cutout; they pad only the ends of the book
     * and set where the reader's line sits. The bars count even while hidden, so hiding them never
     * moves the text.
     */
    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        applyInsets(insets)
        return insets
    }

    /** A view added after the window dispatched its insets doesn't get them dispatched again, so it reads them. */
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        rootWindowInsets?.let(::applyInsets)
    }

    private fun applyInsets(insets: WindowInsets) {
        val bars = insets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
        val cutout = insets.getInsets(WindowInsets.Type.displayCutout())
        val combined = Insets.max(bars, cutout)
        if (combined != systemInsets) {
            systemInsets = combined
            relayout()
        }
    }

    override fun onDetachedFromWindow() {
        pace?.interrupt()
        removeCallbacks(saveWhenStill)
        stopFling()
        resetTouch()
        super.onDetachedFromWindow()
    }

    private fun resetTouch() {
        pinching = false
        dragging = false
        touchMoved = false
        activePointer = MotionEvent.INVALID_POINTER_ID
        topEdge.finish()
        bottomEdge.finish()
        velocityTracker?.recycle()
        velocityTracker = null
    }

    /** Lays the book out again for the current size, insets, text size, face and colors, keeping the reader's line in place. */
    private fun relayout() {
        pace?.interrupt()
        val session = session ?: return
        if (width == 0 || height == 0) return
        clearPreview()
        val previous = session.cache.factory
        val place = if (previous != null) session.viewport.readingPlace(previous.insets.top) else pending
        pending = null
        session.cache.configure(factory(session))
        session.viewport.resize(height, place, systemInsets.top)
        val fadeEnd = systemInsets.top.toFloat()
        val clear = colors.page and 0x00FFFFFF
        statusFade.shader = LinearGradient(0f, 0f, 0f, fadeEnd, intArrayOf(colors.page, colors.page, clear), floatArrayOf(0f, STATUS_FADE_SOLID, 1f), Shader.TileMode.CLAMP)
        if (markOnLayout) {
            markOnLayout = false
            markReadingLine()
        }
        scrolled()
    }

    private fun factory(session: Session): BlockFactory {
        val metrics = resources.displayMetrics
        val language = session.stream.book.metadata.language
        val typography = Typography(
            chosenSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, textSizeSp, metrics),
            density = metrics.density,
            locale = language?.let(Locale::forLanguageTag),
            colors = colors,
            fonts = fonts,
        )
        return BlockFactory(session.stream, typography, session.pictures, width, height, systemInsets, finish = session.finish)
    }

    override fun verifyDrawable(who: Drawable) = who === session?.finish?.button || super.verifyDrawable(who)

    // region Drawing

    override fun onDraw(canvas: Canvas) {
        val session = session ?: return
        if (session.cache.factory == null) return
        selection.beginFrame()
        found.beginFrame()
        val back = preview
        if (back != null) {
            back.draw(canvas, session.viewport, colors) { viewport ->
                drawBlocks(canvas, session, 0f, height.toFloat(), viewport)
            }
        } else if (pinching) {
            // The page as it was, scaled around the fingers, with the point first pinched following them.
            canvas.withTranslation(pinchX, pinchY) {
                scale(pinchScale, pinchScale)
                translate(-pinchStartX, -pinchStartY)
                drawBlocks(this, session, pinchStartY - pinchY / pinchScale, pinchStartY + (height - pinchY) / pinchScale)
            }
        } else {
            if (selection.magnifying) {
                selection.drawText(canvas) { drawBlocks(it, session, 0f, height.toFloat()) }
            } else {
                drawBlocks(canvas, session, 0f, height.toFloat())
            }
            selection.drawHandles(canvas)
        }
        drawEdges(canvas)
        if (systemInsets.top > 0 && statusBarShown > 0f) {
            val fadeHeight = systemInsets.top.toFloat()
            val offset = -(1f - statusBarShown) * fadeHeight
            canvas.withTranslation(0f, offset) {
                drawRect(0f, -offset, width.toFloat(), fadeHeight, statusFade)
            }
        }
        found.drawDim(canvas, width, height)
        selection.endFrame()
    }

    /** Draws the blocks that cross the band from [from] to [to], in unscaled screen pixels. */
    private fun drawBlocks(canvas: Canvas, session: Session, from: Float, to: Float, viewport: Viewport = session.viewport) {
        val cache = session.cache
        val factory = cache.factory ?: return
        var index = viewport.index
        var top = -viewport.offset
        while (top > from && index > 0) top -= cache.get(--index).height
        while (index < session.stream.size && top < to) {
            val block = cache.get(index)
            if (top + block.height > from) {
                selection.paintBehind(canvas, index, block, top.toFloat())
                if (viewport === session.viewport) found.paintBehind(canvas, index, block, top.toFloat(), colors)
                block.draw(canvas, top.toFloat())
                if (viewport === session.viewport && index == mark.index) mark.draw(canvas, block, top, factory, session.stream.book.metadata.direction == TextDirection.RTL)
            }
            top += block.height
            index++
        }
    }

    private fun drawEdges(canvas: Canvas) {
        if (!topEdge.isFinished) {
            topEdge.setSize(width, height)
            if (topEdge.draw(canvas)) postInvalidateOnAnimation()
        }
        if (!bottomEdge.isFinished) {
            canvas.withRotation(180f, width / 2f, height / 2f) {
                bottomEdge.setSize(width, height)
                if (bottomEdge.draw(this)) postInvalidateOnAnimation()
            }
        }
    }

    // endregion

    // region Scrolling

    /** Scrolls by [dy] pixels, positive toward the end. Returns how much the book really moved. */
    private fun scrollContent(dy: Int): Int {
        val session = session ?: return 0
        if (dy == 0 || session.cache.factory == null) return 0
        val used = session.viewport.scrollBy(dy)
        if (used != 0) {
            fromSearch = false
            clearPreview()
            scrolled()
        }
        return used
    }

    /**
     * Scrolls by [dy] pixels because the reader dragged or flung the text. The chrome and the
     * re-entry mark follow only these scrolls, not the text moving to keep a selection in sight.
     */
    private fun scrollByReader(dy: Int): Int {
        val used = scrollContent(dy)
        if (dy != 0 && session?.cache?.factory != null) {
            mark.scrolled(used, height)
            listener?.onScrolled(dy, used)
        }
        return used
    }

    private fun prefetchFor(session: Session) {
        // A fling lays out the way it is going, as far as it will travel, up to five screens.
        val flingAhead = if (scroller.isFinished) 0 else min(abs(scroller.finalY - scroller.currY), height * 5)
        val forward = scroller.isFinished || scroller.finalY >= scroller.currY
        session.cache.prefetch(
            session.viewport.index,
            ahead = height * 3 + if (forward) flingAhead else 0,
            behind = height * 2 + if (forward) 0 else flingAhead,
            evict = preview == null,
        )
    }

    /** Asks for the blocks around the new position and redraws. */
    private fun scrolled() {
        val session = session ?: return
        prefetchFor(session)
        invalidate()
        selection.moved()
        access.moved()
        listener?.onMoved()
        // A fling, scrub or series of jumps only needs the final line. Resolve it off the frame path.
        removeCallbacks(saveWhenStill)
        postDelayed(saveWhenStill, SAVE_DELAY_MS)
    }

    private fun fling(velocity: Int) {
        flingY = 0
        scroller.fling(0, 0, 0, velocity, 0, 0, -FLING_RANGE, FLING_RANGE)
        postOnAnimation(flingStep)
    }

    private fun stepFling() {
        if (!scroller.computeScrollOffset()) {
            touchEnded()
            return
        }
        val dy = scroller.currY - flingY
        flingY = scroller.currY
        val used = scrollByReader(dy)
        if (used != dy) {
            // The fling hit an end of the book: the edge stretches with what's left of its speed.
            val velocity = scroller.currVelocity.roundToInt()
            if (dy > 0) bottomEdge.onAbsorb(velocity) else topEdge.onAbsorb(velocity)
            scroller.abortAnimation()
            postInvalidateOnAnimation()
            touchEnded()
            return
        }
        postOnAnimation(flingStep)
    }

    /**
     * Stops a fling. Unless a finger [caught] it, and so carries the scroll on, the scroll has come
     * to rest.
     */
    private fun stopFling(caught: Boolean = false) {
        val flinging = !scroller.isFinished
        scroller.forceFinished(true)
        removeCallbacks(flingStep)
        if (flinging && !caught) {
            touchMoved = false
            listener?.onScrollEnded()
        }
    }

    /** A finger exploring the page with TalkBack on. */
    override fun dispatchHoverEvent(event: MotionEvent) = access.hover(event) || super.dispatchHoverEvent(event)

    @SuppressLint("ClickableViewAccessibility") // Taps call performClick from the gesture detector.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (session?.cache?.factory == null) return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            clearPreview()
            if (scroller.isFinished) {
                touchMoved = false
                pace?.touching()
            }
        }
        if (selection.onTouchEvent(event)) {
            // The selection has the finger: nothing scrolls or stretches under it.
            stopFling()
            if (!selection.dragging) endGesture()
            return true
        }
        val tracker = velocityTracker ?: VelocityTracker.obtain().also { velocityTracker = it }
        tracker.addMovement(event)
        scaleDetector.onTouchEvent(event)
        tapDetector.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                gestureStoppedFling = !scroller.isFinished
                gestureScaled = false
                stopFling(caught = true)
                activePointer = event.getPointerId(0)
                lastY = event.y
                // A finger on a stretched edge catches it, like any Android list.
                dragging = catchEdges(event.x)
                if (dragging || gestureStoppedFling) parent?.requestDisallowInterceptTouchEvent(true)
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                pace?.interrupt()
                touchMoved = false
                dragging = false
                releaseEdges()
            }

            MotionEvent.ACTION_MOVE -> {
                if (pinching || scaleDetector.isInProgress) return true
                val pointer = event.findPointerIndex(activePointer)
                if (pointer < 0) return true
                val y = event.getY(pointer)
                if (!dragging && abs(lastY - y) > touchSlop) {
                    dragging = true
                    lastY += if (y < lastY) -touchSlop.toFloat() else touchSlop.toFloat()
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (dragging) {
                    var dy = (lastY - y).toInt()
                    lastY -= dy
                    dy -= releaseEdges(dy, event.getX(pointer))
                    val used = scrollByReader(dy)
                    if (used != 0 && !gestureScaled) touchMoved = true
                    pullEdges(dy - used, event.getX(pointer))
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                // The lifted finger was the one scrolling: carry on with another, from where it is.
                val lifted = event.actionIndex
                if (event.getPointerId(lifted) == activePointer) {
                    val next = if (lifted == 0) 1 else 0
                    activePointer = event.getPointerId(next)
                    lastY = event.getY(next)
                    tracker.clear()
                }
            }

            MotionEvent.ACTION_UP -> {
                if (dragging && !gestureScaled) {
                    tracker.computeCurrentVelocity(1000, maxFling.toFloat())
                    val velocity = -tracker.getYVelocity(activePointer).roundToInt()
                    if (abs(velocity) > minFling && topEdge.distance == 0f && bottomEdge.distance == 0f) fling(velocity)
                }
                endGesture()
            }

            MotionEvent.ACTION_CANCEL -> {
                touchMoved = false
                pace?.interrupt()
                endGesture()
            }
        }
        return true
    }

    private fun touchEnded() {
        listener?.onScrollEnded()
        if (touchMoved) pace?.settled()
        touchMoved = false
    }

    private fun endGesture() {
        // Without a fling to carry it on, the scroll stops with the finger.
        val ended = activePointer != MotionEvent.INVALID_POINTER_ID && scroller.isFinished
        dragging = false
        activePointer = MotionEvent.INVALID_POINTER_ID
        if (ended) touchEnded()
        topEdge.onRelease()
        bottomEdge.onRelease()
        velocityTracker?.recycle()
        velocityTracker = null
        postInvalidateOnAnimation()
    }

    /** Stops a stretch that is animating back, so the finger holds it. Returns whether one was caught. */
    private fun catchEdges(x: Float): Boolean {
        var caught = false
        if (topEdge.distance != 0f) {
            topEdge.onPullDistance(0f, x / width)
            caught = true
        }
        if (bottomEdge.distance != 0f) {
            bottomEdge.onPullDistance(0f, 1 - x / width)
            caught = true
        }
        return caught
    }

    /** Stretches the edge the book ran into by [overscroll] pixels. */
    private fun pullEdges(overscroll: Int, x: Float) {
        if (overscroll == 0) return
        if (overscroll < 0) topEdge.onPullDistance(-overscroll / height.toFloat(), x / width)
        else bottomEdge.onPullDistance(overscroll / height.toFloat(), 1 - x / width)
        postInvalidateOnAnimation()
    }

    /** Moving back from a stretched edge first undoes the stretch. Returns the pixels that took. */
    private fun releaseEdges(dy: Int, x: Float): Int {
        val pull = dy / height.toFloat()
        val consumed = when {
            topEdge.distance != 0f -> -topEdge.onPullDistance(-pull, x / width).also { if (topEdge.distance == 0f) topEdge.onRelease() }
            bottomEdge.distance != 0f -> bottomEdge.onPullDistance(pull, 1 - x / width).also { if (bottomEdge.distance == 0f) bottomEdge.onRelease() }
            else -> 0f
        }
        val pixels = (consumed * height).roundToInt()
        if (pixels != 0) postInvalidateOnAnimation()
        return pixels
    }

    private fun releaseEdges() {
        topEdge.onRelease()
        bottomEdge.onRelease()
    }

    // endregion

    // region Pinch

    /** Lays the text out at the new size, with the line that was under the fingers where the pinch left it. */
    private fun finishPinch() {
        val session = session
        pinching = false
        pace?.interrupt()
        if (session == null || session.cache.factory == null) return
        val size = (textSizeSp * pinchScale).coerceIn(MIN_TEXT_SIZE, MAX_TEXT_SIZE)
        if (abs(size - textSizeSp) < 0.1f) {
            selection.moved()
            invalidate()
            return
        }
        val viewport = session.viewport
        val hit = viewport.hit(pinchStartY.roundToInt())
        val before = session.cache.get(hit.index)
        val offset = before.offsetAt(pinchStartX, hit.y)
        val oldCenter = viewport.topOf(hit.index) + if (before.lineCount == 0) 0 else before.lineOf(offset).let { (before.lineTop(it) + before.lineBottom(it)) / 2 }
        // Where the scaled page showed that line when the fingers lifted.
        val shownAt = ((oldCenter - pinchStartY) * pinchScale + pinchY).roundToInt()

        fromSearch = false
        textSizeSp = size
        session.cache.configure(factory(session))
        val after = session.cache.get(hit.index)
        val newCenter = if (after.lineCount == 0) 0 else after.lineOf(offset).let { (after.lineTop(it) + after.lineBottom(it)) / 2 }
        viewport.place(hit.index, newCenter, shownAt)
        scrolled()
        listener?.onTextSizeChanged(size)
    }

    // endregion

    private fun tap(x: Float, y: Float): Boolean {
        val session = session ?: return false
        if (selection.range != null) {
            selection.clear()
            return true
        }
        val hit = session.viewport.hit(y.roundToInt())
        val tap = session.cache.get(hit.index).tap(x, hit.y, tapSlop)
        if (tap != null) perform(tap, hit.index) else if (!selection.selectMarkAt(x, y, tapSlop)) listener?.onTextTapped()
        return true
    }

    /** Does what a tap on block [index] reaching [tap] does: follows a link, opens a note or a picture, or leaves the finished book. */
    private fun perform(tap: Tap, index: Int) {
        val session = session ?: return
        when (tap) {
            is Tap.Jump -> follow(session, tap.range, note = false, index)
            is Tap.Note -> follow(session, tap.range, note = true, index)
            is Tap.Web -> listener?.onExternalLink(tap.url)
            is Tap.Picture -> listener?.onPicture(OpenPicture(Viewable.Pixels(tap.picture), tap.alt, inWindow(tap.bounds, session.viewport.topOf(index))))
            is Tap.Table -> {
                val wide = checkNotNull(session.cache.factory).drawWide(index, tap.table)
                listener?.onPicture(OpenPicture(Viewable.Drawing(wide), tap.table.plainText(), inWindow(tap.bounds, session.viewport.topOf(index))))
            }
            is Tap.Formula -> {
                val drawing = checkNotNull(session.cache.factory).drawFormula(tap.formula)
                listener?.onPicture(OpenPicture(Viewable.Drawing(drawing), tap.alt, inWindow(tap.bounds, session.viewport.topOf(index))))
            }
            is Tap.Library -> {
                session.finish.press(tap.x, tap.y)
                listener?.onLibrary()
            }
        }
    }

    /** TalkBack followed a link it found in the text. */
    override fun follow(link: LinkSpan) = perform(link.tap, link.block)

    /** [bounds] in a block whose top is [top] on screen, moved into the window. */
    private fun inWindow(bounds: RectF, top: Int): RectF {
        val location = IntArray(2)
        getLocationInWindow(location)
        return RectF(bounds).apply { offset(location[0].toFloat(), (location[1] + top).toFloat()) }
    }

    /** Follows a link from stream block [from] to [target]: to a place in the text, with back returning, or to what a sheet shows. */
    private fun follow(session: Session, target: BlockRange, note: Boolean, from: Int) {
        val excerpt = session.stream.excerptFor(target, note, session.stream.source(from))
        if (excerpt != null) listener?.onExcerpt(excerpt) else jumpTo(Position(target.chapter, target.start))
    }

    companion object {
        const val DEFAULT_TEXT_SIZE = 18f
        const val MIN_TEXT_SIZE = 12f
        const val MAX_TEXT_SIZE = 40f
        private const val SAVE_DELAY_MS = 400L
        private const val FLING_RANGE = Int.MAX_VALUE / 2

        /** The status-bar fade is solid this far down the bar, behind the clock and icons, then fades into the page. */
        private const val STATUS_FADE_SOLID = 0.7f
    }
}
