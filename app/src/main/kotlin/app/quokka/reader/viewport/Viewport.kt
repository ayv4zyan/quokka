package app.quokka.reader.viewport

import app.quokka.engine.position.Locator
import app.quokka.engine.position.Locators
import app.quokka.engine.position.Position
import app.quokka.engine.position.ReadingStream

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
class Viewport(val stream: ReadingStream, private val blocks: BlockSource) {
    var index = 0
        private set
    var offset = 0
        private set

    /**
     * The place [restore] or [show] put the reader at, kept until they scroll. Laying the book out
     * again (a rotation, a new font) restores this rather than the line now at the top, whose start
     * may be a little earlier; otherwise each relayout would drift back a line.
     */
    private var held: Locator? = null

    /** A short-lived snapshot within one layout, including a partly visible first line. */
    internal data class Anchor(val index: Int, val offset: Int, val held: Locator?)

    internal fun anchor() = Anchor(index, offset, held)

    internal fun restore(anchor: Anchor) {
        place(anchor.index, anchor.offset, 0)
        held = anchor.held
    }

    /** Height of the screen in pixels. */
    var height = 0
        set(value) {
            field = value
            clamp()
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
    fun locator(readingTop: Int): Locator {
        held?.let { return it }
        var i = index
        var top = -offset
        var fallback: Position? = null
        while (i <= last && top < height) {
            val block = blocks.geometry(i)
            for (line in 0 until block.lineCount) {
                if (top + block.lineTop(line) >= readingTop) return Locators.locate(stream.book, stream.position(i, block.lineStart(line)))
                fallback = stream.position(i, block.lineStart(line))
            }
            top += block.height
            i++
        }
        // Nothing starts below readingTop on this screen (a tall picture fills it): the line it shows.
        return Locators.locate(stream.book, fallback ?: stream.position(index))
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
    fun restore(locator: Locator, readingTop: Int) {
        show(Locators.resolve(stream.book, locator), readingTop)
        held = locator
    }

    /** Puts the line holding [position] at [readingTop]. The book's very first line shows the book from its top. */
    fun show(position: Position, readingTop: Int) {
        val target = stream.indexAtOrAfter(position)
        val block = blocks.geometry(target)
        val line = if (block.lineCount == 0) -1 else block.lineOf(if (target == stream.indexOf(position.chapter, position.block)) position.offset else 0)
        when {
            line < 0 -> place(target, 0, readingTop)
            target == 0 && line == 0 -> place(0, 0, 0)
            else -> place(target, block.lineTop(line), readingTop)
        }
        held = Locators.locate(stream.book, if (line < 0) stream.position(target) else stream.position(target, block.lineStart(line)))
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
