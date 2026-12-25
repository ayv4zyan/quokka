package app.quokka.reader.selection

import app.quokka.engine.model.Book
import app.quokka.engine.model.BookMetadata
import app.quokka.engine.model.Chapter
import app.quokka.engine.model.Formula
import app.quokka.engine.model.Heading
import app.quokka.engine.model.Image
import app.quokka.engine.model.InlineFormula
import app.quokka.engine.model.InlineImage
import app.quokka.engine.model.Language
import app.quokka.engine.model.MathText
import app.quokka.engine.model.Paragraph
import app.quokka.engine.model.SceneBreak
import app.quokka.engine.model.Span
import app.quokka.engine.model.StyledText
import app.quokka.engine.model.Table
import app.quokka.engine.model.TableCell
import app.quokka.engine.model.TableRow
import app.quokka.engine.position.ReadingStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StreamTextTest {
    @Test
    fun `formulas are copied as they are written on one line`() {
        val x = MathText("x", italic = true)
        fun cell(text: String) = TableCell(StyledText(text, listOf(Span(0, text.length, InlineFormula(x)))))
        val blocks = listOf(Paragraph(StyledText("So")), Formula(x, "x²"), Paragraph(StyledText("holds.")), Table(listOf(TableRow(listOf(cell("ab"), cell("c"))), TableRow(listOf(cell("d"))))))
        val stream = ReadingStream(Book(BookMetadata(title = "Test"), listOf(Chapter(0, "c.xhtml", blocks = blocks, wordCount = 0)), toc = emptyList()))
        assertEquals("So\n\nx²\n\nholds.", stream.text(range(0, 0, 2, 6)))
        val table = blocks[3]
        assertEquals(listOf("ab", "c", "d"), table.formulas().map { table.plainText().substring(it.start, it.end) })
    }

    private val blocks = listOf(
        Heading(1, StyledText("Letter 1")),
        Paragraph(StyledText("You will rejoice to hear.")),
        Image("cover.png", alt = "A ship in ice"),
        SceneBreak(),
        Paragraph(
            StyledText("He said «bonjour» and smiled ￼ at me.", listOf(Span(9, 16, Language("fr")), Span(29, 30, InlineImage("smile.png")))),
            lang = null,
        ),
        Paragraph(StyledText("Ich bin ein Ber­liner."), lang = "de"),
        Table(listOf(TableRow(listOf(TableCell(StyledText("a")), TableCell(StyledText("b")))), TableRow(listOf(TableCell(StyledText("c")))))),
    )
    private val stream = ReadingStream(
        Book(BookMetadata(title = "Test", language = "en"), listOf(Chapter(0, "c.xhtml", blocks = blocks, wordCount = 0)), toc = emptyList()),
    )

    private fun range(from: Int, fromOffset: Int, to: Int, toOffset: Int) = TextRange(TextPoint(from, fromOffset), TextPoint(to, toOffset))

    @Test
    fun `text inside one block is the characters it covers`() {
        assertEquals("rejoice", stream.text(range(1, 9, 1, 16)))
    }

    @Test
    fun `text across blocks is one paragraph per block, skipping pictures and ornaments`() {
        assertEquals("Letter 1\n\nYou will rejoice to hear.\n\nHe said", stream.text(range(0, 0, 4, 7)))
    }

    @Test
    fun `inline pictures and soft hyphens drop out of the text`() {
        assertEquals("smiled  at me.", stream.text(range(4, 22, 4, 37)))
        assertEquals("Berliner", stream.text(range(5, 12, 5, 21)))
    }

    @Test
    fun `a table's text keeps its cells and rows apart`() {
        assertEquals("a\tb\nc", stream.text(range(6, 0, 6, 5)))
    }

    @Test
    fun `a tidy range has no spaces at its ends`() {
        assertEquals(range(1, 9, 1, 16), stream.tidy(range(1, 8, 1, 17)))
    }

    @Test
    fun `a tidy range starts in the block that holds its first character`() {
        assertEquals(range(1, 0, 1, 3), stream.tidy(range(0, 8, 1, 3)))
    }

    @Test
    fun `a tidy range ends in the text before the pictures and ornaments it reached into`() {
        assertEquals(range(1, 9, 1, 25), stream.tidy(range(1, 9, 4, 0)))
        assertEquals(range(1, 9, 1, 25), stream.tidy(range(1, 9, 3, 0)))
    }

    @Test
    fun `a range of nothing but spaces tidies to nothing`() {
        assertTrue(stream.tidy(range(1, 8, 1, 9)).isEmpty)
        assertTrue(stream.tidy(range(1, 25, 4, 0)).isEmpty)
    }

    @Test
    fun `the language at a point is its span's, then its block's, then the book's`() {
        assertEquals("fr", stream.languageAt(TextPoint(4, 10)))
        assertEquals("en", stream.languageAt(TextPoint(4, 3)))
        assertEquals("de", stream.languageAt(TextPoint(5, 0)))
        assertEquals("en", stream.languageAt(TextPoint(1, 0)))
    }

    @Test
    fun `a book that doesn't say its language has no language`() {
        val unknown = ReadingStream(Book(BookMetadata(title = "Test"), listOf(Chapter(0, "c.xhtml", blocks = blocks, wordCount = 0)), toc = emptyList()))
        assertNull(unknown.languageAt(TextPoint(1, 0)))
    }
}
