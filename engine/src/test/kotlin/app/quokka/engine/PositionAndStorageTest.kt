package app.quokka.engine

import app.quokka.engine.TestEpub.Companion.epub3
import app.quokka.engine.model.Book
import app.quokka.engine.model.Image
import app.quokka.engine.model.Paragraph
import app.quokka.engine.model.RelativeSize
import app.quokka.engine.model.RelativeUnit
import app.quokka.engine.model.StyledText
import app.quokka.engine.position.Locators
import app.quokka.engine.position.Position
import app.quokka.engine.storage.BookCodec
import app.quokka.engine.text.TextStats
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class PositionAndStorageTest {
    private val book: Book = epub3(
        "a.xhtml" to "<h1>One</h1><p>It was the best of times, it was the worst of times.</p><p>A second paragraph here.</p>",
        "b.xhtml" to """<p>Chapter two <em>begins</em> <a href="a.xhtml">back</a>.</p><aside epub:type="footnote" id="n"><p>Note</p></aside>""",
    ).convert()

    @Test
    fun `a locator resolves to its own position`() {
        val position = Position(0, 1, 11)
        val locator = Locators.locate(book, position)
        assertEquals("It was the ", locator.before)
        assertEquals(position, Locators.resolve(book, locator))
    }

    @Test
    fun `a locator finds its place after the book changes`() {
        val locator = Locators.locate(book, Position(0, 2, 2))
        val first = book.chapters[0]
        val changed = book.copy(
            chapters = listOf(first.copy(blocks = listOf(Paragraph(StyledText("A new foreword."))) + first.blocks)) + book.chapters.drop(1),
        )
        assertEquals(Position(0, 3, 2), Locators.resolve(changed, locator))
    }

    @Test
    fun `a locator with stale numbers and no match clamps into the book`() {
        val locator = Locators.locate(book, Position(1, 0, 0)).copy(position = Position(9, 9, 99), before = "", after = "")
        assertEquals(Position(1, 0, 0).chapter, Locators.resolve(book, locator).chapter)
    }

    @Test
    fun `converted books round-trip through storage`() {
        val decoded = BookCodec.decode(BookCodec.encode(book))
        assertEquals(book, decoded)

        // Relative sizes with a missing side survive too.
        val pictured = epub3("c.xhtml" to """<p>Then <img src="f.svg" alt="integral" style="height: 2ex"/>.</p><p><img src="f.svg" alt="sum" style="width: 3em"/></p>""")
            .file("OEBPS/f.svg", "<svg/>").convert()
        assertEquals(RelativeSize(3f, null, 0f, RelativeUnit.EM), assertIs<Image>(pictured.chapters.single().blocks[1]).size)
        assertEquals(pictured, BookCodec.decode(BookCodec.encode(pictured)))
    }

    @Test
    fun `books stored by another converter version are converted again`() {
        val bytes = BookCodec.encode(book)
        bytes[7] = (bytes[7] + 1).toByte()
        assertNull(BookCodec.decode(bytes))
        assertNull(BookCodec.decode(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun `a stored book cut short or with bytes after it is converted again`() {
        val bytes = BookCodec.encode(book)
        for (end in listOf(9, bytes.size / 3, bytes.size / 2, bytes.size - 1)) assertNull(BookCodec.decode(bytes.copyOf(end)), "cut at $end")
        assertNull(BookCodec.decode(bytes + 0))
    }

    @Test
    fun `word counts`() {
        assertEquals(5, TextStats.wordCount("It's a well-known fact, 2024."))
        assertEquals(4, TextStats.wordCount("日本語で"))
        assertEquals(0, TextStats.wordCount("  \n "))
    }
}
