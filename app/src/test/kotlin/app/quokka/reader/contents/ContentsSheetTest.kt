package app.quokka.reader.contents

import app.quokka.engine.position.Contents.Entry
import kotlin.test.Test
import kotlin.test.assertEquals

class ContentsSheetTest {
    /** A preface, then a part of five chapters, then another part of two. */
    private val outline = listOf(
        entry("Preface", depth = 0),
        entry("BOOK ONE", depth = 0, part = true),
        entry("CHAPTER I", depth = 1),
        entry("CHAPTER II", depth = 1),
        entry("CHAPTER III", depth = 1),
        entry("CHAPTER IV", depth = 1),
        entry("CHAPTER V", depth = 1),
        entry("BOOK TWO", depth = 0, part = true),
        entry("CHAPTER I", depth = 1),
        entry("CHAPTER II", depth = 1),
    )

    private fun entry(title: String, depth: Int, part: Boolean = false) = Entry(title, depth, start = 0, end = 0, section = 0, part = part)

    @Test
    fun `the sheet opens two entries above the reader's`() {
        assertEquals(3, firstShown(outline, current = 5))
        assertEquals(4, firstShown(outline, current = 6))
    }

    @Test
    fun `the sheet never opens above the heading of the reader's part`() {
        assertEquals(1, firstShown(outline, current = 2))
        assertEquals(1, firstShown(outline, current = 3))
        assertEquals(7, firstShown(outline, current = 8))
    }

    @Test
    fun `a part that is the reader's entry opens at its heading`() {
        assertEquals(7, firstShown(outline, current = 7))
        assertEquals(1, firstShown(outline, current = 1))
    }

    @Test
    fun `entries outside parts open two above, from the start at the least`() {
        assertEquals(0, firstShown(outline, current = 0))
        val chapters = List(5) { entry("Chapter ${it + 1}", depth = 0) }
        assertEquals(0, firstShown(chapters, current = 1))
        assertEquals(2, firstShown(chapters, current = 4))
    }
}
