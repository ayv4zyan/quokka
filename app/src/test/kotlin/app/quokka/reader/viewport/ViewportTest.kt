package app.quokka.reader.viewport

import app.quokka.engine.model.Book
import app.quokka.engine.model.BookMetadata
import app.quokka.engine.model.Chapter
import app.quokka.engine.model.Image
import app.quokka.engine.model.Paragraph
import app.quokka.engine.model.StyledText
import app.quokka.engine.position.Locators
import app.quokka.engine.position.Position
import app.quokka.engine.position.ReadingStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ViewportTest {
    /** A laid-out paragraph: [space] pixels above [lines] lines of 50 pixels, each holding [chars] characters. */
    private class FakeBlock(var lines: Int, var space: Int = 20, val chars: Int = CHARS) : BlockGeometry {
        override val height get() = space + lines * LINE
        override val lineCount get() = lines
        override fun lineTop(line: Int) = space + line * LINE
        override fun lineBottom(line: Int) = lineTop(line) + LINE
        override fun lineStart(line: Int) = line * chars
        override fun lineOf(offset: Int) = (offset / chars).coerceIn(0, lines - 1)
    }

    /** One chapter per entry of [chapters], each a list of paragraph line counts. */
    private fun book(vararg chapters: List<Int>, linear: List<Boolean> = chapters.map { true }): Book {
        var serial = 0
        return Book(
            BookMetadata(title = "Test"),
            chapters.mapIndexed { c, lines ->
                Chapter(
                    index = c,
                    source = "c$c.xhtml",
                    linear = linear[c],
                    blocks = lines.map { count ->
                        // Distinct text everywhere, so locators never find their quote somewhere else.
                        Paragraph(StyledText((0 until count * CHARS).joinToString("") { "${(serial++ % 26 + 'a'.code).toChar()}" }))
                    },
                    wordCount = 0,
                )
            },
            toc = emptyList(),
        )
    }

    private val book = book(List(30) { 1 + it % 7 }, List(20) { 2 + it % 5 }, List(10) { 3 })
    private val stream = ReadingStream(book)
    private val geometry = List(stream.size) { i -> FakeBlock((stream.block(i) as Paragraph).text.text.length / CHARS) }
    private fun viewport(height: Int = SCREEN, blocks: List<BlockGeometry> = geometry) =
        Viewport(stream, BlockSource { blocks[it] }).also { it.height = height }

    private val total = geometry.sumOf { it.height }

    @Test
    fun `a scrub anchor keeps the exact offset and any held position`() {
        val viewport = viewport()
        val held = Locators.locate(book, Position(0, 3, 3))
        viewport.restore(held, 30)
        val anchor = viewport.anchor()
        viewport.scrollBy(2000)
        viewport.restore(anchor)
        assertEquals(held, viewport.locator(30))
        viewport.scrollBy(23)
        val middle = viewport.anchor()
        val top = viewport.hit(0)
        viewport.scrollBy(-1000)
        viewport.restore(middle)
        assertEquals(top, viewport.hit(0))
        assertEquals(middle, viewport.anchor())
    }

    @Test
    fun `scrolling moves the anchor across blocks and uses the whole distance`() {
        val viewport = viewport()
        assertEquals(1000, viewport.scrollBy(1000))
        assertEquals(1000, (0 until viewport.index).sumOf { geometry[it].height } + viewport.offset)
        assertEquals(-400, viewport.scrollBy(-400))
        assertEquals(600, (0 until viewport.index).sumOf { geometry[it].height } + viewport.offset)
    }

    @Test
    fun `scrolling stops at the end with the last block's bottom at the bottom of the screen`() {
        val viewport = viewport()
        val used = viewport.scrollBy(total * 2)
        assertEquals(total - SCREEN, used)
        assertEquals(SCREEN, viewport.topOf(stream.size - 1) + geometry.last().height)
        assertEquals(0, viewport.scrollBy(10))
    }

    @Test
    fun `scrolling stops at the start`() {
        val viewport = viewport()
        viewport.scrollBy(120)
        assertEquals(-120, viewport.scrollBy(-500))
        assertEquals(0, viewport.index)
        assertEquals(0, viewport.offset)
    }

    @Test
    fun `a book shorter than the screen doesn't scroll`() {
        val viewport = viewport(height = total + 100)
        assertEquals(0, viewport.scrollBy(50))
        assertEquals(0, viewport.offset)
    }

    @Test
    fun `measuring blocks above the screen doesn't move anything on it`() {
        val blocks = geometry.map { FakeBlock(it.lines) }
        val viewport = viewport(blocks = blocks)
        viewport.scrollBy(3000)
        val before = (0 until SCREEN step 100).map { viewport.hit(it) }
        for (i in 0 until viewport.index) blocks[i].lines += 3
        assertEquals(before, (0 until SCREEN step 100).map { viewport.hit(it) })
    }

    @Test
    fun `restoring a locator puts its line at the reading top, at every scroll position`() {
        val reader = viewport()
        while (reader.scrollBy(37) == 37) {
            val locator = reader.locator(TOP)
            val restored = viewport().apply { restore(locator, TOP) }
            assertEquals(locator, restored.locator(TOP))
            val position = Locators.resolve(book, locator)
            val index = stream.indexOf(position.chapter, position.block)!!
            val lineTop = restored.topOf(index) + geometry[index].lineTop(geometry[index].lineOf(position.offset))
            // Only the end of the book can keep the line lower than the reading top.
            assertTrue(lineTop == TOP || restored.topOf(stream.size - 1) + geometry.last().height == SCREEN, "line at $lineTop")
        }
    }

    @Test
    fun `a fresh viewport shows the exact same pixels across lines gaps chapters and book ends`() {
        val reader = viewport()
        do {
            val place = reader.readingPlace(TOP)
            val restored = viewport().apply { restore(place, TOP) }
            assertEquals(reader.hit(0), restored.hit(0))
            assertEquals(reader.hit(SCREEN - 1), restored.hit(SCREEN - 1))
            assertEquals(place, restored.readingPlace(TOP))
        } while (reader.scrollBy(13) != 0)
    }

    @Test
    fun `preview after reflow measures just the return passage and leaves the live screen alone`() {
        val original = viewport()
        original.place(5, geometry[5].lineTop(3), TOP + 17)
        val place = original.readingPlace(TOP)
        val wide = geometry.map { FakeBlock((it.lines * CHARS + 16) / 17, chars = 17) }
        val measured = mutableSetOf<Int>()
        val live = Viewport(stream, BlockSource { measured.add(it); wide[it] }).apply {
            height = SCREEN
            show(stream.position(40), TOP)
        }
        val before = live.anchor()
        measured.clear()
        val preview = live.preview(place, TOP)
        assertTrue(measured.none { it == 0 || it >= 40 })
        assertEquals(before, live.anchor())
        assertEquals(place, preview.readingPlace(TOP))
        assertEquals(TOP + 17, preview.topOf(5) + wide[5].lineTop(1))
        live.restore(place, TOP)
        assertEquals(preview.anchor(), live.anchor())
    }

    @Test
    fun `small movements inside the opening margin keep the first line at its exact height`() {
        val blocks = geometry.toMutableList().apply { this[0] = FakeBlock(3, space = 180) }
        val reader = viewport(blocks = blocks)
        val start = reader.readingPlace(TOP)
        reader.scrollBy(7)
        val moved = reader.readingPlace(TOP)
        assertEquals(start.locator, moved.locator)
        assertEquals(113, moved.lineOffset)
        val restored = viewport(blocks = blocks).apply { restore(moved, TOP) }
        assertEquals(reader.hit(0), restored.hit(0))
    }

    @Test
    fun `an offset too large for a shorter window still leaves the passage visible`() {
        val saved = ReadingPlace(Locators.locate(book, Position(0, 5, 30)), 400)
        val restored = viewport(height = 300).apply { restore(saved, TOP) }
        assertEquals(TOP, restored.topOf(5) + geometry[5].lineTop(3))
    }

    @Test
    fun `laying the book out at another width and back returns to the same line`() {
        val narrow = geometry
        val wide = List(stream.size) { i ->
            val length = (stream.block(i) as Paragraph).text.text.length
            FakeBlock((length + 16) / 17, chars = 17)
        }
        var current = narrow
        val viewport = Viewport(stream, BlockSource { current[it] }).also { it.height = SCREEN }
        viewport.place(5, narrow[5].lineTop(3), TOP + 17)
        val start = viewport.locator(TOP)
        assertEquals(Position(0, 5, 30), start.position)

        // A rotation lays the book out again and restores where the reader is, each way, as the reader view does.
        var inset = TOP
        fun relayout(to: List<FakeBlock>, newInset: Int) {
            val here = viewport.readingPlace(inset)
            current = to
            inset = newInset
            viewport.restore(here, inset)
            val line = to[5].lineOf(start.position.offset)
            assertEquals(inset + 17, viewport.topOf(5) + to[5].lineTop(line))
        }
        repeat(3) {
            relayout(wide, 0)
            relayout(narrow, TOP)
        }
        assertEquals(start, viewport.locator(TOP))
        assertEquals(TOP + 17, viewport.topOf(5) + narrow[5].lineTop(3))

        // Once the reader scrolls, the place is wherever the screen is.
        viewport.scrollBy(LINE)
        assertEquals(Position(0, 5, 40), viewport.locator(TOP).position)
    }

    @Test
    fun `the locator is the first line not hidden behind the status bar`() {
        val viewport = viewport()
        viewport.place(5, geometry[5].lineTop(1) + 10, 0)
        // Line 1 of block 5 starts 10 px above the screen; line 2 starts 40 px below, still under the status bar.
        assertEquals(Position(0, 5, 3 * CHARS), viewport.locator(TOP).position)
        assertEquals(Position(0, 5, 2 * CHARS), viewport.locator(0).position)
    }

    @Test
    fun `the line below a point is the first one that starts there, on screen or past its bottom`() {
        val viewport = viewport()
        viewport.place(5, geometry[5].lineTop(1) + 10, 0)
        assertEquals(viewport.locator(TOP).position, viewport.lineBelow(TOP))
        val below = viewport.lineBelow(SCREEN)!!
        val index = stream.indexOf(below.chapter, below.block)!!
        val lineTop = viewport.topOf(index) + geometry[index].lineTop(geometry[index].lineOf(below.offset))
        assertTrue(lineTop >= SCREEN && lineTop < SCREEN + LINE + 20, "line at $lineTop")

        // At the end of the book no line starts below the screen.
        viewport.scrollBy(total)
        assertEquals(null, viewport.lineBelow(SCREEN))
    }

    @Test
    fun `restoring the book's first line shows the book from its top`() {
        val viewport = viewport()
        viewport.scrollBy(500)
        viewport.restore(Locators.locate(book, Position(0, 0, 0)), TOP)
        assertEquals(0, viewport.index)
        assertEquals(0, viewport.offset)
    }

    @Test
    fun `a position in a non-linear chapter shows the next chapter in the stream`() {
        val book = book(listOf(2, 2), listOf(3), listOf(4, 4), linear = listOf(true, false, true))
        val stream = ReadingStream(book)
        val blocks = List(stream.size) { i -> FakeBlock((stream.block(i) as Paragraph).text.text.length / CHARS) }
        val viewport = Viewport(stream, BlockSource { blocks[it] }).also { it.height = 300 }
        viewport.show(Position(1, 0, 15), TOP)
        assertEquals(Position(2, 0, 0), viewport.locator(TOP).position)
    }

    @Test
    fun `a picture taller than the screen is where the reader is while it fills the screen`() {
        val book = Book(
            BookMetadata(title = "Pictures"),
            listOf(Chapter(0, "c.xhtml", blocks = listOf(Paragraph(StyledText("a".repeat(30))), Image("big.png"), Paragraph(StyledText("b".repeat(30)))), wordCount = 0)),
            emptyList(),
        )
        val stream = ReadingStream(book)
        val picture = object : BlockGeometry {
            override val height = SCREEN * 3
            override val lineCount = 1
            override fun lineTop(line: Int) = 0
            override fun lineBottom(line: Int) = height
            override fun lineStart(line: Int) = 0
            override fun lineOf(offset: Int) = 0
        }
        val blocks = listOf(FakeBlock(3), picture, FakeBlock(3))
        val viewport = Viewport(stream, BlockSource { blocks[it] }).also { it.height = SCREEN }
        viewport.place(1, SCREEN, 0)
        assertEquals(Position(0, 1, 0), viewport.locator(TOP).position)
        val saved = viewport.readingPlace(TOP)
        viewport.scrollBy(-SCREEN)
        viewport.restore(saved, TOP)
        assertEquals(Viewport.Hit(1, SCREEN), viewport.hit(0))
    }

    @Test
    fun `hits find the block under a point, above the screen too`() {
        val viewport = viewport()
        viewport.place(10, 25, 0)
        assertEquals(Viewport.Hit(10, 25), viewport.hit(0))
        val above = viewport.hit(-25 - geometry[9].height + 7)
        assertEquals(Viewport.Hit(9, 7), above)
        assertEquals(viewport.topOf(12) + 3, viewport.hit(viewport.topOf(12) + 3).let { viewport.topOf(it.index) + it.y })
    }

    @Test
    fun `resizing directly to a saved place never measures the start of the book`() {
        val measured = mutableSetOf<Int>()
        val viewport = Viewport(stream, BlockSource { i -> measured += i; geometry[i] })
        val saved = ReadingPlace(Locators.locate(book, Position(2, 0, 0)), lineOffset = 0)
        viewport.resize(SCREEN, saved, TOP)
        assertTrue(0 !in measured, "Expected block 0 not to be measured, measured=$measured")
        assertEquals(Position(2, 0, 0), viewport.locator(TOP).position)
    }

    private companion object {
        const val LINE = 50
        const val CHARS = 10
        const val SCREEN = 1000
        const val TOP = 60
    }
}
