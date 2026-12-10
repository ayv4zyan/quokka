package app.quokka.engine

import app.quokka.engine.TestEpub.Companion.epub3
import app.quokka.engine.position.Contents
import app.quokka.engine.position.Position
import app.quokka.engine.position.ReadingStream
import app.quokka.engine.position.WordIndex
import app.quokka.engine.text.TextStats
import kotlin.test.Test
import kotlin.test.assertEquals

class ProgressTest {
    private val book = epub3(
        "a.xhtml" to "<p>one two three</p><p>four five</p>",
        "notes.xhtml" to "<p>never in the stream</p>",
        "b.xhtml" to "<p>six seven</p><hr/><p>eight nine</p>",
        spineItems = """<itemref idref="c0"/><itemref idref="c1" linear="no"/><itemref idref="c2"/>""",
    ).convert()
    private val stream = ReadingStream(book)
    private val words = WordIndex(stream)

    @Test
    fun `words are counted through the stream, skipping chapters outside it`() {
        assertEquals(9, words.total)
        assertEquals(listOf(0, 3, 5), (0..2).map { words.before(it) })
        assertEquals(9, words.before(stream.size))
    }

    @Test
    fun `a place inside a block counts the words that start before it`() {
        assertEquals(1, words.before(0, 4))
        assertEquals(1, words.before(0, 3))
        // Inside a word, the word has started.
        assertEquals(2, words.before(0, 5))
        assertEquals(3, words.before(0, 100))
        assertEquals(4, words.before(Position(0, 1, 5)))
    }

    @Test
    fun `every word's start counts exactly the words before it`() {
        for (word in 0 until words.total) assertEquals(word, words.before(words.start(word)), "word $word")
    }

    @Test
    fun `a word lands in the block that holds it, never in one without words`() {
        assertEquals(Position(0, 0, 0), words.start(0))
        assertEquals(Position(0, 0, 8), words.start(2))
        assertEquals(Position(0, 1, 5), words.start(4))
        // The scene break between "seven" and "eight" holds no words.
        assertEquals(Position(2, 2, 0), words.start(7))
        assertEquals(words.start(8), words.start(1000))
        assertEquals(words.start(0), words.start(-5))
    }

    @Test
    fun `reading time rounds up to whole minutes`() {
        assertEquals(0, TextStats.minutes(0))
        assertEquals(1, TextStats.minutes(1))
        assertEquals(1, TextStats.minutes(TextStats.WORDS_PER_MINUTE))
        assertEquals(2, TextStats.minutes(TextStats.WORDS_PER_MINUTE + 1))
        assertEquals(6, TextStats.minutes(1300))
    }

    @Test
    fun `word starts follow the same rules as the count`() {
        val text = "It's a well-known fact, 2024. 日本"
        assertEquals(listOf(0, 5, 7, 18, 24, 30, 31, text.length), (0..7).map { TextStats.wordStart(text, it) })
        assertEquals(TextStats.wordCount(text), (0..text.length).count { TextStats.wordStart(text, it) < text.length })
        assertEquals(2, TextStats.wordCount(text, 5, 12))
    }

    @Test
    fun `sections follow the table of contents in reading order`() {
        val contents = Contents(stream)
        assertEquals(listOf("a" to 0, "b" to 2), contents.sections.map { it.title to it.start })
        assertEquals(listOf(2, 5), contents.sections.map { it.end })
        assertEquals(listOf(0, 0, 1, 1, 1), (0 until stream.size).map(contents::sectionAt))
    }

    @Test
    fun `the stretch before the first entry is named after the book`() {
        val book = epub3(
            "cover.xhtml" to "<p>cover</p>",
            "one.xhtml" to "<h1>One</h1><p>text</p>",
            nav = """<nav epub:type="toc"><ol><li><a href="one.xhtml">Chapter One</a></li></ol></nav>""",
        ).convert()
        val contents = Contents(ReadingStream(book))
        assertEquals(listOf("Test Book", "Chapter One"), contents.sections.map { it.title })
        assertEquals(listOf(null, null), contents.sections.map { it.parent })
    }

    @Test
    fun `nested entries flatten under their parent's title, and the most specific of entries at one place wins`() {
        val book = epub3(
            "part.xhtml" to "<h1>Part One</h1>",
            "one.xhtml" to """<h2>One</h2><p>a</p><h3 id="later">Later</h3><p>b</p>""",
            "two.xhtml" to "<h2>Two</h2><p>c</p>",
            nav = """<nav epub:type="toc"><ol>
                <li><a href="part.xhtml">Part One</a><ol>
                  <li><a href="one.xhtml">Chapter One</a><ol><li><a href="one.xhtml#later">Later on</a></li></ol></li>
                </ol></li>
                <li><a href="two.xhtml">Chapter Two</a><ol><li><a href="two.xhtml">Two again</a></li></ol></li>
                <li><a href="missing.xhtml">Nowhere</a></li>
                <li><span>No link</span></li>
            </ol></nav>""",
        ).convert()
        val stream = ReadingStream(book)
        val contents = Contents(stream)
        assertEquals(listOf("Part One", "Chapter One", "Later on", "Two again"), contents.sections.map { it.title })
        // The immediate parent only: "Later on" is in "Chapter One", not "Part One".
        assertEquals(listOf(null, "Part One", "Chapter One", "Chapter Two"), contents.sections.map { it.parent })
        assertEquals("Later on", contents.sections[contents.sectionAt(stream.indexOf(1, 3)!!)].title)
    }

    @Test
    fun `a book without a usable table of contents is one section`() {
        val book = epub3("a.xhtml" to "<p>just text</p>", nav = """<nav epub:type="toc"><ol></ol></nav>""").convert()
        val contents = Contents(ReadingStream(book))
        assertEquals(1, contents.sections.size)
        assertEquals(0, contents.sections.single().start)
    }
}
