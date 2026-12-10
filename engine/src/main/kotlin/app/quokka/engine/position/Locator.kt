package app.quokka.engine.position

import app.quokka.engine.model.Book
import kotlinx.serialization.Serializable
import kotlin.math.abs

/** An exact place in a book's reading stream: a character inside a block. */
@Serializable
data class Position(val chapter: Int, val block: Int, val offset: Int = 0)

/**
 * A position that survives change. The numbers make it fast; the quoted text around it lets it
 * find its place again after the book is converted by a newer engine, or (in the second release)
 * on another device. It never depends on font, text size or screen.
 */
@Serializable
data class Locator(
    val position: Position,
    /** Up to [Locators.CONTEXT] characters before the position, in the same block. */
    val before: String,
    /** Up to [Locators.CONTEXT] characters from the position on, in the same block. */
    val after: String,
)

object Locators {
    const val CONTEXT = 32

    /** Text quotes shorter than this are too ambiguous to search the whole book for. */
    private const val MIN_SEARCH = 8

    fun locate(book: Book, position: Position): Locator {
        val clamped = clamp(book, position)
        val text = blockText(book, clamped)
        val offset = clamped.offset
        return Locator(
            position = clamped,
            before = text.substring((offset - CONTEXT).coerceAtLeast(0), offset),
            after = text.substring(offset, (offset + CONTEXT).coerceAtMost(text.length)),
        )
    }

    /** Finds where [locator] points in [book], even if the book's blocks changed since it was made. */
    fun resolve(book: Book, locator: Locator): Position {
        val position = locator.position
        if (matches(book, position, locator)) return position
        if (locator.before.isEmpty() && locator.after.isEmpty()) return clamp(book, position)

        search(book, position, locator.before + locator.after, locator.before.length)?.let { return it }
        if (locator.after.length >= MIN_SEARCH) search(book, position, locator.after, 0)?.let { return it }
        if (locator.before.length >= MIN_SEARCH) search(book, position, locator.before, locator.before.length)?.let { return it }
        return clamp(book, position)
    }

    private fun matches(book: Book, position: Position, locator: Locator): Boolean {
        val chapter = book.chapters.getOrNull(position.chapter) ?: return false
        val block = chapter.blocks.getOrNull(position.block) ?: return false
        val text = block.plainText()
        val offset = position.offset
        if (offset !in 0..text.length) return false
        val start = offset - locator.before.length
        val end = offset + locator.after.length
        if (start < 0 || end > text.length) return false
        return text.regionMatches(start, locator.before, 0, locator.before.length) &&
            text.regionMatches(offset, locator.after, 0, locator.after.length)
    }

    /** Searches nearest chapters first, so a repeated phrase resolves to the closest copy. */
    private fun search(book: Book, near: Position, quote: String, shift: Int): Position? {
        if (quote.length < MIN_SEARCH) return null
        val chapterOrder = book.chapters.indices.sortedBy { abs(it - near.chapter) }
        for (chapterIndex in chapterOrder) {
            val blocks = book.chapters[chapterIndex].blocks
            var best: Position? = null
            var bestDistance = Int.MAX_VALUE
            for ((blockIndex, block) in blocks.withIndex()) {
                val text = block.plainText()
                var found = text.indexOf(quote)
                while (found >= 0) {
                    val distance = if (chapterIndex == near.chapter) abs(blockIndex - near.block) else blockIndex
                    if (distance < bestDistance) {
                        bestDistance = distance
                        best = Position(chapterIndex, blockIndex, found + shift)
                    }
                    found = text.indexOf(quote, found + 1)
                }
            }
            if (best != null) return best
        }
        return null
    }

    fun clamp(book: Book, position: Position): Position {
        val chapterIndex = position.chapter.coerceIn(0, book.chapters.size - 1)
        val chapter = book.chapters[chapterIndex]
        val blockIndex = position.block.coerceIn(0, chapter.blocks.size - 1)
        val length = chapter.blocks[blockIndex].plainText().length
        return Position(chapterIndex, blockIndex, position.offset.coerceIn(0, length))
    }

    private fun blockText(book: Book, position: Position) = book.chapters[position.chapter].blocks[position.block].plainText()
}
