package app.quokka.engine

import app.quokka.engine.TestEpub.Companion.epub3
import app.quokka.engine.model.Block
import app.quokka.engine.model.BlockRange
import app.quokka.engine.model.Book
import app.quokka.engine.model.InternalTarget
import app.quokka.engine.model.Link
import app.quokka.engine.model.Nesting
import app.quokka.engine.model.NoteRef
import app.quokka.engine.model.Paragraph
import app.quokka.engine.model.Span
import app.quokka.engine.model.Stream
import app.quokka.engine.position.Excerpt
import app.quokka.engine.position.ReadingStream
import app.quokka.engine.position.excerptFor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExcerptTest {
    /** Follows the first link or note reference in stream block [index] whose text is [label]. */
    private fun ReadingStream.follow(index: Int, label: String): Excerpt? {
        val (span, styled) = linkIn(block(index), label)
        return when (val style = span.style) {
            is NoteRef -> excerptFor(style.target, note = true, from = source(index))
            is Link -> excerptFor((style.target as InternalTarget).range, note = false, from = source(index))
            else -> error("$label isn't a link")
        }.also { assertNotNull(styled) }
    }

    /** Follows the link labelled [label] in block [index] of [excerpt]. */
    private fun ReadingStream.follow(excerpt: Excerpt, index: Int, label: String): Excerpt? {
        val (span, _) = linkIn(excerpt.block(index), label)
        val style = span.style as NoteRef
        return excerptFor(style.target, note = true, from = excerpt.source(index))
    }

    private fun linkIn(block: Block, label: String): Pair<Span, String> {
        val text = (block as Paragraph).text
        val span = text.spans.first { (it.style is NoteRef || it.style is Link) && text.text.substring(it.start, it.end) == label }
        return span to text.text
    }

    private fun Excerpt.texts() = (0 until size).map { block(it).plainText() }

    private fun Excerpt.links() = (0 until size).flatMap { (block(it) as? Paragraph)?.text?.spans.orEmpty() }.filter { it.style is NoteRef || it.style is Link }

    @Test
    fun `an aside note shows without its link back to the text`() {
        val book = epub3(
            "ch.xhtml" to """<p id="r1">The river<a epub:type="noteref" href="#n1">1</a> runs south.</p>
                <aside epub:type="footnote" id="n1"><p>1 Called the Chattooga. <a href="#r1" epub:type="backlink">↩</a></p></aside>""",
        ).convert()
        val stream = ReadingStream(book)
        val note = assertNotNull(stream.follow(0, "1"))
        assertEquals(listOf("1 Called the Chattooga."), note.texts())
        assertTrue(note.links().isEmpty())
        assertEquals(Stream.NOTES, note.source(0).stream)
        assertEquals(0, note.focus)
    }

    @Test
    fun `a footnote whose label links back shows without the label, and the label leads back`() {
        // Project Gutenberg's footnotes: the label in the note is a raised link back to the reference.
        val book = epub3(
            "ch.xhtml" to """<p>Now this<a href="#fn3" id="anchor3"><sup>[3]</sup></a> is what we set out to find.</p>
                <p>More text.</p>
                <div class="footnote"><p><a href="#anchor3" id="fn3">[3]</a> <i>N.B.</i>—This ratio is the result.</p></div>""",
        ).convert()
        val stream = ReadingStream(book)
        val note = assertNotNull(stream.follow(0, "[3]"))
        assertEquals(listOf("N.B.—This ratio is the result."), note.texts())
        assertTrue(note.links().isEmpty())
        // The italics moved with the text.
        val styled = (note.block(0) as Paragraph).text
        assertEquals("N.B.", styled.text.substring(styled.spans.single().start, styled.spans.single().end))

        // In the text, the note's label leads back to the reference: the reader goes there.
        assertNull(stream.follow(2, "[3]"))
    }

    @Test
    fun `a label inside brackets goes with its brackets`() {
        val book = epub3(
            "ch.xhtml" to """<p id="r">Text<a epub:type="noteref" href="#n">1</a>.</p>
                <p id="n">[<a href="#r">1</a>] The note.</p>""",
        ).convert()
        assertEquals(listOf("The note."), assertNotNull(ReadingStream(book).follow(0, "1")).texts())
    }

    @Test
    fun `a note that refers to another note shows it, without the link back to the first`() {
        val book = epub3(
            "ch.xhtml" to """<p id="r1">Text<a epub:type="noteref" href="#n1">1</a>.</p>
                <aside epub:type="footnote" id="n1"><p id="r2">First note, see<a epub:type="noteref" href="#n2">2</a>. <a href="#r1">↩</a></p></aside>
                <aside epub:type="footnote" id="n2"><p>Second note. <a href="#r2">↩</a></p></aside>""",
        ).convert()
        val stream = ReadingStream(book)
        val first = assertNotNull(stream.follow(0, "1"))
        assertEquals(listOf("First note, see2."), first.texts())
        // The reference to the second note stays a reference.
        assertTrue(first.links().single().style is NoteRef)
        val second = assertNotNull(stream.follow(first, 0, "2"))
        assertEquals(listOf("Second note."), second.texts())
    }

    @Test
    fun `endnotes in a numbered list show flush, without the list`() {
        val book = epub3(
            "ch.xhtml" to """<p id="r1">Text<a epub:type="noteref" href="notes.xhtml#n1">1</a>.</p>""",
            "notes.xhtml" to """<h2>Notes</h2><ol><li id="n1"><p>An endnote.</p><ul><li>With a list.</li></ul> <a href="ch.xhtml#r1" epub:type="backlink">↩</a></li></ol>""",
        ).convert()
        val note = assertNotNull(ReadingStream(book).follow(0, "1"))
        assertEquals(Nesting.NONE, note.block(0).nesting)
        assertEquals(1, note.block(1).nesting.listDepth)
        assertNotNull(note.block(1).nesting.marker)
        assertEquals(listOf("An endnote.", "With a list."), note.texts())
    }

    @Test
    fun `a link to a document outside the reading order opens the whole document there`() {
        val book = epub3(
            "ch.xhtml" to """<p>An <a href="glossary.xhtml#publication">EPUB Publication</a> is a book.</p>""",
            "glossary.xhtml" to """<h1>Terminology</h1>
                <dl><dt id="container">Container</dt><dd>The ZIP-based packaging of an <a href="#publication">EPUB Publication</a>.</dd>
                <dt id="publication">EPUB Publication</dt><dd>A set of resources in a <a href="#container">Container</a>, as in <a href="ch.xhtml">the text</a>.</dd></dl>""",
            spineItems = """<itemref idref="c0"/><itemref idref="c1" linear="no"/>""",
        ).convert()
        val stream = ReadingStream(book)
        val glossary = assertNotNull(stream.follow(0, "EPUB Publication"))
        assertEquals(5, glossary.size)
        assertEquals("EPUB Publication", glossary.texts()[glossary.focus])
        // Links between its entries and back to the text are plain links, and they stay.
        assertEquals(3, glossary.links().size)
        assertEquals(BlockRange(1, 0, 1), glossary.source(0))
    }

    @Test
    fun `a link into the reading order goes there instead`() {
        val book = epub3(
            "ch.xhtml" to """<p>See <a href="two.xhtml#x">chapter two</a>.</p>""",
            "two.xhtml" to """<p id="x">Two.</p>""",
        ).convert()
        assertNull(ReadingStream(book).follow(0, "chapter two"))
    }

    @Test
    fun `a plain link to a hidden note shows the note`() {
        val book = epub3(
            "ch.xhtml" to """<p>Text <a href="#n1">see the note</a>.</p><aside epub:type="footnote" id="n1"><p>The note.</p></aside>""",
        ).convert()
        assertEquals(listOf("The note."), assertNotNull(ReadingStream(book).follow(0, "see the note")).texts())
    }

    @Test
    fun `a note that is only a link back keeps it rather than showing nothing`() {
        val book: Book = epub3(
            "ch.xhtml" to """<p id="r">Text<a epub:type="noteref" href="#n">1</a>.</p><p id="n"><a href="#r">1</a></p>""",
        ).convert()
        assertEquals(listOf("1"), assertNotNull(ReadingStream(book).follow(0, "1")).texts())
    }
}
