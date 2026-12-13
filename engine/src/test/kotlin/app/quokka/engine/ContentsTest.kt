package app.quokka.engine

import app.quokka.engine.TestEpub.Companion.epub3
import app.quokka.engine.position.Contents
import app.quokka.engine.position.ReadingStream
import kotlin.test.Test
import kotlin.test.assertEquals

class ContentsTest {
    /** A cover, then two parts: the first with an introduction before its chapters, the second starting on its first chapter's page. */
    private val stream = ReadingStream(
        epub3(
            "cover.xhtml" to "<p>Cover</p>",
            "part1.xhtml" to "<h1>Part One</h1><p>Before the story begins.</p>",
            "one.xhtml" to "<h2>Chapter One</h2><p>a b c</p>",
            "two.xhtml" to "<h2>Chapter Two</h2><p>d e</p>",
            "three.xhtml" to "<h1>Part Two</h1><h2>Chapter Three</h2><p>f</p>",
            nav = """<nav epub:type="toc"><ol>
                <li><a href="part1.xhtml">Part One</a><ol>
                  <li><a href="one.xhtml">Chapter One</a></li>
                  <li><a href="two.xhtml">Chapter Two</a></li>
                </ol></li>
                <li><a href="three.xhtml">Part Two</a><ol><li><a href="three.xhtml">Chapter Three</a></li></ol></li>
            </ol></nav>""",
        ).convert(),
    )
    private val contents = Contents(stream)

    /** Where file [file] of the book, counted in spine order, starts in the stream. */
    private fun startOf(file: Int) = stream.indexOf(file, 0)!!

    @Test
    fun `the outline lists every entry in the book's order, nested, with the book's title first when the book starts before its first entry`() {
        assertEquals(
            listOf("Test Book" to 0, "Part One" to 0, "Chapter One" to 1, "Chapter Two" to 1, "Part Two" to 0, "Chapter Three" to 1),
            contents.outline.map { it.title to it.depth },
        )
        assertEquals(listOf(0, startOf(1), startOf(2), startOf(3), startOf(4), startOf(4)), contents.outline.map { it.start })
    }

    @Test
    fun `an entry runs until the next one at its depth or above, so a part spans its chapters`() {
        assertEquals(
            listOf(startOf(1), startOf(4), startOf(3), startOf(4), stream.size, stream.size),
            contents.outline.map { it.end },
        )
    }

    @Test
    fun `each entry knows the section it starts, and a section's entry is the most specific one there`() {
        assertEquals(listOf("Test Book", "Part One", "Chapter One", "Chapter Two", "Chapter Three"), contents.sections.map { it.title })
        assertEquals(listOf(0, 1, 2, 3, 4, 4), contents.outline.map { it.section })
        // Part Two and Chapter Three start on the same page; reading there is reading Chapter Three.
        assertEquals(listOf("Test Book", "Part One", "Chapter One", "Chapter Two", "Chapter Three"), contents.sections.indices.map { contents.outline[contents.entryOf(it)].title })
    }

    @Test
    fun `an entry at the top with entries under it is a part`() {
        assertEquals(listOf(false, true, false, false, true, false), contents.outline.map { it.part })
    }

    @Test
    fun `entries the reader can't go to are left out, and what they enclose moves up`() {
        val book = epub3(
            "one.xhtml" to "<h1>One</h1><p>a</p>",
            "notes.xhtml" to """<h1>Notes</h1><p id="n1">A note.</p>""",
            "two.xhtml" to "<h1>Two</h1><p>b</p>",
            "three.xhtml" to "<h1>Three</h1><p>c</p>",
            spineItems = """<itemref idref="c0"/><itemref idref="c1" linear="no"/><itemref idref="c2"/><itemref idref="c3"/>""",
            nav = """<nav epub:type="toc"><ol>
                <li><a href="one.xhtml">Chapter One</a></li>
                <li><a href="notes.xhtml">Notes</a><ol><li><a href="notes.xhtml#n1">Note 1</a></li></ol></li>
                <li><span>Part Two</span><ol>
                  <li><a href="two.xhtml">Chapter Two</a></li>
                </ol></li>
                <li><a href="missing.xhtml">Nowhere</a><ol><li><a href="three.xhtml">Chapter Three</a></li></ol></li>
            </ol></nav>""",
        ).convert()
        val stream = ReadingStream(book)
        val contents = Contents(stream)
        assertEquals(listOf("Chapter One" to 0, "Chapter Two" to 0, "Chapter Three" to 0), contents.outline.map { it.title to it.depth })
        assertEquals(listOf(false, false, false), contents.outline.map { it.part }, "a part without a place of its own isn't one")
        assertEquals(listOf(stream.indexOf(2, 0), stream.indexOf(3, 0), stream.size), contents.outline.map { it.end })
    }

    @Test
    fun `an entry listed out of reading order never spans backwards`() {
        val book = epub3(
            "one.xhtml" to "<h1>One</h1><p>a</p>",
            "two.xhtml" to "<h1>Two</h1><p>b</p>",
            nav = """<nav epub:type="toc"><ol><li><a href="two.xhtml">Two</a></li><li><a href="one.xhtml">One</a></li></ol></nav>""",
        ).convert()
        val stream = ReadingStream(book)
        val outline = Contents(stream).outline
        assertEquals(listOf("Two", "One"), outline.map { it.title })
        assertEquals(outline[0].start, outline[0].end)
        assertEquals(stream.size, outline[1].end)
    }

    @Test
    fun `a book without a usable table of contents is one entry, the whole book`() {
        val book = epub3("a.xhtml" to "<p>just text</p>", nav = """<nav epub:type="toc"><ol></ol></nav>""").convert()
        val stream = ReadingStream(book)
        val contents = Contents(stream)
        assertEquals(listOf("Test Book"), contents.outline.map { it.title })
        assertEquals(0 to stream.size, contents.outline.single().let { it.start to it.end })
        assertEquals(0, contents.entryOf(0))
    }
}
