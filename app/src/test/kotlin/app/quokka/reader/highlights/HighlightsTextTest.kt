package app.quokka.reader.highlights

import kotlin.test.Test
import kotlin.test.assertEquals

class HighlightsTextTest {
    @Test
    fun `highlights share as the book, then each chapter's passages under its title`() {
        assertEquals(
            "Frankenstein by Mary Shelley\n\n\nLetter 1\n\nFirst.\n\nSecond,\nin two lines.\n\n\nChapter 5\n\nThird.\n",
            highlightsText(
                "Frankenstein by Mary Shelley",
                listOf("Letter 1" to "First.", "Letter 1" to " Second,\nin two lines.\n", "Chapter 5" to "Third."),
            ),
        )
    }
}
