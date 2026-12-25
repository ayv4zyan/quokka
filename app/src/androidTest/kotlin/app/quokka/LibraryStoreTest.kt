package app.quokka

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.database.MatrixCursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Looper
import android.provider.OpenableColumns
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.quokka.engine.position.Locator
import app.quokka.engine.position.Position
import app.quokka.library.BookFacts
import app.quokka.library.Books as StoredBooks
import app.quokka.library.Highlight
import app.quokka.library.Highlights
import app.quokka.library.Library
import app.quokka.library.Shelf
import app.quokka.reader.viewport.ReadingPlace
import app.quokka.reader.viewport.ReadingState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The library's database on its own, in a file of its own so the app's books are left alone. */
@RunWith(AndroidJUnit4::class)
class LibraryStoreTest {
    private val context: Context get() = Device.instrumentation.targetContext
    private lateinit var library: Library
    private val directory get() = File(context.cacheDir, "library-store-test")
    private val books get() = StoredBooks(File(directory, "books"))

    private fun shelf() = Shelf(books, library, Highlights(library), context.contentResolver, QuokkaApp.of(context).diskScope)

    @Before
    fun start() {
        context.deleteDatabase(NAME)
        library = Library(context, NAME)
    }

    @After
    fun end() {
        library.close()
        context.deleteDatabase(NAME)
        directory.deleteRecursively()
        File(context.noBackupFilesDir, "$NAME.rebuild").delete()
        context.noBackupFilesDir.listFiles().orEmpty().filter { it.name.startsWith("$NAME.corrupt-") }.forEach { it.deleteRecursively() }
    }

    @Test
    fun onlyDeviceTransferIncludesBookFiles() {
        val rules = mutableMapOf<String, MutableSet<Pair<String, String>>>()
        context.resources.getXml(R.xml.data_extraction_rules).use { xml ->
            var transport = ""
            while (xml.next() != XmlPullParser.END_DOCUMENT) {
                if (xml.eventType != XmlPullParser.START_TAG) continue
                when (xml.depth) {
                    2 -> transport = xml.name
                    3 -> {
                        assertEquals("include", xml.name)
                        rules.getOrPut(transport) { mutableSetOf() }.add(
                            xml.getAttributeValue(null, "domain") to xml.getAttributeValue(null, "path"),
                        )
                    }
                }
            }
        }
        val reading = setOf("database" to ".", "sharedpref" to "reader.xml")
        assertEquals(reading, rules["cloud-backup"])
        assertEquals(reading + ("file" to "books"), rules["device-transfer"])
    }

    @Test
    fun aCorruptDatabaseIsQuarantinedAndItsBooksStillOpen() {
        shelf().load()
        val bytes = Books.epub("Recovered", withCover = true)
        val id = books.add(bytes.inputStream())
        library.describe(id, facts("Before"))
        library.close()
        val damage = ByteArray(8192) { 42 }
        context.getDatabasePath(NAME).writeBytes(damage)

        library = Library(context, NAME)
        val recovered = shelf()
        recovered.load()
        val stored = recovered.state.value.books!!.single()
        assertEquals(id, stored.id)
        assertEquals("Recovered", stored.title)
        assertTrue(stored.cover!!.isFile)
        assertTrue(books.epub(id).readBytes().contentEquals(bytes))
        recovered.open(id).use { assertEquals("Recovered", it.book.metadata.title) }
        val quarantine = context.noBackupFilesDir.listFiles()!!.single { it.name.startsWith("$NAME.corrupt-") }
        assertTrue(File(quarantine, NAME).readBytes().contentEquals(damage))
        assertFalse(library.needsRebuild)
    }

    @Test
    fun recoveryResumesAfterDatabaseCreationAndKeepsAnUnreadableOriginal() {
        val id = books.add(Books.epub("Found", withCover = false).inputStream())
        val unreadable = books.add("unreadable".byteInputStream())
        library.writableDatabase
        library.close()
        library = Library(context, NAME)
        repeat(2) {
            val recovered = shelf()
            recovered.load()
            assertEquals(id, recovered.state.value.books!!.single().id)
            assertEquals("unreadable", books.epub(unreadable).readText())
        }
    }

    @Test
    fun aDatabaseOnlyRestoreHidesMissingBooksUntilReimportAndKeepsAnnotations() {
        val original = Books.epub("Restored", withCover = true)
        val id = books.add(original.inputStream())
        library.describe(id, facts("Before"))
        library.opened(id)
        val place = ReadingState(ReadingPlace(Locator(Position(0, 0, 3), "The", " reader")))
        library.savePosition(id, place, 1, finished = false)
        Highlights(library).add(id, highlight("mine"), emptyList())
        books.remove(id)
        val shelf = shelf()
        shelf.load()
        assertTrue(shelf.state.value.books!!.isEmpty())
        assertNull(shelf.state.value.current)
        val file = File(directory, "original.epub").apply { writeBytes(original) }
        shelf.add(listOf(Uri.fromFile(file)))
        val done = Device.waitFor { shelf.state.value.takeIf { it.adding.isEmpty() } }
        val restored = done.books!!.single()
        assertEquals(id, restored.id)
        assertEquals("Restored", restored.title)
        assertTrue(restored.cover!!.isFile)
        assertEquals(place, library.position(id))
        assertEquals(listOf(highlight("mine")), Highlights(library).inBook(id))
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
        assertEquals(ReadingState(ReadingPlace(Locator(Position(3, 4, 5), "before", "after"))), library.position("a"))
        assertEquals(1, Highlights(library).inBook("a").size)
    }

    @Test
    fun versionThreePlacesGainAnOffsetOnTheNextSave() {
        library.close()
        context.deleteDatabase(NAME)
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(NAME), null).use { db ->
            db.execSQL(
                "CREATE TABLE books (id TEXT PRIMARY KEY, chapter INTEGER, block INTEGER, char_offset INTEGER, " +
                    "quote_before TEXT, quote_after TEXT, words_read INTEGER, finished INTEGER)",
            )
            db.execSQL("INSERT INTO books VALUES ('a', 3, 4, 5, 'before', 'after', 10, 0)")
            db.version = 3
        }
        library = Library(context, NAME)
        val old = ReadingPlace(Locator(Position(3, 4, 5), "before", "after"))
        assertEquals(ReadingState(old), library.position("a"))
        val moved = ReadingState(old.copy(lineOffset = 23, controlsHidden = true, fromSearch = true), listOf(old, old.copy(lineOffset = -12)))
        library.savePosition("a", moved, 10, finished = false)
        assertEquals(moved, library.position("a"))
    }

    @Test
    fun versionFourKeepsTheExactLineAndADamagedPathCannotLoseIt() {
        library.close()
        context.deleteDatabase(NAME)
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(NAME), null).use { db ->
            db.execSQL(
                "CREATE TABLE books (id TEXT PRIMARY KEY, chapter INTEGER, block INTEGER, char_offset INTEGER, " +
                    "quote_before TEXT, quote_after TEXT, words_read INTEGER, finished INTEGER, line_offset INTEGER, controls_hidden INTEGER)",
            )
            db.execSQL("INSERT INTO books VALUES ('a', 3, 4, 5, 'before', 'after', 10, 0, 32, 1)")
            db.version = 4
        }
        library = Library(context, NAME)
        val old = ReadingPlace(Locator(Position(3, 4, 5), "before", "after"), lineOffset = 32, controlsHidden = true)
        assertEquals(ReadingState(old), library.position("a"))
        library.writableDatabase.execSQL("UPDATE books SET return_path = 'broken'")
        assertEquals(ReadingState(old), library.position("a"))
        library.savePosition("a", ReadingState(old, listOf(old.copy(lineOffset = 1))), 10, finished = false)
        library.savePosition("a", ReadingState(old), 10, finished = false)
        assertEquals(ReadingState(old), library.position("a"))
    }

    private fun waitForNextTimestamp() {
        val previous = System.currentTimeMillis()
        Device.waitFor(what = "the next library timestamp") { Unit.takeIf { System.currentTimeMillis() > previous } }
    }

    @Test
    fun aSlowProviderNeverHoldsUpShowingThePickedBooks() {
        val release = CountDownLatch(1)
        val queried = mutableListOf<Uri>()
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "application/octet-stream"
            override fun insert(uri: Uri, values: ContentValues?) = error("Unexpected insert")
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = error("Unexpected delete")
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = error("Unexpected update")

            override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): MatrixCursor {
                check(Looper.myLooper() != Looper.getMainLooper())
                check(release.await(5, TimeUnit.SECONDS))
                queried.add(uri)
                return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf("Picked ${uri.lastPathSegment}.txt")) }
            }
        }
        val app = QuokkaApp.of(context)
        val shelf = Shelf(app.books, library, Highlights(library), ContentResolver.wrap(provider), app.diskScope)
        val uris = listOf("content://test/1".toUri(), "content://test/2".toUri())
        try {
            Device.onMain { shelf.add(uris) }
            assertEquals(2, shelf.state.value.adding.size)
        } finally {
            release.countDown()
        }
        val done = Device.waitFor { shelf.state.value.takeIf { it.adding.isEmpty() } }
        assertEquals(uris, queried)
        assertEquals(listOf("Picked 1.txt", "Picked 2.txt"), done.cantOpen.map { it.fileName })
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
        val place = ReadingState(ReadingPlace(Locator(Position(2, 0, 0), "", "")))
        library.savePosition("a", place, wordsRead = 1000, finished = false)
        assertEquals(TIME_LEFT, library.shelf().single().minutesLeft)

        library.savePosition("a", place, wordsRead = 5000, finished = true)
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
        val place = ReadingState(ReadingPlace(Locator(Position(1, 2, 3), "x", "y")))
        library.savePosition("a", place, wordsRead = 10, finished = false)
        library.describe("a", facts("A, again", cover = File("/cover.webp")))
        val book = library.shelf().single()
        assertEquals("A, again", book.title)
        assertEquals(File("/cover.webp"), book.cover)
        assertEquals(place, library.position("a"))
    }

    @Test
    fun removingABookWhileAnotherIsAddedNeverResurrectsIt() {
        val id = books.add(Books.epub("Gone", withCover = false).inputStream())
        library.describe(id, facts("Gone"))
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "application/octet-stream"
            override fun insert(uri: Uri, values: ContentValues?) = error("Unexpected insert")
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = error("Unexpected delete")
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = error("Unexpected update")
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): MatrixCursor =
                MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf("note.txt")) }
        }
        val app = QuokkaApp.of(context)
        val shelf = Shelf(books, library, Highlights(library), ContentResolver.wrap(provider), app.diskScope)
        shelf.load()
        assertEquals(listOf(id), shelf.state.value.books!!.map { it.id })

        shelf.remove(id)
        shelf.add(listOf("content://test/note".toUri()))

        val done = Device.waitFor { shelf.state.value.takeIf { it.adding.isEmpty() && id !in library } }
        assertTrue("Removed book resurrected: ${done.books}", done.books.orEmpty().none { it.id == id })
    }

    @Test
    fun aBookTakenOutIsKeptWholeUntilTheRemovalIsFinished() {
        val (id, place) = readBook("Kept")
        val shelf = shelf()
        shelf.load()

        shelf.takeOut(id)
        assertEquals(id, shelf.state.value.removed!!.id)
        assertTrue(shelf.state.value.books!!.isEmpty())
        // Reading the database again meanwhile doesn't bring it back.
        shelf.refresh()
        assertTrue(shelf.state.value.books!!.isEmpty())
        assertTrue(books.exists(id))

        shelf.putBack(id)
        assertEquals(id, Device.waitFor { shelf.state.value.books!!.singleOrNull() }.id)
        assertNull(shelf.state.value.removed)
        assertEquals(place, library.position(id))
        assertEquals(listOf(highlight("Kept")), Highlights(library).inBook(id))

        shelf.takeOut(id)
        shelf.finishRemoval("another")
        assertEquals(id, shelf.state.value.removed!!.id)
        shelf.finishRemoval(id)
        Device.waitFor { Unit.takeIf { id !in library && !books.exists(id) } }
        assertNull(shelf.state.value.removed)
        assertTrue(Highlights(library).inBook(id).isEmpty())
    }

    @Test
    fun takingOutAnotherBookFinishesTheFirstAndAddingOneAgainPutsItBack() {
        val (first) = readBook("First")
        val (second, place) = readBook("Second")
        val shelf = shelf()
        shelf.load()
        shelf.takeOut(first)
        shelf.takeOut(second)
        Device.waitFor { Unit.takeIf { first !in library && !books.exists(first) } }
        assertEquals(second, shelf.state.value.removed!!.id)

        val file = books.epub(second).copyTo(File(directory, "second.epub"))
        shelf.add(listOf(Uri.fromFile(file)))
        val done = Device.waitFor { shelf.state.value.takeIf { it.adding.isEmpty() } }
        assertEquals(second, done.books!!.single().id)
        assertNull(done.removed)
        assertEquals(place, library.position(second))
        assertEquals(listOf(highlight("Second")), Highlights(library).inBook(second))
    }

    /** A stored book the reader has a place and a highlight in. */
    private fun readBook(title: String): Pair<String, ReadingState> {
        val id = books.add(Books.epub(title, withCover = false).inputStream())
        library.describe(id, facts(title))
        val place = ReadingState(ReadingPlace(Locator(Position(0, 0, 3), "The", " reader")))
        library.savePosition(id, place, 1, finished = false)
        Highlights(library).add(id, highlight(title), emptyList())
        return id to place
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
