package app.quokka.engine.position

import app.quokka.engine.model.Block
import app.quokka.engine.model.BlockRange
import app.quokka.engine.model.Book

/**
 * What the reader scrolls through: the blocks of every linear chapter, in order, as one sequence.
 * A stream index addresses one block. Non-linear chapters are not in the stream; only links
 * reach them.
 *
 * A book that marks every chapter non-linear would have nothing to scroll, so then every chapter
 * is in the stream.
 */
class ReadingStream(override val book: Book) : Passage {
    /** Book chapter index of each chapter in the stream, in reading order. */
    private val chapters: IntArray

    /** Stream segment for each book chapter index, or -1 when that chapter isn't in the stream. */
    private val segmentOf: IntArray

    /** Stream index of each stream chapter's first block, plus the stream size at the end. */
    private val starts: IntArray

    init {
        val linear = book.chapters.filter { it.linear }.ifEmpty { book.chapters }
        chapters = IntArray(linear.size) { linear[it].index }
        segmentOf = IntArray(book.chapters.size) { -1 }.also { for (i in chapters.indices) it[chapters[i]] = i }
        starts = IntArray(linear.size + 1)
        for (i in linear.indices) starts[i + 1] = starts[i] + linear[i].blocks.size
    }

    override val size: Int get() = starts.last()

    override fun block(index: Int): Block {
        val segment = segment(index)
        return book.chapters[chapters[segment]].blocks[index - starts[segment]]
    }

    override fun chapter(index: Int): Int = chapters[segment(index)]

    override fun startsChapter(index: Int): Boolean = index > 0 && starts[segment(index)] == index

    override fun source(index: Int): BlockRange {
        val position = position(index)
        return BlockRange(position.chapter, position.block, position.block + 1)
    }

    /** The engine position of character [offset] in stream block [index]. */
    fun position(index: Int, offset: Int = 0): Position {
        val segment = segment(index)
        return Position(chapters[segment], index - starts[segment], offset)
    }

    /** The stream index of block [block] in chapter [chapter], or null when that chapter isn't in the stream. */
    fun indexOf(chapter: Int, block: Int): Int? {
        if (chapter !in segmentOf.indices) return null
        val segment = segmentOf[chapter]
        if (segment < 0) return null
        val count = starts[segment + 1] - starts[segment]
        return starts[segment] + block.coerceIn(0, count - 1)
    }

    /**
     * The stream index for [position]. A position in a chapter outside the stream lands on the
     * first block of the next chapter in the stream, or on the last block when none follows.
     */
    fun indexAtOrAfter(position: Position): Int {
        indexOf(position.chapter, position.block)?.let { return it }
        val insertion = chapters.binarySearch(position.chapter).let { if (it >= 0) it else -it - 1 }
        return if (insertion >= chapters.size) size - 1 else starts[insertion]
    }

    internal inline fun forEachBlock(action: (index: Int, chapter: Int, blockIndex: Int, block: Block) -> Unit) {
        var index = 0
        for (segment in chapters.indices) {
            val chapterIndex = chapters[segment]
            val blocks = book.chapters[chapterIndex].blocks
            for (blockIndex in blocks.indices) {
                action(index++, chapterIndex, blockIndex, blocks[blockIndex])
            }
        }
    }

    private fun segment(index: Int): Int {
        require(index in 0 until size) { "Stream index $index outside 0 until $size" }
        var low = 0
        var high = chapters.size - 1
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            if (starts[mid] <= index) low = mid else high = mid - 1
        }
        return low
    }
}
