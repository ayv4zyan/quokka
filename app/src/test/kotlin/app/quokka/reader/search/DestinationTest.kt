package app.quokka.reader.search

import app.quokka.engine.model.BlockRange
import app.quokka.engine.model.Book
import app.quokka.engine.model.BookMetadata
import app.quokka.engine.model.Chapter
import app.quokka.engine.model.InternalTarget
import app.quokka.engine.model.Link
import app.quokka.engine.model.NoteRef
import app.quokka.engine.model.Paragraph
import app.quokka.engine.model.Span
import app.quokka.engine.model.Stream
import app.quokka.engine.model.StyledText
import app.quokka.engine.position.Contents
import app.quokka.engine.position.ReadingStream
import app.quokka.engine.search.BookSearch
import app.quokka.engine.search.Place
import app.quokka.reader.selection.TextPoint
import app.quokka.reader.selection.TextRange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class DestinationTest {
    private val book = Book(
        BookMetadata(title = "Rivers", language = "en"),
        listOf(
            Chapter(
                0,
                "a.xhtml",
                blocks = listOf(
                    Paragraph(StyledText("Before the river.")),
                    Paragraph(StyledText("The river1 runs south.", listOf(Span(9, 10, NoteRef(BlockRange(0, 0, 1, Stream.NOTES)))))),
                ),
                // The note starts with its link back to the reference, which the note sheet leaves out.
                notes = listOf(
                    Paragraph(StyledText("↩ The river is called the Chattooga river.", listOf(Span(0, 1, Link(InternalTarget(BlockRange(0, 1, 2)))))))
                ),
                wordCount = 0,
            ),
            Chapter(1, "glossary.xhtml", linear = false, blocks = listOf(Paragraph(StyledText("Term.")), Paragraph(StyledText("River: a stream of water."))), wordCount = 0),
        ),
        toc = emptyList(),
    )
    private val stream = ReadingStream(book)
    private val search = BookSearch(stream, Contents(stream))

    private fun destinations(query: String) = search.find(query).matches.map { Destination.of(stream, it, query) }

    @Test
    fun `a match in the text goes to its characters in the stream`() {
        val to = assertIs<Destination.InText>(destinations("river").first())
        assertEquals(TextRange(TextPoint(0, 11), TextPoint(0, 16)), to.range)
    }

    @Test
    fun `a match in a note opens the note over its reference, at the match, though the note lost its link back`() {
        val notes = destinations("river").filterIsInstance<Destination.InSheet>().filter { it.reference != null }
        assertEquals(2, notes.size)
        val (first, second) = notes
        assertEquals("The river is called the Chattooga river.", first.excerpt.block(0).plainText())
        assertEquals(TextPoint(1, 9), first.reference)
        assertEquals(TextRange(TextPoint(0, 4), TextPoint(0, 9)), first.found)
        assertEquals(TextRange(TextPoint(0, 34), TextPoint(0, 39)), second.found)
    }

    @Test
    fun `a match in a document outside the reading order opens the document at the match`() {
        val to = assertIs<Destination.InSheet>(destinations("stream").single())
        assertNull(to.reference)
        assertEquals(1, to.excerpt.focus)
        assertEquals(TextRange(TextPoint(1, 9), TextPoint(1, 15)), to.found)
    }

    @Test
    fun `the text's matches are marked by stream block, and the others aren't`() {
        val results = search.find("river")
        assertEquals(listOf("Text", "Text", "Note", "Note", "Document"), results.matches.map { it.place::class.simpleName })
        val marks = StreamMatches(results)
        assertEquals(2, marks.size)
        assertEquals(listOf(0 to (11 to 16), 1 to (4 to 9)), (0 until marks.size).map { marks.index(it) to (marks.start(it) to marks.end(it)) })
        assertEquals(1, marks.first(1))
        assertEquals(2, marks.first(2))
        assertIs<Place.Document>(results.matches.last().place)
    }
}
