package app.quokka.pace

import app.quokka.engine.model.Block
import app.quokka.engine.model.Book
import app.quokka.engine.model.BookMetadata
import app.quokka.engine.model.Chapter
import app.quokka.engine.model.Image
import app.quokka.engine.model.Paragraph
import app.quokka.engine.model.Preformatted
import app.quokka.engine.model.StyledText
import app.quokka.engine.model.Table
import app.quokka.engine.position.Contents
import app.quokka.engine.position.Position
import app.quokka.engine.position.ReadingStream
import app.quokka.engine.position.WordIndex
import app.quokka.reader.chrome.Progress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReadingTrackerTest {
    private val prose = Paragraph(StyledText("a ".repeat(500)))
    private fun stream(vararg blocks: Block) = ReadingStream(
        Book(BookMetadata("Book"), listOf(Chapter(0, "text", blocks = blocks.toList(), wordCount = 0)), emptyList()),
    )

    private fun tracker(vararg blocks: Block): ReadingTracker {
        val stream = stream(*blocks)
        return ReadingTracker(stream, Progress(stream, WordIndex(stream), Contents(stream)))
    }

    private fun at(word: Int, ms: Long = 0) = Window(Position(0, 0, word * 2), Position(0, 0, (word + 100) * 2), ms)

    @Test
    fun onlyCountWhatActuallyFitOnScreenAndRejectRapidTraversalAndIdleTime() {
        val reading = tracker(prose)
        fun moved(word: Int, ms: Long) = reading.resolve(at(0), at(word, ms)).interval
        assertNull(moved(0, 40_000))
        assertNull(moved(101, 20_000))
        assertNull(moved(80, 300))
        assertNull(moved(100, 90_001))
        assertNull(moved(20, -1))
        assertNull(moved(1, 89_000))
        assertNull(moved(1, 12_001))
        assertEquals(1, moved(1, 12_000)?.words)
        assertEquals(45, moved(45, 90_000)?.words)
        assertEquals(100, moved(100, 90_000)?.words)
        assertEquals(90_000, moved(100, 90_000)?.ms)
        assertEquals(1, moved(1, 500)?.words)
    }

    @Test
    fun reversingAndRecrossingCannotCountTheSameWordsTwice() {
        val reading = tracker(prose)
        var high = -1
        fun step(a: Int, b: Int) = reading.resolve(at(a), at(b, 10_000), high).also { high = it.high }
        assertEquals(60, step(0, 60).interval?.words)
        assertNull(step(60, 20).interval)
        assertNull(step(20, 45).interval)
        assertNull(step(45, 65).interval)
        assertEquals(35, step(65, 100).interval?.words)
        high = -1
        assertEquals(60, step(0, 60).interval?.words)
    }

    @Test
    fun doNotLearnAcrossPicturesCodeOrTables() {
        for (block in listOf(Image("art"), Preformatted(StyledText("x")), Table(emptyList()), Paragraph(StyledText("word\uFFFC")))) {
            val reader = tracker(Paragraph(StyledText("hello world")), block, prose)
            val from = Window(Position(0, 0), Position(0, 2, 40), 0)
            assertNull(reader.resolve(from, Window(Position(0, 2, 20), null, 15_000)).interval)
        }
    }

    @Test
    fun aMixedCountingUnitIsDetectedWithoutChangingTheIndex() {
        assertFalse(WordIndex(stream(prose)).countsCharacters)
        val index = WordIndex(stream(prose, Paragraph(StyledText("中文"))))
        assertTrue(index.countsCharacters)
        assertEquals(502, index.total)
        assertEquals(500, index.before(1))
    }
}
