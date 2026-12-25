package app.quokka

import android.graphics.Bitmap
import android.graphics.Color
import android.provider.OpenableColumns
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.createBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import app.quokka.Device.flingForward
import app.quokka.Device.launch
import app.quokka.Device.library
import app.quokka.Device.onMain
import app.quokka.Device.openFromAnotherApp
import app.quokka.Device.reader
import app.quokka.Device.screenshot
import app.quokka.Device.settled
import app.quokka.Device.ui
import app.quokka.Device.waitFor
import app.quokka.engine.position.Locator
import app.quokka.engine.position.Locators
import app.quokka.engine.position.Position
import app.quokka.engine.position.ReadingStream
import app.quokka.library.BookFacts
import app.quokka.library.BookFileProvider
import app.quokka.library.Highlight
import app.quokka.library.TAG_ADD
import app.quokka.library.TAG_ADDING
import app.quokka.library.TAG_BOOK
import app.quokka.library.TAG_CANT_OPEN
import app.quokka.library.TAG_CONTINUE
import app.quokka.library.TAG_EMPTY
import app.quokka.library.TAG_REMOVE
import app.quokka.library.TAG_SHARE
import app.quokka.library.TAG_SHEET
import app.quokka.library.coverColor
import app.quokka.reader.ReaderView
import app.quokka.reader.chrome.TAG_BAR
import app.quokka.reader.chrome.TAG_TIME_LEFT
import app.quokka.style.Theme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/** The library, driven through the real UI: adding books, covers, the way back from a book, removing and finishing books. */
@RunWith(AndroidJUnit4::class)
class LibraryTest {
    private val app get() = QuokkaApp.of(Device.instrumentation.targetContext)

    @Before
    fun startEmpty() = Device.emptyLibrary()

    @Test
    fun theFirstStartShowsTheEmptyLibrary() {
        launch()
        library()
        assertNotNull("No empty state", ui.wait(Until.findObject(By.res(TAG_EMPTY)), 5_000))
        assertNotNull(ui.findObject(By.res(TAG_ADD)))
        screenshot("library-empty")
    }

    @Test
    fun booksAddedThroughThePickerShowAtOnceAndBecomeTheirCovers() {
        launch()
        library()
        ui.wait(Until.findObject(By.res(TAG_ADD)), 5_000).click()
        Picker.pickFromDownloads(Books.FRANKENSTEIN, Books.LINEAR_ALGEBRA, Books.DAMAGED)

        // Each book shows at once, gently, while it is converted.
        assertNotNull("No book being added", ui.wait(Until.findObject(By.res(TAG_ADDING)), 5_000))
        screenshot("library-adding")

        // A file that isn't a book is explained under its name, and doesn't stay. It waits its turn behind the two books.
        assertNotNull("No explanation", ui.wait(Until.findObject(By.res(TAG_CANT_OPEN)), Device.CONVERTING_MS))
        assertNotNull(ui.findObject(By.text(Books.DAMAGED)))
        assertNotNull(ui.findObject(By.textContains("damaged")))
        screenshot("library-cant-open")
        ui.pressBack()
        assertTrue(ui.wait(Until.gone(By.res(TAG_CANT_OPEN)), 5_000))
        assertTrue(ui.wait(Until.gone(By.res(TAG_ADDING)), Device.CONVERTING_MS))

        val books = app.library.shelf()
        assertEquals(2, books.size)
        assertEquals(app.library.ids(), app.books.ids().toSet())
        val frankenstein = books.single { it.title.startsWith(Books.FRANKENSTEIN_TITLE) }
        val algebra = books.single { it.title == Books.LINEAR_ALGEBRA_TITLE }
        // The cover picture is decoded once into a thumbnail beside the book; a book without one has none.
        assertTrue(frankenstein.cover!!.isFile)
        assertEquals(File(app.books.epub(frankenstein.id).parentFile, "cover.webp"), frankenstein.cover)
        assertNull(algebra.cover)
        assertNotNull(frankenstein.author)
        assertTrue("${frankenstein.words} words", frankenstein.words!! > 50_000)

        // On screen, the coverless book gets a typographic cover in its own color, never a grey box.
        val coverless = tile(Books.LINEAR_ALGEBRA_TITLE)
        val pictured = tile(Books.FRANKENSTEIN_TITLE)
        screenshot("library-grid")
        val shot = Device.pixels()
        val typeset = coverless.visibleBounds
        // Between the cover's edge and its thin frame, low down, where no type is.
        val ink = shot.getPixel(typeset.left + typeset.width() / 40, typeset.top + typeset.width() * 5 / 4)
        assertClose(coverColor(algebra.id).toArgb(), ink)
        // The picture cover is a picture: many colors, not one.
        val picture = pictured.visibleBounds
        val colors = (1..9).flatMap { x -> (1..9).map { y -> shot.getPixel(picture.left + picture.width() * x / 10, picture.top + picture.width() * 3 / 2 * y / 10) } }.toSet()
        assertTrue("${colors.size} colors in the cover picture", colors.size > 20)
        shot.recycle()
    }

    @Test
    fun aJumpAndFlingSaveTheExactLineWhileTheBookStaysOpen() {
        openFromAnotherApp(Books.FRANKENSTEIN)
        val view = reader(Books.FRANKENSTEIN_TITLE)
        val id = app.library.lastOpened()!!.id
        onMain { view.jumpTo(Position(8, 2)) }
        val jumped = settled(view)
        waitFor(what = "the jump to be saved") { app.library.position(id)?.place?.locator?.takeIf { it == jumped } }

        // A short scroll toward the start moves the same line a few pixels down.
        Device.readOn(-Device.px(12f).toInt())
        assertEquals(jumped, settled(view))
        val distance = checkNotNull(onMain { view.lineTopOf(jumped.position) }) - Device.readingTop(view)
        assertTrue(distance > 0)
        waitFor(what = "the changed offset to be saved") { app.library.position(id)?.place?.takeIf { it.locator == jumped && it.lineOffset == distance } }

        flingForward()
        val scrolled = settled(view)
        assertTrue(scrolled != jumped)
        waitFor(what = "the final line of the fling to be saved") { app.library.position(id)?.place?.locator?.takeIf { it == scrolled } }
        assertTrue(onMain { view.goBack() })
        val returned = settled(view)
        waitFor(what = "the return to be saved") { app.library.position(id)?.place?.locator?.takeIf { it == returned } }
    }

    @Test
    fun failedReconversionKeepsTheBookPlaceAndHighlightsUntilTheOriginalIsRestored() {
        openFromAnotherApp(Books.FRANKENSTEIN)
        val view = reader(Books.FRANKENSTEIN_TITLE)
        Device.restoreAt(view, Position(8, 2))
        val place = settled(view)
        val id = app.library.lastOpened()!!.id
        val end = Locators.locate(view.book!!, place.position.copy(offset = place.position.offset + 3))
        val highlight = Highlight("saved", place, end, place.after.take(3))
        app.highlights.add(id, highlight, emptyList())
        backToLibrary()
        waitFor { app.library.position(id)?.place?.locator?.takeIf { it == place } }

        // Force a fresh conversion of an existing book whose local copy is no longer readable.
        val epub = app.books.epub(id)
        val converted = File(epub.parentFile, "book.qk")
        converted.writeText("old format")
        epub.writeText("damaged copy")
        tile(Books.FRANKENSTEIN_TITLE).click()
        assertNotNull(ui.wait(Until.findObject(By.textContains("place and highlights are safe")), 5_000))
        assertEquals("damaged copy", epub.readText())
        assertEquals("old format", converted.readText())
        assertEquals(place, app.library.position(id)?.place?.locator)
        assertEquals(listOf(highlight), app.highlights.inBook(id))
        ui.pressBack()
        assertTrue(ui.wait(Until.gone(By.res(TAG_CANT_OPEN)), 5_000))

        openFromAnotherApp(Books.FRANKENSTEIN)
        assertEquals(place, settled(reader(Books.FRANKENSTEIN_TITLE)))
        assertEquals(setOf(id), app.library.ids())
        assertEquals(listOf(highlight), app.highlights.inBook(id))
    }

    @Test
    fun addingABookAgainOnlyBringsItToTheTop() {
        openFromAnotherApp(Books.GEORGIA)
        reader(Books.GEORGIA_TITLE)
        openFromAnotherApp(Books.FRANKENSTEIN)
        reader(Books.FRANKENSTEIN_TITLE)
        backToLibrary()
        assertTrue(app.library.shelf().first().title.startsWith(Books.FRANKENSTEIN_TITLE))

        ui.findObject(By.res(TAG_ADD)).click()
        Picker.pickFromDownloads(Books.GEORGIA)
        waitFor { app.library.shelf().first().title.takeIf { it.startsWith(Books.GEORGIA_TITLE) } }
        assertEquals(2, app.library.shelf().size)
        assertEquals(2, app.books.ids().size)
        screenshot("library-added-again")
    }

    @Test
    fun backFromABookGoesToTheLibraryAndBackFromTheLibraryLeaves() {
        openFromAnotherApp(Books.FRANKENSTEIN)
        settled(reader(Books.FRANKENSTEIN_TITLE))
        backToLibrary()
        val current = ui.wait(Until.findObject(By.res(TAG_CONTINUE)), 5_000)
        assertNotNull("No book to continue", current)
        assertTrue(hasText(current, Books.FRANKENSTEIN_TITLE))
        screenshot("library-continue")

        ui.pressBack()
        assertTrue("The library is still open", ui.wait(Until.gone(By.pkg(PACKAGE)), 5_000))
    }

    @Test
    fun aBackGestureShowsTheLibraryUnderTheBookAsItGoes() {
        openFromAnotherApp(Books.FRANKENSTEIN)
        val view = reader(Books.FRANKENSTEIN_TITLE)
        hideChrome(view)
        val activity = onMain { ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single() as ComponentActivity }
        val back = activity.onBackPressedDispatcher
        val x = ui.displayWidth / 3f
        val y = ui.displayHeight / 2f
        onMain { back.dispatchOnBackStarted(BackEventCompat(0f, y, 0f, BackEventCompat.EDGE_LEFT)) }
        for (step in 1..10) {
            onMain { back.dispatchOnBackProgressed(BackEventCompat(x * step / 10, y, step / 10f, BackEventCompat.EDGE_LEFT)) }
            Device.pace(16)
        }
        // Held part way: the library shows around the book, which has drawn back.
        assertTrue("The library isn't under the book", ui.wait(Until.hasObject(By.res(TAG_CONTINUE)), 5_000))
        screenshot("back-to-library-held")

        // Letting go of it goes back to the book...
        onMain { back.dispatchOnBackCancelled() }
        assertTrue(ui.wait(Until.gone(By.res(TAG_CONTINUE)), 5_000))
        settled(view)

        // ...and finishing it lands in the library.
        onMain { back.dispatchOnBackStarted(BackEventCompat(0f, y, 0f, BackEventCompat.EDGE_LEFT)) }
        onMain { back.dispatchOnBackProgressed(BackEventCompat(x, y, 1f, BackEventCompat.EDGE_LEFT)) }
        onMain { back.onBackPressed() }
        library()
        assertTrue(ui.wait(Until.gone(By.res(PACKAGE, "reader")), 5_000))
    }

    @Test
    fun aLauncherStartAfterLeavingTheLibraryResumesTheBookAtTheReadersLine() {
        openFromAnotherApp(Books.FRANKENSTEIN)
        val view = reader(Books.FRANKENSTEIN_TITLE)
        onMain { view.restore(Locators.locate(view.book!!, Position(8, 2))) }
        val here = settled(view).position
        backToLibrary()
        ui.pressBack()
        assertTrue(ui.wait(Until.gone(By.pkg(PACKAGE)), 5_000))

        launch()
        val again = reader(Books.FRANKENSTEIN_TITLE)
        assertEquals(here, settled(again).position)
        screenshot("launcher-resumes-book")
    }

    @Test
    fun removingABookCanBeUndoneAndThenDeletesItsFilesPlaceAndHighlights() {
        openFromAnotherApp(Books.GEORGIA)
        reader(Books.GEORGIA_TITLE)
        val id = app.library.lastOpened()!!.id
        val start = Locator(Position(0, 0, 0), "", "")
        app.highlights.add(id, Highlight("removed-with-the-book", start, start.copy(position = Position(0, 0, 3)), "Geo"), emptyList())
        backToLibrary()

        tile(Books.GEORGIA_TITLE).longClick()
        val sheet = ui.wait(Until.findObject(By.res(TAG_SHEET)), 5_000)
        assertNotNull("No sheet", sheet)
        assertTrue(hasText(sheet, Books.GEORGIA_TITLE))
        screenshot("book-sheet")
        ui.findObject(By.res(TAG_REMOVE)).click()

        // The book goes at once, and Undo brings back all of it.
        assertNotNull("The library isn't empty", ui.wait(Until.findObject(By.res(TAG_EMPTY)), 10_000))
        val undo = ui.wait(Until.findObject(By.text("Undo")), 5_000)
        assertNotNull("No way back", undo)
        screenshot("library-removed-undo")
        undo.click()
        tile(Books.GEORGIA_TITLE)
        assertTrue("Undo stayed", ui.wait(Until.gone(By.text("Undo")), 5_000))
        assertTrue(id in app.library && app.books.exists(id))
        assertEquals(1, app.highlights.inBook(id).size)
        assertNotNull(app.library.position(id))

        // Left alone, the offer passes and the book is gone for good.
        tile(Books.GEORGIA_TITLE).longClick()
        assertNotNull("No sheet", ui.wait(Until.findObject(By.res(TAG_SHEET)), 5_000))
        ui.findObject(By.res(TAG_REMOVE)).click()
        assertNotNull("The library isn't empty", ui.wait(Until.findObject(By.res(TAG_EMPTY)), 10_000))
        assertTrue("The book went before the offer to undo did", id in app.library)
        waitFor(20_000) { (id !in app.library && !app.books.epub(id).parentFile!!.exists()).takeIf { it } }
        assertTrue(app.highlights.inBook(id).isEmpty())
        assertNull(app.library.position(id))
        screenshot("library-after-remove")
    }

    @Test
    fun aSeeThroughCoverStandsOnPaperInTheDark() {
        // Georgia's cover is black type on a see-through picture, made for a white page.
        onMain { app.style.choose(Theme.DARK) }
        try {
            openFromAnotherApp(Books.GEORGIA)
            reader(Books.GEORGIA_TITLE)
            backToLibrary()
            // The wide picture stands on paper in the bottom two thirds of the cover's place.
            Device.waitFor(what = "Georgia's cover to render on paper") {
                val tile = tile(Books.GEORGIA_TITLE).visibleBounds
                val shot = Device.pixels()
                val light = try {
                    (1..9).flatMap { x -> (1..9).map { y ->
                        shot.getPixel(tile.left + tile.width() * x / 10, tile.top + tile.width() / 2 + tile.width() * y / 10)
                    } }.count { Color.red(it) + Color.green(it) + Color.blue(it) > 3 * 200 }
                } finally {
                    shot.recycle()
                }
                Unit.takeIf { light > 60 }
            }
            screenshot("library-dark-see-through-cover")
        } finally {
            onMain { app.style.choose(Theme.AUTO) }
        }
    }

    @Test
    fun sharingABookOffersItsEpubUnderItsTitle() {
        openFromAnotherApp(Books.WASTELAND)
        reader(Books.WASTELAND_TITLE)
        backToLibrary()
        tile(Books.WASTELAND_TITLE).longClick()
        ui.wait(Until.findObject(By.res(TAG_SHARE)), 5_000).click()
        // The system's share sheet reads the file's name from Quokka: the book's title, not book.epub.
        assertNotNull("The share sheet doesn't name the book", ui.wait(Until.findObject(By.text("${Books.WASTELAND_TITLE}.epub")), 10_000))
        screenshot("share-book")
        ui.pressBack()
        library()
    }

    @Test
    fun highlightsTooLongForAMessageAreHandedOverAsANamedTextFile() {
        val context = Device.instrumentation.targetContext
        val file = File(context.cacheDir, "highlights/test.txt")
        try {
            file.parentFile!!.mkdirs()
            file.writeText("山路を登りながら")
            val uri = BookFileProvider.uri(context, file, "Highlights from Me/You", "txt")
            assertEquals("text/plain", context.contentResolver.getType(uri))
            assertEquals("山路を登りながら", context.contentResolver.openInputStream(uri)!!.use { it.reader().readText() })
            context.contentResolver.query(uri, null, null, null, null)!!.use { cursor ->
                cursor.moveToFirst()
                assertEquals("Highlights from Me You.txt", cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)))
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun readingToTheEndShowsTheFinishCardAndMarksTheBookFinished() {
        openFromAnotherApp(Books.WASTELAND)
        val view = reader(Books.WASTELAND_TITLE)
        val book = view.book!!
        val stream = ReadingStream(book)
        val id = app.library.lastOpened()!!.id
        assertFalse(app.library.shelf().single().finished)

        onMain { view.restore(Locators.locate(book, stream.position(stream.size - 1))) }
        settled(view)
        flingForward()
        waitFor { onMain { view.endShown }.takeIf { it } }
        settled(view)
        screenshot("finish-card")
        waitFor { app.library.shelf().single { it.id == id }.finished.takeIf { it } }
        // At the end there is no time left: the bar says the book is finished.
        if (!ui.hasObject(By.res(TAG_BAR))) Device.tap(ui.displayWidth / 2, ui.displayHeight / 4)
        assertEquals("Book finished", ui.wait(Until.findObject(By.res(TAG_TIME_LEFT)), 5_000).text)
        screenshot("finish-card-bar")

        // The card is the end of the scroll: pulling past it stretches the page, as at the end of any list.
        val from = android.graphics.PointF(ui.displayWidth / 2f, ui.displayHeight * 0.7f)
        Device.drag(from, android.graphics.PointF(from.x, ui.displayHeight * 0.3f)) { screenshot("finish-card-stretched") }
        settled(view)

        val button = checkNotNull(onMain { view.finishButton() }) { "The card's button isn't on screen" }
        Device.tap(button.centerX(), button.centerY())
        library()
        assertTrue("The tile doesn't say Finished", hasText(tile(Books.WASTELAND_TITLE), "Finished"))
        // A finished book isn't the one to continue.
        assertFalse(ui.hasObject(By.res(TAG_CONTINUE)))
        screenshot("library-finished")
    }

    @Test
    fun pictureCoverReloadsWhenTheFileChangesOnAReusedTile() {
        val title = "Changing Cover"
        val redFile = solidCover("cover-red-", Color.RED)
        val blueFile = solidCover("cover-blue-", Color.BLUE)
        val id = runBlocking(app.disk) {
            app.shelf.load()
            val id = app.books.add(Books.epub(title, withCover = false).inputStream())
            app.library.describe(id, BookFacts(title, "Author", null, redFile, 1_000), added = true)
            app.shelf.refresh()
            id
        }
        try {
            launch()
            library()
            waitFor(what = "the initial red cover to render") {
                val pixel = coverCenterPixel(tile(title)) ?: return@waitFor null
                Unit.takeIf { Color.red(pixel) > 200 && Color.green(pixel) < 50 && Color.blue(pixel) < 50 }
            }

            // Updating the same book's cover path reuses the grid item slot (key = { it.id }).
            runBlocking(app.disk) {
                app.library.describe(id, BookFacts(title, "Author", null, blueFile, 1_000))
                app.shelf.refresh()
            }
            waitFor(what = "the reused tile to reload and render the new blue cover") {
                val pixel = coverCenterPixel(tile(title)) ?: return@waitFor null
                Unit.takeIf { Color.blue(pixel) > 200 && Color.red(pixel) < 50 && Color.green(pixel) < 50 }
            }
        } finally {
            runBlocking(app.disk) {
                app.shelf.forget(id)
                app.books.remove(id)
                app.shelf.refresh()
            }
            redFile.delete()
            blueFile.delete()
        }
    }

    private fun solidCover(prefix: String, color: Int): File {
        val file = File.createTempFile(prefix, ".png", app.cacheDir)
        val bitmap = createBitmap(200, 300)
        bitmap.eraseColor(color)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        return file
    }

    private fun coverCenterPixel(tile: UiObject2): Int? {
        val bounds = Device.boundsOrNull(tile) ?: return null
        val shot = Device.pixels()
        return try {
            shot.getPixel(bounds.centerX(), bounds.top + bounds.width() * 3 / 4)
        } finally {
            shot.recycle()
        }
    }

    /** Goes from the book on screen to the library, with the chrome hidden so back leaves the book at once. */
    private fun backToLibrary() {
        val view = reader("")
        hideChrome(view)
        ui.pressBack()
        library()
        assertTrue(ui.wait(Until.gone(By.res(PACKAGE, "reader")), 5_000))
    }

    /** A book opens with its chrome up; back puts it away first, as it does for the reader. */
    private fun hideChrome(view: ReaderView) {
        settled(view)
        if (ui.wait(Until.hasObject(By.res(TAG_BAR)), 2_500)) ui.pressBack()
        assertTrue(ui.wait(Until.gone(By.res(TAG_BAR)), 5_000))
    }

    /** The grid's tile for the book titled [title]. */
    private fun tile(title: String): UiObject2 = waitFor(5_000) {
        ui.findObjects(By.res(TAG_BOOK)).firstOrNull { hasText(it, title) }
    }

    /** Whether [node] or something in it reads [text] at the start of a line. */
    private fun hasText(node: UiObject2, text: String): Boolean =
        node.text?.lines()?.any { it.startsWith(text) } == true || node.findObject(By.textStartsWith(text)) != null

    private fun assertClose(expected: Int, actual: Int) {
        val distance = abs(Color.red(expected) - Color.red(actual)) + abs(Color.green(expected) - Color.green(actual)) + abs(Color.blue(expected) - Color.blue(actual))
        assertTrue("Color %06x isn't the cover's %06x".format(actual and 0xFFFFFF, expected and 0xFFFFFF), distance < 24)
    }


    private companion object {
        const val PACKAGE = "app.quokka.reader"
    }
}
