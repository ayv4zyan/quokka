package app.quokka.reader.search

import app.quokka.engine.model.BlockRange
import app.quokka.engine.model.Stream
import app.quokka.engine.position.Excerpt
import app.quokka.engine.position.ReadingStream
import app.quokka.engine.search.Match
import app.quokka.engine.search.Pattern
import app.quokka.engine.search.Place
import app.quokka.reader.selection.TextPoint
import app.quokka.reader.selection.TextRange

/** Where a search result takes the reader. */
sealed interface Destination {
    /** The match at [range] in the text. */
    class InText(val range: TextRange) : Destination

    /**
     * A note or a document outside the reading order, open in the note sheet at [found], the match
     * in [excerpt]. Going there first takes the text to [reference], where the text refers to the
     * note, when it does.
     */
    class InSheet(val excerpt: Excerpt, val found: TextRange?, val reference: TextPoint?) : Destination

    companion object {
        /** Where [match], found by searching for [query] in [stream]'s book, takes the reader; null when it can't be shown. */
        fun of(stream: ReadingStream, match: Match, query: String): Destination? = when (val place = match.place) {
            is Place.Text -> InText(TextRange(TextPoint(place.index, match.start), TextPoint(place.index, match.end)))
            is Place.Note -> Excerpt.note(stream.book, place.note)?.let { excerpt ->
                val reference = place.reference?.let { at -> stream.indexOf(at.chapter, at.block)?.let { TextPoint(it, at.offset) } }
                InSheet(excerpt, excerpt.find(match, query, Stream.NOTES), reference)
            }
            is Place.Document -> Excerpt.document(stream.book, BlockRange(place.chapter, place.block, place.block + 1))?.let { excerpt ->
                InSheet(excerpt, excerpt.find(match, query, Stream.MAIN), reference = null)
            }
        }

        /**
         * [match] in this excerpt's copy of its block. An excerpt leaves out a note's links back to
         * the text, which can move the match, so it is found again: the same match of [query] in order.
         */
        private fun Excerpt.find(match: Match, query: String, stream: Stream): TextRange? {
            val index = (0 until size).firstOrNull { i ->
                source(i).let { it.chapter == match.place.chapter && it.start == match.place.block && it.stream == stream }
            } ?: return null
            val pattern = Pattern(query)
            val nth = pattern.findIn(match.place.text).indexOfFirst { it.first == match.start }
            val range = pattern.findIn(block(index).plainText()).getOrNull(nth) ?: return null
            return TextRange(TextPoint(index, range.first), TextPoint(index, range.last + 1))
        }
    }
}
