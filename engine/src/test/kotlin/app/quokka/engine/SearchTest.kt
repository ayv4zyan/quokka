package app.quokka.engine

import app.quokka.engine.TestEpub.Companion.epub3
import app.quokka.engine.model.BlockRange
import app.quokka.engine.model.Book
import app.quokka.engine.model.BookMetadata
import app.quokka.engine.model.Chapter
import app.quokka.engine.model.Paragraph
import app.quokka.engine.model.Stream
import app.quokka.engine.model.StyledText
import app.quokka.engine.position.Contents
import app.quokka.engine.position.Position
import app.quokka.engine.position.ReadingStream
import app.quokka.engine.search.BookSearch
import app.quokka.engine.search.Match
import app.quokka.engine.search.Pattern
import app.quokka.engine.search.Place
import app.quokka.engine.search.Snippet
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SearchTest {
    /** A one-chapter book whose paragraphs are [paragraphs], exactly as given. */
    private fun book(vararg paragraphs: String) = Book(
        BookMetadata("Test Book"),
        listOf(Chapter(0, "ch.xhtml", blocks = paragraphs.map { Paragraph(StyledText(it)) }, wordCount = 0)),
        toc = emptyList(),
    )

    private fun search(book: Book) = ReadingStream(book).let { BookSearch(it, Contents(it)) }

    /** The text each match of [query] covers. */
    private fun found(book: Book, query: String) = search(book).find(query).matches.map(::text)

    private fun text(match: Match) = match.place.text.substring(match.start, match.end)

    @Test
    fun `letter case and accents don't matter`() {
        val book = book("Le Café de Flore.", "A cafe\u0301 au lait.", "CAFE")
        assertEquals(listOf("Café", "cafe\u0301", "CAFE"), found(book, "cafe"))
        assertEquals(listOf("Café", "cafe\u0301", "CAFE"), found(book, "CAFÉ"))
    }

    @Test
    fun `soft hyphens and zero-width characters are ignored`() {
        val book = book("A won\u00ADder\u200Bful day.")
        assertEquals(listOf("won\u00ADder\u200Bful"), found(book, "wonderful"))
    }

    @Test
    fun `words match across line breaks and runs of spaces`() {
        val book = book("Some ice\ncream.", "More ice \t\u00A0 cream.", "No icecream.")
        assertEquals(listOf("ice\ncream", "ice \t\u00A0 cream"), found(book, "ice cream"))
        assertEquals(listOf("ice\ncream", "ice \t\u00A0 cream"), found(book, "  ice\n  cream "))
    }

    @Test
    fun `typographic quotes and apostrophes match straight ones`() {
        val book = book("“Don’t,” she said. ‘Fine.’")
        assertEquals(listOf("Don’t"), found(book, "don't"))
        assertEquals(listOf("“Don’t,”"), found(book, "\"don't,\""))
        assertEquals(listOf("‘Fine.’"), found(book, "'fine.'"))
    }

    @Test
    fun `ligatures and letters that readers spell out match`() {
        val book = book("Cæsar’s ﬁnal œuvre in the Straße.")
        assertEquals(listOf("Cæsar"), found(book, "caesar"))
        assertEquals(listOf("ﬁnal"), found(book, "final"))
        assertEquals(listOf("œuvre"), found(book, "oeuvre"))
        assertEquals(listOf("Straße"), found(book, "strasse"))
    }

    @Test
    fun `several words match as a phrase`() {
        val book = book("The old man and the sea.", "The man was old.")
        assertEquals(listOf("old man"), found(book, "old man"))
        assertEquals(emptyList(), found(book, "man old"))
    }

    @Test
    fun `a few letters find the words they begin, not the middle of words`() {
        val book = book("The Ring brings rings to the ringer.")
        assertEquals(listOf("Ring", "ring", "ring"), found(book, "ring"))
        assertEquals(listOf(4, 16, 29), search(book).find("ring").matches.map { it.start })
    }

    @Test
    fun `in a script written without spaces a match starts anywhere`() {
        val book = book("日本語の漢字を読む。")
        assertEquals(listOf("漢字"), found(book, "漢字"))
    }

    @Test
    fun `no match spans two blocks`() {
        val book = book("It was the end", "start of it")
        assertEquals(emptyList(), found(book, "end start"))
    }

    @Test
    fun `a query of nothing but spaces finds nothing`() {
        val book = book("Some text.")
        assertEquals(emptyList(), found(book, ""))
        assertEquals(emptyList(), found(book, "  \n "))
    }

    @Test
    fun `matches come in reading order, grouped by section of the contents`() {
        val book = epub3(
            "one.xhtml" to "<h1>One</h1><p>A fox ran.</p><p>The fox hid from the fox.</p>",
            "two.xhtml" to "<h1>Two</h1><p>No animals here.</p>",
            "three.xhtml" to "<h1>Three</h1><p>Foxes sleep.</p>",
        ).convert()
        val results = search(book).find("fox")
        assertEquals(listOf("one" to 3, "three" to 1), results.groups.map { it.title to it.matches.size })
        assertEquals(results.matches, results.groups.flatMap { it.matches })
        val places = results.matches.map { assertIs<Place.Text>(it.place) }
        assertEquals(listOf(1, 2, 2, 6), places.map { it.index })
        assertEquals(listOf(Position(0, 1, 2), Position(0, 2, 4), Position(0, 2, 21), Position(2, 1, 0)), results.matches.map { Position(it.place.chapter, it.place.block, it.start) })
    }

    @Test
    fun `a note's matches come after the text that refers to it, marked as notes`() {
        val book = epub3(
            "ch.xhtml" to """<p>Before the river.</p><p id="r1">The river<a epub:type="noteref" href="#n1">1</a> runs south.</p>
                <aside epub:type="footnote" id="n1"><p>The river is called the Chattooga.</p><p>Its river bed is rock.</p></aside>
                <p>After the river.</p>""",
        ).convert()
        val results = search(book).find("river")
        val matches = results.matches
        assertEquals(listOf("Text", "Text", "Note", "Note", "Text"), matches.map { it.place::class.simpleName })
        assertEquals(listOf("ch" to 5), results.groups.map { it.title to it.matches.size })
        val note = assertIs<Place.Note>(matches[2].place)
        assertEquals(BlockRange(0, 0, 2, Stream.NOTES), note.note)
        assertEquals(Position(0, 1, 9), note.reference)
        assertEquals(1, assertIs<Place.Note>(matches[3].place).block)
    }

    @Test
    fun `a note nothing refers to comes after its chapter's text`() {
        val book = epub3(
            "a.xhtml" to """<p>A stone.</p><aside epub:type="footnote" id="n1"><p>A stone in a note.</p></aside><p>Another stone.</p>""",
            "b.xhtml" to """<p>The last stone.</p>""",
        ).convert()
        val matches = search(book).find("stone").matches
        assertEquals(listOf("Text", "Text", "Note", "Text"), matches.map { it.place::class.simpleName })
        assertEquals(null, assertIs<Place.Note>(matches[2].place).reference)
    }

    @Test
    fun `documents outside the reading order come last, each under its own title`() {
        val book = epub3(
            "a.xhtml" to "<p>A term.</p>",
            "glossary.xhtml" to "<p>Term: a word for a thing.</p>",
            "b.xhtml" to "<p>Another term.</p>",
            spineItems = """<itemref idref="c0"/><itemref idref="c1" linear="no"/><itemref idref="c2"/>""",
        ).convert()
        val results = search(book).find("term")
        assertEquals(listOf("a", "b", "glossary"), results.groups.map { it.title })
        val document = assertIs<Place.Document>(results.matches.last().place)
        assertEquals(1, document.chapter)
        assertEquals(0, document.block)
    }

    @Test
    fun `a snippet cuts at whole words and reads as one line`() {
        val text = "It was a bright cold day in April, and the clocks were\nstriking thirteen. Winston Smith, his chin nuzzled " +
            "into his breast in an effort to escape the vile wind, slipped quickly through the glass doors of Victory Mansions."
        val start = text.indexOf("thirteen")
        val snippet = Snippet.around(text, start, start + "thirteen".length)
        assertEquals("thirteen", snippet.text.substring(snippet.start, snippet.end))
        assertTrue(snippet.text.startsWith("…in April"), snippet.text)
        assertTrue(snippet.text.endsWith(" slipped…"), snippet.text)
        assertTrue("were striking" in snippet.text, snippet.text)
        assertTrue(snippet.text.length <= Snippet.LENGTH + 2, snippet.text)
    }

    @Test
    fun `a snippet of a short block is the whole block`() {
        val snippet = Snippet.around("A sh\u00ADort one.", 2, 8)
        assertEquals("A short one.", snippet.text)
        assertEquals("short", snippet.text.substring(snippet.start, snippet.end))
    }

    @Test
    fun `a search that is no longer wanted stops`() {
        class Stop : RuntimeException()
        val search = search(book("fox fox fox fox"))
        var checks = 0
        assertFailsWith<Stop> { search.find("fox") { if (++checks == 2) throw Stop() } }
        assertEquals(2, checks)
    }

    @Test
    fun `a pattern finds its matches in text that isn't folded`() {
        val text = "Café and CAFE\u0301s, not encafe."
        assertEquals(listOf(0..3, 9..13), Pattern("cafe").findIn(text))
    }
}
