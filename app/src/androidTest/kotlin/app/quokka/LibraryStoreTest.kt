package app.quokka

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.quokka.engine.position.Locator
import app.quokka.engine.position.Position
import app.quokka.library.BookFacts
import app.quokka.library.Highlight
import app.quokka.library.Highlights
import app.quokka.library.Library
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The library's database on its own, in a file of its own so the app's books are left alone. */
@RunWith(AndroidJUnit4::class)
class LibraryStoreTest {
    private val context: Context get() = Device.instrumentation.targetContext
    private lateinit var library: Library

    @Before
    fun start() {
        context.deleteDatabase(NAME)
        library = Library(context, NAME)
    }

    @After
    fun end() {
        library.close()
        context.deleteDatabase(NAME)
    }

    @Test
    fun aVersionTwoLibraryKeepsItsBooksPlacesAndHighlights() {
        library.close()
        context.deleteDatabase(NAME)
        // The schema U1 and U3 shipped: books with their places, and highlights.
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(NAME), null).use { db ->
            db.execSQL(
                "CREATE TABLE books (id TEXT PRIMARY KEY, title TEXT NOT NULL, opened_at INTEGER NOT NULL, chapter INTEGER, block INTEGER, " +
                    "char_offset INTEGER, quote_before TEXT, quote_after TEXT)",
            )
            Highlights.create(db)
            db.execSQL("INSERT INTO books VALUES ('a', 'Frankenstein', 1000, 3, 4, 5, 'before', 'after')")
            db.execSQL("INSERT INTO books VALUES ('b', 'Emma', 2000, NULL, NULL, NULL, NULL, NULL)")
            db.version = 2
        }
        library = Library(context, NAME)
        Highlights(library).add("a", highlight("h"), emptyList())

        val books = library.shelf()
        assertEquals(listOf("b", "a"), books.map { it.id })
        val frankenstein = books.single { it.id == "a" }
        assertEquals("Frankenstein", frankenstein.title)
        assertEquals(1000L, frankenstein.openedAt)
        assertEquals(1000L, frankenstein.addedAt)
        // Not counted yet: the library describes it again on its first start.
        assertNull(frankenstein.words)
        assertEquals(listOf("a", "b"), library.undescribed().sorted())
        assertEquals(Locator(Position(3, 4, 5), "before", "after"), library.position("a"))
        assertEquals(1, Highlights(library).inBook("a").size)
    }

    private fun waitForNextTimestamp() {
        val previous = System.currentTimeMillis()
        Device.waitFor(what = "the next library timestamp") { Unit.takeIf { System.currentTimeMillis() > previous } }
    }

    @Test
    fun theMostRecentlyReadOrAddedBookComesFirst() {
        library.describe("old", facts("Old"))
        waitForNextTimestamp()
        library.describe("new", facts("New"))
        assertEquals(listOf("new", "old"), library.shelf().map { it.id })

        // Opening the older book puts it first; adding it again does too.
        waitForNextTimestamp()
        library.opened("old")
        assertEquals(listOf("old", "new"), library.shelf().map { it.id })
        waitForNextTimestamp()
        assertTrue(library.touch("new"))
        assertEquals(listOf("new", "old"), library.shelf().map { it.id })
        assertFalse(library.touch("absent"))

        // Only opening counts as reading.
        assertEquals("old", library.lastOpened()!!.id)
    }

    @Test
    fun aBookIsFinishedWhileItsPlaceShowsTheEnd() {
        library.describe("a", facts("A", words = 5000))
        library.opened("a")
        val place = Locator(Position(2, 0, 0), "", "")
        library.savePosition("a", place, wordsRead = 1000, finished = false)
        assertEquals(TIME_LEFT, library.shelf().single().minutesLeft)

        library.finished("a")
        val finished = library.shelf().single()
        assertTrue(finished.finished)
        assertEquals(0, finished.minutesLeft)

        // Read again from earlier on, it isn't finished any more.
        library.savePosition("a", place, wordsRead = 1000, finished = false)
        assertFalse(library.shelf().single().finished)
    }

    @Test
    fun removingABookForgetsItsPlaceAndOnlyItsHighlights() {
        val highlights = Highlights(library)
        library.describe("a", facts("A"))
        library.describe("b", facts("B"))
        highlights.add("a", highlight("1"), emptyList())
        highlights.add("b", highlight("2"), emptyList())

        highlights.removeBook("a")
        library.remove("a")

        assertEquals(listOf("b"), library.shelf().map { it.id })
        assertFalse("a" in library)
        assertTrue(highlights.inBook("a").isEmpty())
        assertEquals(1, highlights.inBook("b").size)
    }

    @Test
    fun describingABookAgainKeepsItsPlace() {
        library.describe("a", facts("A"))
        library.opened("a")
        val place = Locator(Position(1, 2, 3), "x", "y")
        library.savePosition("a", place, wordsRead = 10, finished = false)
        library.describe("a", facts("A, again", cover = File("/cover.webp")))
        val book = library.shelf().single()
        assertEquals("A, again", book.title)
        assertEquals(File("/cover.webp"), book.cover)
        assertEquals(place, library.position("a"))
    }

    private fun facts(title: String, words: Int = 1000, cover: File? = null) = BookFacts(title, "Someone", null, cover, words)

    private fun highlight(id: String): Highlight {
        val at = Locator(Position(0, 0, 0), "", "")
        return Highlight(id, at, at.copy(position = Position(0, 0, 4)), "text")
    }

    private companion object {
        const val NAME = "library-test.db"

        /** 4000 words left at 230 words a minute. */
        const val TIME_LEFT = 18
    }
}
