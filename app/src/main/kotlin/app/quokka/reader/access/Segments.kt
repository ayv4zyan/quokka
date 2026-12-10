package app.quokka.reader.access

import java.text.BreakIterator
import java.util.Locale

/** Characters [start] up to [end] of a text. */
data class Segment(val start: Int, val end: Int)

/** How far one step of TalkBack's reading controls moves through text. */
enum class Granularity { CHARACTER, WORD, LINE, PARAGRAPH }

/**
 * The characters, words, lines and paragraphs of [text], for TalkBack to move through. Lines
 * start at [lineStarts], as the text is laid out. A step from a place inside a segment covers the
 * rest of it, so moving on by words after moving by characters finishes the word first.
 */
class Segments(private val text: String, private val locale: Locale, private val lineStarts: IntArray) {
    private val cache = HashMap<Granularity, List<Segment>>()

    /** The segment after [offset], from [offset] at the earliest; null at the end. */
    fun following(granularity: Granularity, offset: Int): Segment? {
        val next = of(granularity).firstOrNull { it.end > offset } ?: return null
        return Segment(maxOf(next.start, offset), next.end)
    }

    /** The segment before [offset], up to [offset] at the latest; null at the start. */
    fun preceding(granularity: Granularity, offset: Int): Segment? {
        val previous = of(granularity).lastOrNull { it.start < offset } ?: return null
        return Segment(previous.start, minOf(previous.end, offset))
    }

    /** The segment [offset] is in or at the end of, as the word a cursor rests on; null between segments. */
    fun at(granularity: Granularity, offset: Int): Segment? = of(granularity).firstOrNull { offset in it.start..it.end }

    private fun of(granularity: Granularity) = cache.getOrPut(granularity) {
        when (granularity) {
            Granularity.CHARACTER -> broken(BreakIterator.getCharacterInstance(locale)) { true }
            Granularity.WORD -> broken(BreakIterator.getWordInstance(locale), ::hasLetterOrDigit)
            Granularity.LINE -> (lineStarts.indices).map { i -> Segment(lineStarts[i], lineStarts.getOrElse(i + 1) { text.length }) }
                .filter { it.end > it.start }
            Granularity.PARAGRAPH -> paragraphs()
        }
    }

    private fun broken(breaker: BreakIterator, keep: (Segment) -> Boolean): List<Segment> {
        breaker.setText(text)
        val segments = ArrayList<Segment>()
        var start = breaker.first()
        var end = breaker.next()
        while (end != BreakIterator.DONE) {
            Segment(start, end).takeIf(keep)?.let(segments::add)
            start = end
            end = breaker.next()
        }
        return segments
    }

    /** Runs of text between line breaks, without the breaks and without empty runs. */
    private fun paragraphs(): List<Segment> {
        val segments = ArrayList<Segment>()
        var start = 0
        for (i in 0..text.length) {
            if (i == text.length || text[i] == '\n') {
                if (text.substring(start, i).isNotBlank()) segments += Segment(start, i)
                start = i + 1
            }
        }
        return segments
    }

    private fun hasLetterOrDigit(segment: Segment): Boolean {
        var i = segment.start
        while (i < segment.end) {
            val codePoint = text.codePointAt(i)
            if (Character.isLetterOrDigit(codePoint)) return true
            i += Character.charCount(codePoint)
        }
        return false
    }
}
