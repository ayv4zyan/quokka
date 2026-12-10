package app.quokka.engine

import app.quokka.engine.TestEpub.Companion.epub3
import app.quokka.engine.model.Paragraph
import app.quokka.engine.position.Position
import app.quokka.engine.position.ReadingStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReadingStreamTest {
    private val book = epub3(
        "a.xhtml" to "<p>A1</p><p>A2</p>",
        "notes.xhtml" to "<p>N1</p><p>N2</p><p>N3</p>",
        "b.xhtml" to "<p>B1</p>",
        "c.xhtml" to "<p>C1</p><p>C2</p><p>C3</p>",
        spineItems = """<itemref idref="c0"/><itemref idref="c1" linear="no"/><itemref idref="c2"/><itemref idref="c3"/>""",
    ).convert()
    private val stream = ReadingStream(book)

    private fun text(index: Int) = (stream.block(index) as Paragraph).text.text

    @Test
    fun `the stream joins the linear chapters' blocks in reading order`() {
        assertEquals(listOf("A1", "A2", "B1", "C1", "C2", "C3"), (0 until stream.size).map(::text))
    }

    @Test
    fun `stream indexes map to engine positions and back`() {
        assertEquals(Position(2, 0, 0), stream.position(2))
        assertEquals(Position(3, 2, 5), stream.position(5, 5))
        for (index in 0 until stream.size) {
            val position = stream.position(index)
            assertEquals(index, stream.indexOf(position.chapter, position.block))
        }
    }

    @Test
    fun `chapter starts are marked, except the book's first block`() {
        assertEquals(listOf(false, false, true, true, false, false), (0 until stream.size).map(stream::startsChapter))
        assertEquals(listOf(0, 0, 2, 3, 3, 3), (0 until stream.size).map(stream::chapter))
    }

    @Test
    fun `a non-linear chapter is outside the stream`() {
        assertNull(stream.indexOf(1, 0))
    }

    @Test
    fun `a position in a non-linear chapter lands on the next chapter in the stream`() {
        assertEquals(2, stream.indexAtOrAfter(Position(1, 2, 1)))
        assertEquals(4, stream.indexAtOrAfter(Position(3, 1, 0)))
    }

    @Test
    fun `a position past the last chapter lands on the last block`() {
        val trailing = epub3(
            "a.xhtml" to "<p>A1</p>",
            "z.xhtml" to "<p>Z1</p>",
            spineItems = """<itemref idref="c0"/><itemref idref="c1" linear="no"/>""",
        ).convert()
        assertEquals(0, ReadingStream(trailing).indexAtOrAfter(Position(1, 0, 0)))
    }

    @Test
    fun `a book with no linear chapter still has a stream`() {
        val allAside = epub3(
            "a.xhtml" to "<p>A1</p>",
            "b.xhtml" to "<p>B1</p><p>B2</p>",
            spineItems = """<itemref idref="c0" linear="no"/><itemref idref="c1" linear="no"/>""",
        ).convert()
        val stream = ReadingStream(allAside)
        assertEquals(3, stream.size)
        assertEquals(Position(1, 1, 0), stream.position(2))
        assertFalse(stream.startsChapter(0))
        assertTrue(stream.startsChapter(1))
    }
}
