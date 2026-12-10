package app.quokka.engine

import app.quokka.engine.convert.EpubConverter
import app.quokka.engine.epub.EpubException
import app.quokka.engine.model.Block
import app.quokka.engine.model.BlockRange
import app.quokka.engine.model.Book
import app.quokka.engine.model.Heading
import app.quokka.engine.model.Image
import app.quokka.engine.model.InternalTarget
import app.quokka.engine.model.Link
import app.quokka.engine.model.NoteRef
import app.quokka.engine.model.Paragraph
import app.quokka.engine.model.Preformatted
import app.quokka.engine.model.SceneBreak
import app.quokka.engine.model.Stream
import app.quokka.engine.model.StyledText
import app.quokka.engine.model.Table
import app.quokka.engine.model.TocEntry
import app.quokka.engine.position.Contents
import app.quokka.engine.position.ReadingStream
import app.quokka.engine.search.BookSearch
import app.quokka.engine.search.Folding
import app.quokka.engine.search.Place
import app.quokka.engine.storage.BookCodec
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.TestFactory
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Converts every EPUB in the corpus (see scripts/fetch-corpus.sh) and checks that the result is
 * whole: every chapter has content, every link and table-of-contents entry points inside the book,
 * and the book survives storage unchanged.
 */
@Tag("corpus")
class CorpusTest {
    @TestFactory
    fun corpus(): List<DynamicTest> {
        val directory = File(System.getProperty("quokka.corpus") ?: "corpus")
        val books = directory.walkTopDown().filter { it.isFile && it.extension.equals("epub", ignoreCase = true) }.sorted().toList()
        assumeTrue(books.isNotEmpty(), "No corpus found in $directory; run scripts/fetch-corpus.sh")
        return books.map { file -> DynamicTest.dynamicTest(file.relativeTo(directory).path) { check(file) } }
    }

    private fun check(file: File) {
        val started = System.nanoTime()
        val book = try {
            EpubConverter.convert(file)
        } catch (e: EpubException.FixedLayout) {
            println("SKIP ${file.name}: fixed layout")
            return
        } catch (e: EpubException.DrmProtected) {
            println("SKIP ${file.name}: DRM")
            return
        }
        val millis = (System.nanoTime() - started) / 1_000_000

        assertTrue(book.metadata.title.isNotBlank(), "title")
        assertTrue(book.chapters.isNotEmpty(), "chapters")
        book.chapters.forEach { assertTrue(it.blocks.isNotEmpty(), "chapter ${it.index} is empty") }
        assertTrue(book.chapters.sumOf { it.wordCount } > 0, "words")
        assertTrue(book.toc.isNotEmpty(), "table of contents")

        fun checkRange(range: BlockRange, what: String) {
            val chapter = book.chapters.getOrNull(range.chapter) ?: fail("$what points to chapter ${range.chapter}")
            val stream = if (range.stream == Stream.MAIN) chapter.blocks else chapter.notes
            assertTrue(range.start in stream.indices && range.end in range.start + 1..stream.size, "$what points outside chapter ${range.chapter}: $range")
        }

        fun checkText(text: StyledText, where: String) {
            for (span in text.spans) {
                assertTrue(span.start in 0 until span.end && span.end <= text.text.length, "span outside text at $where")
                when (val style = span.style) {
                    is Link -> (style.target as? InternalTarget)?.let { checkRange(it.range, "link at $where") }
                    is NoteRef -> checkRange(style.target, "note at $where")
                    else -> Unit
                }
            }
        }

        fun checkBlock(block: Block, where: String) {
            when (block) {
                is Paragraph -> checkText(block.text, where)
                is Heading -> checkText(block.text, where)
                is Preformatted -> checkText(block.text, where)
                is Table -> block.rows.forEach { row -> row.cells.forEach { checkText(it.text, where) } }
                else -> Unit
            }
        }

        for (chapter in book.chapters) {
            chapter.blocks.forEachIndexed { i, block -> checkBlock(block, "${chapter.index}:$i") }
            chapter.notes.forEachIndexed { i, block -> checkBlock(block, "${chapter.index}:note $i") }
        }
        fun walk(entries: List<TocEntry>) {
            for (entry in entries) {
                entry.target?.let { checkRange(it, "toc '${entry.title}'") }
                walk(entry.children)
            }
        }
        walk(book.toc)

        val encoded = BookCodec.encode(book)
        assertEquals(book, BookCodec.decode(encoded), "storage round trip")
        checkSearch(book)

        val blocks = book.chapters.flatMap { it.blocks }
        val notes = book.chapters.sumOf { it.notes.size }
        println(
            "OK   ${file.name}: ${millis}ms, ${book.chapters.size} chapters, ${blocks.size} blocks " +
                "(${blocks.count { it is Heading }} headings, ${blocks.count { it is Image }} images, ${blocks.count { it is SceneBreak }} breaks, " +
                "${blocks.count { it is Table }} tables), $notes hidden notes, ${book.toc.size} toc, ${book.chapters.sumOf { it.wordCount }} words, " +
                "${encoded.size / 1024} KiB stored",
        )
    }

    /** The whole book can be searched: a word from the middle of the text finds its own block, and every match reads as the word. */
    private fun checkSearch(book: Book) {
        val stream = ReadingStream(book)
        val search = BookSearch(stream, Contents(stream))
        val (index, word) = (stream.size / 2 until stream.size).firstNotNullOfOrNull { index ->
            WORD.find(stream.block(index).plainText())?.let { index to it.value }
        } ?: return
        val matches = search.find(word).matches
        assertTrue(matches.any { (it.place as? Place.Text)?.index == index }, "searching for \"$word\" misses block $index")
        for (match in matches) {
            val found = match.place.text.substring(match.start, match.end)
            assertTrue(Folding.fold(found).startsWith(Folding.fold(word)), "\"$found\" found for \"$word\"")
        }
    }

    private companion object {
        val WORD = Regex("""\p{L}{4,}""")
    }
}
