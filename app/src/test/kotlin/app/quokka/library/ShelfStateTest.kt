package app.quokka.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ShelfStateTest {
    private fun book(id: String, openedAt: Long?, finished: Boolean = false, words: Int? = 2300, wordsRead: Int = 0) =
        Shelved(id, id, null, null, null, words, wordsRead, finished, openedAt, addedAt = 0)

    @Test
    fun theBookToContinueIsTheOneOpenedLast() {
        val state = ShelfState(books = listOf(book("added", openedAt = null), book("read", openedAt = 20), book("earlier", openedAt = 10)))
        assertEquals("read", state.current?.id)
    }

    @Test
    fun aBookJustFinishedLeavesNothingToContinue() {
        val state = ShelfState(books = listOf(book("finished", openedAt = 20, finished = true), book("earlier", openedAt = 10)))
        assertNull(state.current)
    }

    @Test
    fun booksNeverOpenedLeaveNothingToContinue() {
        assertNull(ShelfState(books = listOf(book("added", openedAt = null))).current)
        assertNull(ShelfState().current)
    }

    @Test
    fun timeLeftCountsTheWordsAfterTheReadersPlace() {
        // 2300 words at 230 a minute, a minute of them read.
        assertEquals(9, book("a", openedAt = 1, wordsRead = 230).minutesLeft)
        // Anything left takes at least a minute.
        assertEquals(1, book("a", openedAt = 1, wordsRead = 2299).minutesLeft)
        assertNull(book("a", openedAt = 1, words = null).minutesLeft)
    }
}
