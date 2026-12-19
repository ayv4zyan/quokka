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
    fun `time left in the book counts the words from the reader's line to the end of the book`() {
        assertEquals(850, progress.of(at(0, 1, 50), at(1, 0, 0)).wordsLeftInBook)
        assertEquals(1000, progress.of(at(0, 0, 0), at(0, 1, 0)).wordsLeftInBook)
        // In the last section, the book ends where the section does.
        val last = progress.of(at(1, 0, 10), at(1, 1, 0))
        assertEquals(last.wordsLeft, last.wordsLeftInBook)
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

    @Test
    fun `each section's mark is where dragging the handle reaches the section's first line`() {
        // 300 words above the screen, 400 below; "Two" starts after the first 300.
        val middle = progress.of(at(1, 0, 0), at(1, 1, 0))
        val marks = progress.marks(middle)
        assertEquals(listOf(0f, 300f / 700f), marks.toList())
        assertEquals(listOf(Position(0, 0, 0), Position(1, 0, 0)), marks.indices.map(progress::startOf))
        for (section in marks.indices) assertEquals(progress.startOf(section), progress.at(marks[section], middle), "section $section")
    }

    @Test
    fun `dragging past a chapter boundary stays free and silent even a word away`() {
        val drag = ScrubDrag(distanceToBubble = 30f, step = 20f, lastChapter = 1)
        val middle = progress.of(at(1, 0, 0), at(1, 1, 0))
        for (word in 299..301) {
            assertFalse(drag.move(inward = 4f, down = word.toFloat(), displayed = 0))
            assertEquals(null, drag.chapter)
            val target = progress.at(word / 700f, middle)
            assertEquals(if (word < 300) at(0, 1, 199) else at(1, 0, word - 300), target)
        }
    }

    @Test
    fun `the bubble takes the displayed chapter and lets go only after a deliberate return`() {
        val drag = ScrubDrag(distanceToBubble = 30f, step = 20f, lastChapter = 20)
        assertFalse(drag.move(15f, 200f, 8))
        assertEquals(0.5f, drag.pull)
        assertTrue(drag.move(30f, 200f, 8))
        assertEquals(8, drag.chapter)
        assertFalse(drag.move(25f, 210f, 8))
        assertEquals(8, drag.chapter)
        assertFalse(drag.move(10f, 210f, 8))
        assertEquals(null, drag.chapter)
        assertTrue(drag.move(35f, 190f, 5))
        assertEquals(5, drag.chapter)
    }

    @Test
    fun `equal steps select even crowded chapters and jitter does not tick twice`() {
        val drag = ScrubDrag(distanceToBubble = 1f, step = 20f, lastChapter = 364)
        assertFalse(drag.move(4f, 0f, 100))
        assertTrue(drag.move(24f, 0f, 100))
        assertTrue(drag.move(24f, 14f, 100))
        assertEquals(101, drag.chapter)
        assertFalse(drag.move(24f, 9f, 101))
        assertEquals(101, drag.chapter)
        assertTrue(drag.move(24f, -40f, 101))
        assertEquals(98, drag.chapter)
    }

    @Test
    fun `chapter steps stop at either end and reverse without retracing overshoot`() {
        val drag = ScrubDrag(distanceToBubble = 20f, step = 20f, lastChapter = 2)
        drag.move(30f, 0f, 1)
        assertTrue(drag.move(30f, 120f, 1))
        assertEquals(2, drag.chapter)
        assertFalse(drag.move(30f, 140f, 2))
        assertTrue(drag.move(30f, 120f, 2))
        assertEquals(1, drag.chapter)
        assertTrue(drag.move(30f, -100f, 1))
        assertEquals(0, drag.chapter)
        assertFalse(drag.move(30f, -130f, 0))
    }

    @Test
    fun `a book without chapter choices always drags freely`() {
        val drag = ScrubDrag(distanceToBubble = 20f, step = 20f, lastChapter = 0)
        assertFalse(drag.move(80f, 120f, 0))
        assertEquals(0f, drag.pull)
        assertEquals(null, drag.chapter)
    }

    @Test
    fun `the original place attracts a returning finger but never holds the initial drag`() {
        val drag = ScrubDrag(distanceToBubble = 20f, step = 28f, lastChapter = 5)
        fun position(down: Float) = drag.freePosition(start = 0.5f, down = down, travel = 100f, radius = 6f)
        assertEquals(0.54f, position(4f))
        assertEquals(0.75f, position(25f))
        assertEquals(0.5f, position(5f))
        assertEquals(0.5f, position(-8f))
        assertEquals(0.4f, position(-10f))
        assertEquals(0.5f, position(-4f))
        assertEquals(1f, position(75f))
        assertEquals(0f, position(-75f))
    }

    @Test
    fun `return feedback happens once per visit even when the thumb wobbles over the dot`() {
        val drag = ScrubDrag(20f, 28f, 5)
        val visits = mutableListOf<Int>()
        for (down in listOf(0, 2, 20, 5, 0, -7, 2, -20, -3)) {
            val wasAtStart = drag.atStart
            drag.freePosition(0.5f, down.toFloat(), 100f, 6f)
            if (!wasAtStart && drag.atStart) visits.add(down)
        }
        assertEquals(listOf(5, -3), visits)
    }

    @Test
    fun `a retreat stops a hold beyond the track but small tremors keep it going`() {
        val drag = ScrubDrag(20f, 28f, 20)
        drag.move(30f, 0f, 10)
        assertEquals(1, drag.edgeDirection(660f, 600f))
        assertEquals(1, drag.edgeDirection(655f, 600f))
        assertEquals(0, drag.edgeDirection(650f, 600f))
        assertEquals(0, drag.edgeDirection(630f, 600f))
        assertEquals(0, drag.edgeDirection(540f, 600f))
        assertEquals(1, drag.edgeDirection(580f, 600f))
        assertEquals(-1, drag.edgeDirection(-10f, 600f))
        assertEquals(0, drag.edgeDirection(0f, 600f))
        drag.move(0f, 0f, 10)
        assertEquals(0, drag.edgeDirection(-10f, 600f))
    }

    @Test
    fun `edge holds advance one chapter at a time and stop at either end or on exit`() {
        val drag = ScrubDrag(20f, 28f, 4)
        assertEquals(0, drag.edgeDirection(0f, 600f))
        drag.move(30f, 0f, 2)
        assertEquals(0, drag.edgeDirection(570f, 600f))
        assertEquals(1, drag.edgeDirection(580f, 600f))
        assertTrue(drag.stepAtEdge(1, 12f))
        assertEquals(3, drag.chapter)
        assertTrue(drag.stepAtEdge(1, 12f))
        assertEquals(4, drag.chapter)
        assertEquals(0, drag.edgeDirection(605f, 600f))
        assertFalse(drag.stepAtEdge(1, 12f))
        // The next manual step starts at the held position.
        assertFalse(drag.move(30f, 0f, 4))
        assertTrue(drag.move(30f, -16f, 4))
        assertEquals(3, drag.chapter)
        assertEquals(-1, drag.edgeDirection(-10f, 600f))
        repeat(3) { assertTrue(drag.stepAtEdge(-1, -16f)) }
        assertEquals(0, drag.chapter)
        assertFalse(drag.stepAtEdge(-1, -16f))
        assertEquals(0, drag.edgeDirection(10f, 600f))
        drag.move(0f, -16f, 0)
        assertFalse(drag.stepAtEdge(1, -16f))
        assertEquals(null, drag.chapter)
    }

    @Test
    fun `the return marker never changes a chapter selection`() {
        val drag = ScrubDrag(distanceToBubble = 20f, step = 28f, lastChapter = 5)
        drag.freePosition(0.5f, 32f, 100f, 6f)
        drag.move(30f, 32f, 4)
        drag.move(30f, 4f, 4)
        assertEquals(3, drag.chapter)
        assertEquals(0.54f, drag.freePosition(0.5f, 4f, 100f, 6f))
        drag.move(0f, 4f, 3)
        assertEquals(0.5f, drag.freePosition(0.5f, 4f, 100f, 6f))
    }

    @Test
    fun `free dragging resumes at the chosen heading and can still reach both ends`() {
        val drag = ScrubDrag(distanceToBubble = 20f, step = 28f, lastChapter = 200)
        fun position(down: Float) = drag.freePosition(start = 0.5f, down = down, travel = 600f, radius = 6f)
        // The finger is three quarters down the track, but the new chapter is a quarter down.
        drag.resumeAt(0.25f, 150f, slop = 8f)
        assertEquals(0.25f, position(150f))
        assertEquals(0.25f, position(143f))
        assertEquals(0.25f, position(158f))
        assertEquals(0.25f + 0.75f * 2 / 142, position(160f), 0.0001f)
        assertEquals(0.25f, position(158f))
        assertTrue(position(157f) < 0.25f)
        assertEquals(0.5f, position(205f))
        assertEquals(1f, position(300f))
        assertEquals(0f, position(-300f))
        // A second visit to the picker replaces the first anchor.
        drag.resumeAt(0.8f, -100f, slop = 8f)
        assertEquals(0.8f, position(-100f))
        assertEquals(0.8f, position(-108f))
        assertEquals(0.8f - 0.8f * 2 / 192, position(-110f), 0.0001f)
    }

    @Test
    fun `leaving the picker next to the original line does not snap back to it`() {
        val drag = ScrubDrag(distanceToBubble = 20f, step = 28f, lastChapter = 200)
        fun position(down: Float) = drag.freePosition(start = 0.5f, down = down, travel = 600f, radius = 6f)
        position(100f)
        drag.resumeAt(0.495f, 90f, slop = 8f)
        assertEquals(0.495f, position(90f))
        assertEquals(0.495f, position(95f))
        assertTrue(position(99f) < 0.5f)
    }

    @Test
    fun `picker width is stable for short names and bounded for long ones and narrow windows`() {
        assertEquals(144, pickerWidth(82, 296, 24))
        assertEquals(144, pickerWidth(112, 296, 24))
        assertEquals(192, pickerWidth(186, 296, 24))
        assertEquals(296, pickerWidth(730, 296, 24))
        assertEquals(120, pickerWidth(90, 120, 24))
    }

    @Test
    fun `marks with room between them are all drawn`() {
        assertEquals(listOf(true, true, true), drawn(floatArrayOf(0f, 0.2f, 0.4f), BooleanArray(3), gap = 0.1f).toList())
        assertEquals(emptyList(), drawn(FloatArray(0), BooleanArray(0), gap = 0.1f).toList())
    }

    @Test
    fun `crowded chapter marks give way to the one drawn before them`() {
        // A chapter every hundredth of the track, with room for one every three.
        val marks = FloatArray(10) { it / 100f }
        val drawn = drawn(marks, BooleanArray(10), gap = 0.025f)
        assertEquals(listOf(0, 3, 6, 9), drawn.indices.filter { drawn[it] })
    }

    @Test
    fun `a part's mark is drawn before the chapters crowding it`() {
        // The chapter at 0.1 has room after the one at 0 but not before the part at 0.14.
        val marks = floatArrayOf(0f, 0.1f, 0.12f, 0.14f, 0.5f)
        val parts = booleanArrayOf(false, false, false, true, false)
        assertEquals(listOf(true, false, false, true, true), drawn(marks, parts, gap = 0.05f).toList())
    }

    @Test
    fun `crowded parts give way to the part before them, and no chapter squeezes between`() {
        val marks = floatArrayOf(0f, 0.01f, 0.03f, 0.5f)
        val parts = booleanArrayOf(true, true, false, true)
        assertEquals(listOf(true, false, false, true), drawn(marks, parts, gap = 0.05f).toList())
    }

    @Test
    fun `a section that begins a part is marked as one`() {
        // "One" is a part with "Two" under it.
        val parted = Book(
            BookMetadata(title = "Parts"),
            book.chapters,
            listOf(TocEntry("One", BlockRange(0, 0, 2), children = listOf(TocEntry("Two", BlockRange(1, 0, 2))))),
        )
        val stream = ReadingStream(parted)
        assertEquals(listOf(true, false), Progress(stream, WordIndex(stream), Contents(stream)).parts.toList())
        assertEquals(listOf(false, false), progress.parts.toList())
    }
}
