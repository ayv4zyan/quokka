package app.quokka.reader.viewport

import app.quokka.engine.position.Locator
import app.quokka.engine.position.Locators
import app.quokka.engine.position.Position
import app.quokka.engine.position.ReadingStream

/**
 * A durable position and the distance in pixels from the reading area's top to its line.
 * Older library entries have only the locator. A negative offset can be inside a tall picture.
 */
data class ReadingPlace(
    val locator: Locator,
    val lineOffset: Int? = null,
    /** Automatic resume leaves the text uncovered if the reader hid the controls. */
    val controlsHidden: Boolean = false,
    /** Another search result from here shares the same step Back until the reader scrolls. */
    val fromSearch: Boolean = false,
)

/** The current screen and the places Back can return to, oldest first. */
data class ReadingState(val place: ReadingPlace, val returns: List<ReadingPlace> = emptyList())

/** What the viewport needs to know about one laid-out block. All values are in pixels from the block's top. */
interface BlockGeometry {
    /** Height of the block, including the space around it. */
    val height: Int

    /** Lines the reader can be placed at. Zero for a block with nothing to read. */
    val lineCount: Int

    fun lineTop(line: Int): Int

    fun lineBottom(line: Int): Int

    /** Where [line] starts, as a character offset in the block's plain text. */
    fun lineStart(line: Int): Int

    /** The line that holds character [offset]. */
    fun lineOf(offset: Int): Int
}

fun interface BlockSource {
    fun geometry(index: Int): BlockGeometry
}

/**
 * Which part of the reading stream is on screen.
 *
 * The position is an anchor: the top of the screen is [offset] pixels below the top of stream
 * block [index]. It is never a pixel position in the whole book, so only the heights of blocks on
 * screen are ever needed, and nothing on screen moves when a block elsewhere is measured.
 *
 * Every method keeps the anchor inside the book: the first block's top never comes below the top
 * of the screen, and the last block's bottom never comes above the bottom.
 */
class Viewport private constructor(val stream: ReadingStream, private val blocks: BlockSource, initialHeight: Int) {
    constructor(stream: ReadingStream, blocks: BlockSource) : this(stream, blocks, 0)

    var index = 0
        private set
    var offset = 0
        private set

    /**
     * The place [restore] or [show] put the reader at, kept until they scroll. Laying the book out
     * again (a rotation, a new font) restores this rather than the line now at the top, whose start
     * may be a little earlier; otherwise each relayout would drift back a line.
     */
    private var held: ReadingPlace? = null

    /** Shares measured blocks. The first layout of a preview starts directly at the destination. */
    internal fun preview(place: ReadingPlace, readingTop: Int) =
        Viewport(stream, blocks, height).apply { restore(place, readingTop) }

    /** A short-lived snapshot within one layout, including a partly visible first line. */
    internal data class Anchor(val index: Int, val offset: Int, val held: ReadingPlace?)

    internal fun anchor() = Anchor(index, offset, held)

    internal fun restore(anchor: Anchor) {
        place(anchor.index, anchor.offset, 0)
        held = anchor.held
    }

    private var _height = initialHeight

    /** Height of the screen in pixels. */
    var height: Int
        get() = _height
        set(value) {
            _height = value
            clamp()
        }

    /** Updates [height] and immediately restores [place], avoiding a throwaway clamp at the old position. */
    internal fun resize(height: Int, place: ReadingPlace?, readingTop: Int) {
        _height = height
        if (place != null) restore(place, readingTop) else clamp()
    }

    private val last get() = stream.size - 1

    private fun height(index: Int) = blocks.geometry(index).height

    /** Scrolls by [dy] pixels, positive toward the end of the book. Returns how much of [dy] was used. */
    fun scrollBy(dy: Int): Int {
        val oldIndex = index
        val oldOffset = offset
        offset += dy
        normalize()
        clamp()
        val moved = distance(oldIndex, oldOffset)
        if (moved != 0) held = null
        return moved
    }

    /** Scrolls so that the point [yInBlock] pixels into block [index] is [viewY] pixels below the top of the screen. */
    fun place(index: Int, yInBlock: Int, viewY: Int) {
        held = null
        this.index = index.coerceIn(0, last)
        offset = yInBlock - viewY
        normalize()
        clamp()
    }

    /** Pixels from the top of the screen to the top of block [target]; negative above the screen. */
    fun topOf(target: Int): Int {
        var i = index
        var top = -offset
        while (i < target) top += height(i++)
        while (i > target) top -= height(--i)
        return top
    }

    /** The block under [viewY], which may be off screen, and the y inside it. */
    fun hit(viewY: Int): Hit {
        var i = index
        var top = -offset
        while (viewY < top && i > 0) top -= height(--i)
        while (viewY >= top + height(i) && i < last) top += height(i++)
        return Hit(i, viewY - top)
    }

    /**
     * Where the reader is: the start of the first line whose top is at or below [readingTop],
     * which is the first line not hidden behind the status bar.
     */
    fun locator(readingTop: Int): Locator = readingPlace(readingTop).locator

    fun readingPlace(readingTop: Int): ReadingPlace {
        held?.let { return it }
        var i = index
        var top = -offset
        // If a tall picture fills the screen, keep the last line above the bars and its negative offset.
        var target = index
        var start = 0
        var lineTop = top
        scan@ while (i <= last && top < height) {
            val block = blocks.geometry(i)
            for (line in 0 until block.lineCount) {
                val y = top + block.lineTop(line)
                if (y >= height) break@scan
                target = i
                start = block.lineStart(line)
                lineTop = y
                if (y >= readingTop) break@scan
            }
            top += block.height
            i++
        }
        return ReadingPlace(Locators.locate(stream.book, stream.position(target, start)), lineTop - readingTop)
    }

    /**
     * The start of the first line whose top is at or below [viewY], which may be below the screen;
     * null when the book ends above [viewY].
     */
    fun lineBelow(viewY: Int): Position? {
        var i = index
        var top = -offset
        while (i <= last) {
            val block = blocks.geometry(i)
            if (top + block.height > viewY) {
                for (line in 0 until block.lineCount) if (top + block.lineTop(line) >= viewY) return stream.position(i, block.lineStart(line))
            }
            top += block.height
            i++
        }
        return null
    }

    /** Puts the line [locator] points at at [readingTop], finding its place even if the book was converted again. */
    fun restore(locator: Locator, readingTop: Int) = restore(ReadingPlace(locator), readingTop)

    /** Resolve the same character after reflow, even when the new line starts a few words earlier. */
    fun restore(saved: ReadingPlace, readingTop: Int) {
        show(Locators.resolve(stream.book, saved.locator), readingTop, saved)
    }

    /** A fresh jump puts its line at the reading top. The first line shows the book from its start. */
    fun show(position: Position, readingTop: Int) = show(position, readingTop, null)

    private fun show(position: Position, readingTop: Int, saved: ReadingPlace?) {
        val target = stream.indexAtOrAfter(position)
        val block = blocks.geometry(target)
        val line = if (block.lineCount == 0) -1 else block.lineOf(if (target == stream.indexOf(position.chapter, position.block)) position.offset else 0)
        val lineTop = if (line < 0) 0 else block.lineTop(line)
        // Ignore an offset that would put the line below a shorter window or a smaller picture entirely above it.
        val distance = saved?.lineOffset?.takeIf { it < height - readingTop && it > lineTop - block.height - readingTop }
        val y = when {
            distance != null -> readingTop + distance
            target == 0 && line == 0 -> lineTop
            else -> readingTop
        }
        place(target, lineTop, y)
        val locator = saved?.locator ?: Locators.locate(stream.book, stream.position(target, if (line < 0) 0 else block.lineStart(line)))
        held = ReadingPlace(locator, topOf(target) + lineTop - readingTop)
    }

    /** Re-applies the limits after block heights or the screen height changed. */
    fun clamp() {
        if (stream.size == 0) return
        if (index == 0 && offset < 0) offset = 0
        if (height <= 0) return
        // Content from the top of the screen down, measured only as far as one screen.
        var below = -offset
        var i = index
        while (i <= last && below < height) below += height(i++)
        if (below < height) {
            offset -= height - below
            normalize()
            if (index == 0 && offset < 0) offset = 0
        }
    }

    /** Moves the anchor to the block that really holds the top of the screen. */
    private fun normalize() {
        while (offset < 0 && index > 0) offset += height(--index)
        while (index < last && offset >= height(index)) offset -= height(index++)
    }

    private fun distance(fromIndex: Int, fromOffset: Int): Int {
        var d = offset - fromOffset
        var i = fromIndex
        while (i < index) d += height(i++)
        while (i > index) d -= height(--i)
        return d
    }

    data class Hit(val index: Int, val y: Int)
}
