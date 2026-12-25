package app.quokka.reader.selection

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WordsTest {
    private fun words(text: String) = Words(text, Locale.ENGLISH)

    /** The word a finger at the "|" in [marked] selects. */
    private fun wordAt(marked: String): String? {
        val offset = marked.indexOf('|')
        val text = marked.removeRange(offset, offset + 1)
        return words(text).at(offset)?.let { text.substring(it.start, it.end) }
    }

    @Test
    fun `a finger on a word selects the whole word`() {
        assertEquals("rejoice", wordAt("You will rej|oice to hear"))
        assertEquals("rejoice", wordAt("You will |rejoice to hear"))
        assertEquals("rejoice", wordAt("You will rejoice| to hear"))
    }

    @Test
    fun `a formula is one word whatever is in it`() {
        val text = "Let mc² + 1 be"
        val words = Words(text, Locale.ENGLISH, listOf(Word(4, 11)))
        for (offset in 4..11) assertEquals(Word(4, 11), words.at(offset), "at $offset")
        for (offset in 5..7) assertEquals(4, words.snapStart(offset))
        for (offset in 8..10) assertEquals(11, words.snapEnd(offset))
        assertEquals(Word(0, 3), words.at(1))
    }

    @Test
    fun `punctuation around a word is never selected`() {
        assertEquals("Hello", wordAt("“Hel|lo,” she said."))
        assertEquals("said", wordAt("“Hello,” she sa|id."))
        assertEquals("evil", wordAt("with such (ev|il) forebodings"))
    }

    @Test
    fun `a finger on punctuation selects the word it clings to`() {
        assertEquals("said", wordAt("she said.|”"))
        assertEquals("said", wordAt("she said.”|"))
        assertEquals("Hello", wordAt("“|Hello"))
    }

    @Test
    fun `a finger on a lone dash between spaces selects nothing`() {
        assertNull(wordAt("one —| two"))
    }

    @Test
    fun `apostrophes inside a word keep it whole`() {
        assertEquals("children's", wordAt("the chil|dren's books"))
        assertEquals("don't", wordAt("I do|n't know"))
    }

    @Test
    fun `a soft hyphen inside a word keeps it whole`() {
        assertEquals("beau­ti­ful", wordAt("a beau­ti|­ful day"))
    }

    @Test
    fun `the search for a word stays on the finger's line`() {
        val text = "end.\nNext"
        val words = words(text)
        assertNull(words.at(4, lineStart = 4, lineEnd = 4))
        assertEquals(Word(0, 3), words.at(4, lineStart = 0, lineEnd = 4))
        // Touching the end of a wrapped line never grabs the first word of the next line.
        val wrapped = "hello world"
        assertNull(words(wrapped).at(6, lineStart = 0, lineEnd = 6))
        assertEquals(Word(0, 5), words("hello\nworld").at(5, lineStart = 0, lineEnd = 5))
    }

    @Test
    fun `a selection end snaps to the nearer edge of the word it cuts and leaves spaces out`() {
        val text = "one two three"
        val words = words(text)
        assertEquals(7, words.snapEnd(6))
        assertEquals(3, words.snapEnd(5))
        assertEquals(3, words.snapEnd(4))
        assertEquals(7, words.snapEnd(7))
        assertEquals(13, words.snapEnd(13))
    }

    @Test
    fun `a selection start snaps to the nearer edge of the word it cuts and leaves spaces out`() {
        val text = "one two three"
        val words = words(text)
        assertEquals(4, words.snapStart(5))
        assertEquals(8, words.snapStart(6))
        assertEquals(4, words.snapStart(3))
        assertEquals(0, words.snapStart(0))
    }

    @Test
    fun `a selection end on punctuation keeps the punctuation`() {
        val text = "the end. Then"
        assertEquals(8, words(text).snapEnd(8))
        assertEquals(8, words(text).snapEnd(9))
    }

    @Test
    fun `counting words ignores punctuation and spaces`() {
        assertEquals(1, words("“Hello,”").count())
        assertEquals(6, words("It was the best of times.").count())
        assertEquals(0, words(" — ").count())
        assertEquals(2, words("It was the best").count(3, 10))
    }
}
