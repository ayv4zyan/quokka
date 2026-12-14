package app.quokka.library

import android.content.Intent
import java.util.Locale
import kotlin.io.path.createTempFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BookShortcutsTest {
    @Test
    fun theBookTheAppResumesFinishedBooksAndUnreadBooksStayOffTheLauncher() {
        val books = listOf(
            book("new", openedAt = null, addedAt = 100),
            book("older", openedAt = 10, addedAt = 60),
            book("finished", openedAt = 20, finished = true),
            book("middle", openedAt = 30),
            book("resumed", openedAt = 40),
        )
        val shelf = ShortcutShelf.from(books, 10)
        assertEquals(listOf("middle", "older"), shelf.recent.map { it.first })
        assertEquals(books.map { it.id }.toSet(), shelf.books.keys)
    }

    @Test
    fun whenTheBookReadLastIsFinishedTheAppOpensTheLibrarySoTheNextBookKeepsItsShortcut() {
        val books = listOf(
            book("finished", openedAt = 30, finished = true),
            book("middle", openedAt = 20),
            book("older", openedAt = 10),
        )
        assertEquals(listOf("middle", "older"), ShortcutShelf.from(books, 10).recent.map { it.first })
    }

    @Test
    fun recentBooksBreakTiesByNewestAddedThenByIdAndRespectBothCaps() {
        val books = listOf(
            book("b", openedAt = 30, addedAt = 19),
            book("c", openedAt = 30, addedAt = 20),
            book("a", openedAt = 30, addedAt = 19),
            book("d", openedAt = 20),
            book("e", openedAt = 10),
        )
        // "c" is the book the app resumes.
        assertEquals(listOf("a", "b", "d", "e"), ShortcutShelf.from(books, 10).recent.map { it.first })
        assertEquals(listOf("a", "b"), ShortcutShelf.from(books, 2).recent.map { it.first })
        assertEquals(emptyList(), ShortcutShelf.from(books, 0).recent)
    }

    @Test
    fun labelsUseTheTidiedTitleOrTheAppName() {
        assertEquals("A Book", BookMeta("  A Book\n", null, null).longLabel("Quokka"))
        assertEquals("A Long Book", BookMeta("A\n  Long\tBook", null, null).longLabel("Quokka"))
        assertEquals("Quokka", BookMeta(" \t ", null, null).longLabel("Quokka"))
        assertEquals("Quokka", BookMeta(" \t ", null, null).shortLabel("Quokka"))
    }

    @Test
    fun theShortLabelLeavesOutTheSubtitle() {
        val frankenstein = BookMeta("Frankenstein; Or, The Modern Prometheus", null, null)
        assertEquals("Frankenstein", frankenstein.shortLabel("Quokka"))
        assertEquals("Frankenstein; Or, The Modern Prometheus", frankenstein.longLabel("Quokka"))
        assertEquals("Walden", BookMeta("Walden : or, Life in the Woods", null, null).shortLabel("Quokka"))
        assertEquals("Emma", BookMeta("Emma", null, null).shortLabel("Quokka"))
        // A title that is all subtitle keeps it.
        assertEquals(": An Essay", BookMeta(": An Essay", null, null).shortLabel("Quokka"))
    }

    @Test
    fun savingTheReadersPlaceLeavesTheSnapshotEqualButFinishingABookTakesItsShortcutAway() {
        val resumed = book("resumed", openedAt = 30)
        val opened = book("opened", openedAt = 20)
        val unread = book("unread", openedAt = null)
        val before = ShortcutShelf.from(listOf(resumed, opened, unread), 4)
        assertEquals(before, ShortcutShelf.from(listOf(unread, opened.copy(wordsRead = 500), resumed.copy(wordsRead = 1_000)), 4))
        assertEquals(emptyList(), ShortcutShelf.from(listOf(resumed, opened.copy(finished = true), unread), 4).recent)
    }

    @Test
    fun backfilledTitlesAndCoverChangesReachEvenBooksOutsideTheRecentList() {
        val cover = createTempFile(suffix = ".webp").toFile()
        try {
            val unread = book("unread", openedAt = null)
            val before = ShortcutShelf.from(listOf(unread), 4)
            val described = unread.copy(title = "Described", cover = cover)
            val after = ShortcutShelf.from(listOf(described), 4)
            assertEquals(emptyList(), after.recent)
            assertEquals(BookMeta("Described", cover.path, cover.lastModified()), after.books[unread.id])
            assertNotEquals(before, after)

            assertTrue(cover.setLastModified(cover.lastModified() - 60_000))
            assertNotEquals(after, ShortcutShelf.from(listOf(described), 4))
        } finally {
            cover.delete()
        }
    }

    @Test
    fun removedPinsAreDisabledAndPinsForReaddedBooksAreEnabled() {
        val book = BookMeta("A Book", "/cover.webp", 100)
        assertEquals(PinnedChange.DISABLE, null.pinnedChange(book, enabled = true, labelsMatch = false))
        assertEquals(PinnedChange.ENABLE, book.pinnedChange(book, enabled = false, labelsMatch = true))
    }

    @Test
    fun pinsAreUpdatedOnlyWhenTheirMetadataOrLabelNeedsAnUpdate() {
        val book = BookMeta("A Book", "/cover.webp", 100)
        assertEquals(PinnedChange.KEEP, book.pinnedChange(book, enabled = true, labelsMatch = true))
        assertEquals(PinnedChange.UPDATE, book.pinnedChange(book, enabled = true, labelsMatch = false))
        assertEquals(PinnedChange.UPDATE, book.pinnedChange(null, enabled = true, labelsMatch = true))
        for (published in listOf(book.copy(title = "Old Title"), book.copy(coverPath = null), book.copy(coverLastModified = 80))) {
            assertEquals(PinnedChange.UPDATE, book.pinnedChange(published, enabled = true, labelsMatch = true))
        }
    }

    @Test
    fun initialsSkipPunctuationAndRespectUnicodeAndLocale() {
        assertEquals("E", monogram("emma", Locale.ROOT))
        assertEquals("B", monogram(" ‘…the book’", Locale.ROOT))
        assertEquals("1", monogram(" 1984", Locale.ROOT))
        assertEquals("В", monogram("«война и мир»", Locale.ROOT))
        assertEquals("𐐀", monogram("「𐐨」", Locale.ROOT))
        assertEquals("İ", monogram("istanbul", Locale.forLanguageTag("tr")))
        assertNull(monogram(" “ … — ” "))
    }

    @Test
    fun initialsSkipALeadingArticleAsALibraryFilesBooks() {
        assertEquals("H", monogram("The Hobbit", Locale.ROOT))
        assertEquals("O", monogram("THE ODYSSEY", Locale.ROOT))
        assertEquals("T", monogram("A Tale of Two Cities", Locale.ROOT))
        assertEquals("I", monogram("An  Iliad", Locale.ROOT))
        assertEquals("3", monogram("The 39 Steps", Locale.ROOT))
        // Only a whole word followed by a title is an article.
        assertEquals("T", monogram("Theogony", Locale.ROOT))
        assertEquals("A", monogram("Anna Karenina", Locale.ROOT))
        assertEquals("T", monogram("The", Locale.ROOT))
        assertEquals("T", monogram("The …", Locale.ROOT))
    }

    @Test
    fun onlyANewShortcutLaunchWithAnIdOpensABook() {
        assertEquals("a", shortcutBookId(ACTION_OPEN_BOOK, Intent.FLAG_ACTIVITY_NEW_TASK) { "a" })
        assertNull(shortcutBookId(ACTION_OPEN_BOOK, 0) { null })
        assertNull(shortcutBookId(ACTION_OPEN_BOOK, 0) { " " })
        assertNull(shortcutBookId(Intent.ACTION_VIEW, 0) { error("Only read shortcut extras for shortcut intents") })
        assertNull(shortcutBookId(ACTION_OPEN_BOOK, Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY or Intent.FLAG_ACTIVITY_NEW_TASK) {
            error("Only read shortcut extras for new launches")
        })
    }

    private fun book(
        id: String,
        openedAt: Long?,
        addedAt: Long = 0,
        finished: Boolean = false,
    ) = Shelved(id, id, null, null, null, 1_000, 0, finished, openedAt, addedAt)
}
