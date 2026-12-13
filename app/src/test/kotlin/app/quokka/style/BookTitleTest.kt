package app.quokka.style

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BookTitleTest {
    @Test
    fun `a title whose letters are all capitals is in capitals, whatever digits and punctuation it has`() {
        assertTrue(inCapitals("CHAPTER XXIV"))
        assertTrue(inCapitals("BOOK TWO: 1805"))
        assertTrue(inCapitals("BOOK SIX: 1808 - 10"))
        assertTrue(inCapitals("I."))
        assertTrue(inCapitals("ÉTÉ"))
        assertTrue(inCapitals("ГЛАВА ПЕРВАЯ"))
    }

    @Test
    fun `a title with any lowercase letter keeps its case`() {
        assertFalse(inCapitals("Chapter 7"))
        assertFalse(inCapitals("Chapter XXIV"))
        assertFalse(inCapitals("LETTER iv"))
        assertFalse(inCapitals("Глава I"))
    }

    @Test
    fun `a title without letters, or with letters that have no case, isn't in capitals`() {
        assertFalse(inCapitals(""))
        assertFalse(inCapitals("1805"))
        assertFalse(inCapitals("* * *"))
        assertFalse(inCapitals("第一章"))
        assertFalse(inCapitals("第一章 I"))
    }
}
