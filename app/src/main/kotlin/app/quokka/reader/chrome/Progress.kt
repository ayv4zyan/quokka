package app.quokka.reader.chrome

import app.quokka.engine.position.Contents
import app.quokka.engine.position.Contents.Section
import app.quokka.engine.position.Position
import app.quokka.engine.position.ReadingStream
import app.quokka.engine.position.WordIndex
import kotlin.math.roundToInt

/** Where the screen is in the book, measured in words, which don't depend on layout. */
class Progress(private val stream: ReadingStream, private val words: WordIndex, val contents: Contents) {
    /**
     * The place of a screen that starts at the reader's line [first] and ends before [next], the
     * first line below the screen, which is null when the book ends on screen.
     */
    fun of(first: Position, next: Position?): Place {
        val above = words.before(first)
        val section = sectionOf(first)
        return Place(
            section = section,
            wordsLeft = words.before(contents.sections[section].end) - above,
            above = above,
            below = if (next == null) 0 else words.total - words.before(next),
        )
    }

    /** The section of [Contents.sections] that holds [position]. */
    fun sectionOf(position: Position): Int = contents.sectionAt(stream.indexAtOrAfter(position))

    /** Where to go when the handle is dragged to [handle], from a screen like [place]: the inverse of [Place.handle]. */
    fun at(handle: Float, place: Place): Position = words.start((handle.coerceIn(0f, 1f) * (place.above + place.below)).roundToInt())
}

data class Place(
    /** The section of [Contents.sections] that holds the reader's line. */
    val section: Int,
    /** Words from the reader's line to the end of the section. */
    val wordsLeft: Int,
    /** Words above the screen and below it. */
    val above: Int,
    val below: Int,
) {
    /**
     * Where the scrubber's handle sits, from 0 at the start of the book to 1 at its end: the share
     * of the words off screen that are above it. The screen's own words count for neither side,
     * so the handle reaches both ends exactly, however short the book.
     */
    val handle: Float get() = if (above + below == 0) 0f else above.toFloat() / (above + below)
}

/** The section's title after its part's, as "BOOK ONE: 1805 · CHAPTER I", where War and Peace has seventeen chapters I. */
val Section.label: String get() = parent?.let { "$it \u00B7 $title" } ?: title
