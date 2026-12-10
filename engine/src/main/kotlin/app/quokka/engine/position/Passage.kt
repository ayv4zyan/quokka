package app.quokka.engine.position

import app.quokka.engine.model.Block
import app.quokka.engine.model.BlockRange
import app.quokka.engine.model.Book

/**
 * Blocks shown one after another, addressed by index from 0: the reading stream, or an
 * [Excerpt] that a sheet shows over it. Layout and selection work the same on either.
 */
interface Passage {
    val book: Book

    val size: Int

    fun block(index: Int): Block

    /** The book chapter that block [index] belongs to. */
    fun chapter(index: Int): Int

    /** True for the first block of a chapter other than the passage's first one. */
    fun startsChapter(index: Int): Boolean

    /** Where block [index] is in the book. */
    fun source(index: Int): BlockRange
}
