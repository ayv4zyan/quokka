package app.quokka.reader.chrome

import app.quokka.engine.position.Contents
import app.quokka.engine.position.Contents.Section
import app.quokka.engine.position.Position
import app.quokka.engine.position.ReadingStream
import app.quokka.engine.position.WordIndex
import kotlin.math.abs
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
            wordsLeftInBook = words.total - above,
            above = above,
            below = if (next == null) 0 else words.total - words.before(next),
        )
    }

    /** The section of [Contents.sections] that holds [position]. */
    fun sectionOf(position: Position): Int = contents.sectionAt(stream.indexAtOrAfter(position))

    /** Where to go when the handle is dragged to [handle], from a screen like [place]: the inverse of [Place.handle]. */
    fun at(handle: Float, place: Place): Position = words.start((handle.coerceIn(0f, 1f) * (place.above + place.below)).roundToInt())

    /**
     * Where each section starts on the handle's track, from a screen like [place]: the handle that
     * [at] takes to the section's first words. In order, since sections are; a section that starts
     * on the book's last screen marks the end.
     */
    fun marks(place: Place): FloatArray {
        val offScreen = place.above + place.below
        return FloatArray(contents.sections.size) { section ->
            if (offScreen == 0) 0f else (words.before(contents.sections[section].start).toFloat() / offScreen).coerceIn(0f, 1f)
        }
    }

    /** The first line of section [section] of [Contents.sections]. */
    fun startOf(section: Int): Position = stream.position(contents.sections[section].start)

    /** Whether each section of [Contents.sections] begins one of the book's parts, as [Contents.Entry.part] says. */
    val parts = BooleanArray(contents.sections.size).also { parts ->
        for (entry in contents.outline) if (entry.part) parts[entry.section] = true
    }
}

/**
 * Which of [marks], from [Progress.marks], the track draws: those at least [gap] from the drawn
 * marks around them, so a long book's hundreds of chapters never run together. The marks of
 * sections that begin parts, where [parts] is true, go first, so every part shows that has room;
 * a chapter's mark shows where there is room between them. The handle snaps to every mark, drawn
 * or not.
 */
fun drawn(marks: FloatArray, parts: BooleanArray, gap: Float): BooleanArray {
    val drawn = BooleanArray(marks.size)
    var last = Float.NEGATIVE_INFINITY
    for (section in marks.indices) {
        if (parts[section] && marks[section] - last >= gap) {
            drawn[section] = true
            last = marks[section]
        }
    }
    last = Float.NEGATIVE_INFINITY
    // The first drawn part after the section; only parts are drawn ahead of it yet.
    var next = 0
    for (section in marks.indices) {
        if (drawn[section]) {
            last = marks[section]
            continue
        }
        while (next < marks.size && (next <= section || !drawn[next])) next++
        val after = if (next < marks.size) marks[next] else Float.POSITIVE_INFINITY
        if (marks[section] - last >= gap && after - marks[section] >= gap) {
            drawn[section] = true
            last = marks[section]
        }
    }
    return drawn
}

/**
 * The section whose mark in [marks], from [Progress.marks], is nearest the handle at [handle] and
 * no farther from it than [within], or null when none is. Of sections marked at one place, the
 * first, since its start comes first in the book.
 */
fun snap(marks: FloatArray, handle: Float, within: Float): Int? {
    // The first mark at or after the handle; the nearest is it or the one before it.
    var low = 0
    var high = marks.size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (marks[mid] < handle) low = mid + 1 else high = mid
    }
    var nearest = when {
        low == marks.size -> low - 1
        low > 0 && handle - marks[low - 1] <= marks[low] - handle -> low - 1
        else -> low
    }
    if (nearest < 0 || abs(marks[nearest] - handle) > within) return null
    while (nearest > 0 && marks[nearest - 1] == marks[nearest]) nearest--
    return nearest
}

data class Place(
    /** The section of [Contents.sections] that holds the reader's line. */
    val section: Int,
    /** Words from the reader's line to the end of the section, and to the end of the book. */
    val wordsLeft: Int,
    val wordsLeftInBook: Int,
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
