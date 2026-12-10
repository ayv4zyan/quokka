package app.quokka.reader.access

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SegmentsTest {
    private val text = "It was a dark, stormy night.\nThe end."
    private val segments = Segments(text, Locale.ENGLISH, intArrayOf(0, 15, 29))

    private fun Segment?.text() = this?.let { text.substring(it.start, it.end) }

    @Test
    fun wordsSkipSpacesAndPunctuation() {
        assertEquals("It", segments.following(Granularity.WORD, 0).text())
        assertEquals("dark", segments.following(Granularity.WORD, 8).text())
        assertEquals("stormy", segments.following(Granularity.WORD, 13).text())
        assertEquals("night", segments.preceding(Granularity.WORD, 28).text())
        assertEquals("It", segments.preceding(Granularity.WORD, 2).text())
        assertNull(segments.following(Granularity.WORD, text.length))
        assertNull(segments.preceding(Granularity.WORD, 0))
    }

    @Test
    fun aStepFromInsideAWordFinishesIt() {
        assertEquals("ark", segments.following(Granularity.WORD, 10).text())
        assertEquals("da", segments.preceding(Granularity.WORD, 11).text())
    }

    @Test
    fun theWordACursorRestsOnIsWhole() {
        assertEquals("dark", segments.at(Granularity.WORD, 10).text())
        assertEquals("dark", segments.at(Granularity.WORD, 13).text())
        assertNull(segments.at(Granularity.WORD, 14))
    }

    @Test
    fun charactersKeepClustersWhole() {
        val accented = Segments("été", Locale.FRENCH, intArrayOf(0))
        assertEquals(Segment(0, 2), accented.following(Granularity.CHARACTER, 0))
        assertEquals(Segment(2, 3), accented.following(Granularity.CHARACTER, 2))
        assertEquals(Segment(0, 2), accented.preceding(Granularity.CHARACTER, 2))
    }

    @Test
    fun linesFollowTheLayout() {
        assertEquals("It was a dark, ", segments.following(Granularity.LINE, 0).text())
        assertEquals("stormy night.\n", segments.following(Granularity.LINE, 15).text())
        assertEquals("The end.", segments.following(Granularity.LINE, 29).text())
        assertEquals("stormy night.\n", segments.preceding(Granularity.LINE, 29).text())
    }

    @Test
    fun paragraphsAreRunsBetweenLineBreaks() {
        assertEquals("It was a dark, stormy night.", segments.following(Granularity.PARAGRAPH, 0).text())
        assertEquals("The end.", segments.following(Granularity.PARAGRAPH, 28).text())
        assertEquals("It was a dark, stormy night.", segments.preceding(Granularity.PARAGRAPH, 29).text())
    }
}
