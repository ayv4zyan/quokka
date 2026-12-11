package app.quokka.reader.chrome

import app.quokka.engine.model.BlockRange
import app.quokka.engine.model.Book
import app.quokka.engine.model.BookMetadata
import app.quokka.engine.model.Chapter
import app.quokka.engine.model.Paragraph
import app.quokka.engine.model.StyledText
import app.quokka.engine.model.TocEntry
import app.quokka.engine.position.Contents
import app.quokka.engine.position.Position
import app.quokka.engine.position.ReadingStream
import app.quokka.engine.position.WordIndex
import app.quokka.engine.text.TextStats
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ChromeLogicTest {
    @Test
    fun `the chrome hides when the reader scrolls on, and comes back when they scroll back`() {
        val chrome = ChromeVisibility(showAfter = 100, hideAfter = 20)
        assertTrue(chrome.shown, "shown when the book opens")
        chrome.scrolled(15, 15)
        assertTrue(chrome.shown)
        chrome.scrolled(10, 10)
        assertFalse(chrome.shown, "hidden after scrolling on")
        // Going back a line or two to reread doesn't bring it back.
        chrome.scrolled(-60, -60)
        assertFalse(chrome.shown)
        chrome.scrolled(-50, -50)
        assertTrue(chrome.shown, "back after scrolling back past the threshold")
    }

    @Test
    fun `a change of direction starts the count again`() {
        val chrome = ChromeVisibility(showAfter = 100, hideAfter = 20)
        chrome.scrolled(30, 30)
        chrome.scrolled(-90, -90)
        chrome.scrolled(5, 5)
        chrome.scrolled(-90, -90)
        assertFalse(chrome.shown)
    }

    @Test
    fun `reaching either end of the book shows the chrome`() {
        val chrome = ChromeVisibility(showAfter = 100, hideAfter = 20)
        chrome.scrolled(50, 50)
        assertFalse(chrome.shown)
        chrome.scrolled(50, 12)
        assertTrue(chrome.shown, "at the end")
        chrome.scrolled(-200, -200)
        chrome.scrolled(200, 200)
        assertFalse(chrome.shown)
        chrome.scrolled(-80, -30)
        assertTrue(chrome.shown, "at the start")
    }

    @Test
    fun `a tap toggles the chrome, and back hides it`() {
        val chrome = ChromeVisibility(showAfter = 100, hideAfter = 20)
        chrome.tapped()
        assertFalse(chrome.shown)
        chrome.tapped()
        assertTrue(chrome.shown)
        chrome.hide()
        assertFalse(chrome.shown)
    }

    @Test
    fun `the chrome slides with the text from the first pixel, both ways`() {
        val chrome = ChromeVisibility(showAfter = 100, hideAfter = 20)
        chrome.range = 200
        chrome.scrolled(10, 10)
        assertEquals(0.95f, chrome.revealed, 0.0001f, "slides out as soon as the text moves")
        assertTrue(chrome.shown, "but would come back to rest shown")
        chrome.scrolled(190, 190)
        assertEquals(0f, chrome.revealed, "out of sight after its own height")
        chrome.scrolled(300, 300)
        assertEquals(0f, chrome.revealed, "and no further")
        assertFalse(chrome.shown)
        chrome.scrolled(-50, -50)
        assertEquals(0.25f, chrome.revealed, 0.0001f, "a reader looking back sees it start to come")
        assertFalse(chrome.shown, "rereading a line or two lets it go away again")
        chrome.scrolled(-60, -60)
        assertEquals(0.55f, chrome.revealed, 0.0001f)
        assertTrue(chrome.shown, "past the threshold it comes to rest shown")
        chrome.scrolled(-1000, -1000)
        assertEquals(1f, chrome.revealed)
    }

    @Test
    fun `at an end of the book the chrome slides only as far as the text moved`() {
        val chrome = ChromeVisibility(showAfter = 100, hideAfter = 20)
        chrome.range = 100
        chrome.scrolled(50, 50)
        chrome.scrolled(50, 10)
        assertEquals(0.4f, chrome.revealed, 0.0001f)
        assertTrue(chrome.shown, "and comes to rest shown")
    }

    /** Two sections:"One" with blocks of 100 and 200 words, then "Two" with 300 and 400 words. */
    private val book = Book(
        BookMetadata(title = "Progress"),
        listOf(
            Chapter(0, "a.xhtml", blocks = listOf(words(100), words(200)), wordCount = 300),
            Chapter(1, "b.xhtml", blocks = listOf(words(300), words(400)), wordCount = 700),
        ),
        listOf(TocEntry("One", BlockRange(0, 0, 2)), TocEntry("Two", BlockRange(1, 0, 2))),
    )
    private val stream = ReadingStream(book)
    private val progress = Progress(stream, WordIndex(stream), Contents(stream))

    private fun words(count: Int) = Paragraph(StyledText((0 until count).joinToString(" ") { "w$it" }))

    /** Where word [n] of block [block] in chapter [chapter] starts. */
    private fun at(chapter: Int, block: Int, n: Int) = Position(chapter, block, TextStats.wordStart(book.chapters[chapter].blocks[block].plainText(), n))

    @Test
    fun `time left counts the words from the reader's line to the end of the section`() {
        val place = progress.of(at(0, 1, 50), at(1, 0, 0))
        assertEquals(0, place.section)
        assertEquals(150, place.wordsLeft)
        val later = progress.of(at(1, 0, 10), at(1, 1, 0))
        assertEquals(1, later.section)
        assertEquals(690, later.wordsLeft)
        assertEquals(3, TextStats.minutes(later.wordsLeft))
        assertTrue(progress.of(at(1, 1, 300), null).wordsLeft < later.wordsLeft, "time left falls as the reader reads on")
    }

    @Test
    fun `the handle runs from the start of the book to its end, whatever the screen holds`() {
        assertEquals(0f, progress.of(at(0, 0, 0), at(0, 1, 0)).handle)
        assertEquals(1f, progress.of(at(1, 1, 200), null).handle)
        // 300 words above the screen, 300 on it, 400 below.
        val middle = progress.of(at(1, 0, 0), at(1, 1, 0))
        assertEquals(300f / 700f, middle.handle)
    }

    @Test
    fun `dragging the handle goes to the place that puts it there`() {
        val middle = progress.of(at(1, 0, 0), at(1, 1, 0))
        assertEquals(at(0, 0, 0), progress.at(0f, middle))
        assertEquals(at(1, 0, 0), progress.at(middle.handle, middle))
        // The handle's end shows the book's last screen: its first line, 300 words before the end.
        assertEquals(at(1, 1, 100), progress.at(1f, middle))
        for (step in 0..20) {
            val handle = step / 20f
            val target = progress.at(handle, middle)
            val landed = progress.of(target, null).above
            assertEquals((handle * 700).toInt().toFloat(), landed.toFloat(), 1f, "handle $handle")
        }
    }
}
