package app.quokka

import android.content.Intent
import android.net.Uri
import android.system.ErrnoException
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import app.quokka.Device.flingForward
import app.quokka.Device.onMain
import app.quokka.Device.openFromAnotherApp
import app.quokka.Device.reader
import app.quokka.Device.screenshot
import app.quokka.Device.settled
import app.quokka.engine.position.Locator
import app.quokka.engine.position.Locators
import app.quokka.engine.position.Position
import app.quokka.library.BookFacts
import app.quokka.library.TAG_CANT_OPEN
import app.quokka.reader.ReaderView
import app.quokka.reader.ReaderViewModel
import app.quokka.reader.Screen
import app.quokka.reader.viewport.ReadingPlace
import app.quokka.reader.viewport.ReadingState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ReaderTest {
    private val app get() = QuokkaApp.of(Device.instrumentation.targetContext)

    @Test
    fun openingARestoredFileResumesItsSavedLine() {
        val file = File.createTempFile("restored", ".epub", app.cacheDir)
        file.writeBytes(Books.epub("Restored", withCover = true))
        val place = ReadingState(ReadingPlace(Locator(Position(0, 0, 4), "The ", "reader")))
        val id = runBlocking(app.disk) {
            app.shelf.load()
            val id = file.inputStream().use(app.books::add)
            app.library.describe(id, BookFacts("Before", null, null, null, 1))
            app.library.savePosition(id, place, 1, finished = false)
            app.books.remove(id)
            app.shelf.refresh()
            id
        }
        val model = onMain { ReaderViewModel(app) }
        try {
            onMain { model.start(Intent(Intent.ACTION_VIEW, Uri.fromFile(file))) }
            val reading = Device.waitFor { model.screen.value as? Screen.Reading }
            assertEquals(place, reading.initialPlace)
            assertEquals(id, reading.book.id)
            val book = Device.waitFor { app.shelf.state.value.current?.takeIf { it.id == id } }
            assertEquals("Restored", book.title)
            assertTrue(book.cover!!.isFile)
        } finally {
            onMain { model.close() }
            runBlocking(app.disk) {
                app.shelf.forget(id)
                app.books.remove(id)
                app.shelf.refresh()
            }
            file.delete()
        }
    }

    @Test
    fun cancellingBetweenDiskAndDisplayClosesTheArchiveWithoutMarkingItOpened() {
        val id = runBlocking(app.disk) {
            app.shelf.load()
            val id = app.books.add(Books.epub("Cancelled", withCover = false).inputStream())
            app.books.open(id).use { app.library.describe(id, app.shelf.describe(it)) }
            app.shelf.refresh()
            id
        }
        val path = app.books.epub(id).canonicalPath
        fun archiveOpen() = File("/proc/self/fd").listFiles()!!.any {
            try {
                Os.readlink(it.path) == path
            } catch (_: ErrnoException) {
                false // A descriptor closed while listing.
            }
        }
        val model = onMain { ReaderViewModel(app) }
        try {
            onMain {
                model.open(id, "Cancelled")
                // Queue behind the open on the serial dispatcher, keeping its return to main pending.
                runBlocking(app.disk) { assertTrue(archiveOpen()) }
                model.close()
            }
            Device.instrumentation.waitForIdleSync()
            assertEquals(Screen.Library, model.screen.value)
            assertTrue(!archiveOpen())
            assertEquals(null, app.library.shelf().single { it.id == id }.openedAt)
        } finally {
            runBlocking(app.disk) {
                app.shelf.forget(id)
                app.books.remove(id)
                app.shelf.refresh()
            }
        }
    }

    @Test
    fun opensAnEpubFromAnotherAppAndShowsItsText() {
        openFromAnotherApp(Books.FRANKENSTEIN)
        val view = reader(Books.FRANKENSTEIN_TITLE)
        screenshot("open-frankenstein")
        assertTrue("No text on screen", textOnScreen(view))

        // The file is stored by its content, beside its conversion.
        val id = app.library.lastOpened()!!.id
        val folder = File(Device.instrumentation.targetContext.filesDir, "books/$id")
        assertTrue(File(folder, "book.epub").isFile)
        val converted = File(folder, "book.qk")
        assertTrue(converted.isFile)
        val convertedAt = converted.lastModified()

        // An IDPF sample with pictures and footnotes opens too.
        openFromAnotherApp(Books.GEORGIA)
        val georgia = reader(Books.GEORGIA_TITLE)
        screenshot("open-georgia")
        assertTrue("No text on screen", textOnScreen(georgia))

        // Opening the same file again uses the stored conversion.
        openFromAnotherApp(Books.FRANKENSTEIN)
        reader(Books.FRANKENSTEIN_TITLE)
        assertEquals(convertedAt, converted.lastModified())
    }

    @Test
    fun aFlingCrossesFromOneChapterIntoTheNext() {
        openFromAnotherApp(Books.FRANKENSTEIN)
        val view = reader(Books.FRANKENSTEIN_TITLE)
        val book = view.book!!
        // The last paragraph of a letter in the middle of the book.
        val chapter = (3 until book.chapters.size - 1).first { book.chapters[it].linear && book.chapters[it + 1].linear }
        val last = book.chapters[chapter].blocks.size - 1
        assertTrue(onMain { view.jumpTo(Position(chapter, last)) })
        settled(view)
        screenshot("chapter-join")

        flingForward()
        val after = settled(view)
        screenshot("after-fling")
        assertTrue("Still in chapter ${after.position.chapter}", after.position.chapter > chapter)
        assertTrue("No text on screen", textOnScreen(view))
    }

    @Test
    fun reentryMarkClearsAfterScrollingOffScreen() {
        openFromAnotherApp(Books.FRANKENSTEIN)
        val view = reader(Books.FRANKENSTEIN_TITLE)
        assertTrue(onMain { view.jumpTo(Position(10, 0)) })
        settled(view)
        onMain { view.markReadingLine() }
        val marked = checkNotNull(onMain { view.markedLine })
        // Fling past a full screen so the marked block leaves the screen and stops drawing.
        repeat(2) {
            flingForward()
            settled(view)
        }
        assertTrue("Still near marked block", settled(view).position != marked)
        Device.waitFor(5_000, "the off-screen re-entry mark to clear") {
            Unit.takeIf { onMain { view.markedLine == null } }
        }
    }

    @Test
    fun pinchResizesTheTextAndKeepsTheLineUnderTheFingers() {
        openFromAnotherApp(Books.FRANKENSTEIN)
        val view = reader(Books.FRANKENSTEIN_TITLE)
        onMain { view.jumpTo(Position(6, 4)) }
        settled(view)
        val surface = Device.ui.findObject(By.res("app.quokka.reader", "reader"))
        val center = surface.visibleCenter

        fun pinch(open: Boolean, name: String) {
            val before = onMain { view.textSizeSp }
            val under = onMain { view.positionAt(center.x.toFloat(), center.y.toFloat()) }!!
            val frames = Device.frames {
                if (open) surface.pinchOpen(0.6f) else surface.pinchClose(0.6f)
                settled(view)
            }
            // The release, which lays out the screen at the new size at once, is the slowest frame.
            val slowest = frames.maxBy { it.totalMs }
            Device.writeShared(
                "$name-frames.txt",
                "frames %d; slowest UI thread %.1f ms; slowest frame %.1f ms (start delay %.1f, UI thread %.1f, RenderThread parts %.1f)\n".format(
                    frames.size, frames.maxOf { it.uiThreadMs }, slowest.totalMs, slowest.delayMs, slowest.uiThreadMs, slowest.renderMs,
                ),
            )
            screenshot(name)
            val after = onMain { view.textSizeSp }
            if (open) assertTrue("Text size $before -> $after", after > before * 1.1f)
            else assertTrue("Text size $before -> $after", after < before / 1.1f)
            assertEquals(after, app.style.textSizeSp)

            // The line that held the character under the fingers is still under them.
            val lineTop = onMain { view.lineTopOf(under) }!!
            val lineHeight = Device.px(after) * 1.5f
            assertTrue(
                "Line moved: top $lineTop, fingers at ${center.y}, line height $lineHeight",
                center.y >= lineTop - lineHeight * 0.3f && center.y <= lineTop + lineHeight * 1.3f,
            )
        }
        val initial = app.style.textSizeSp
        try {
            pinch(open = true, name = "pinch-larger")
            pinch(open = false, name = "pinch-smaller")
        } finally {
            app.style.textSizeSp = initial
        }
    }

    @Test
    fun aDamagedFileGetsAKindExplanation() {
        openFromAnotherApp(Books.DAMAGED)
        val message = Device.ui.wait(Until.findObject(By.textContains("seems to be damaged")), 30_000)
        assertNotNull("No explanation on screen", message)
        assertNotNull(Device.ui.findObject(By.text("Quokka can’t open this")))
        // Under the name the reader knows the file by, and it doesn't join the library.
        assertNotNull(Device.ui.findObject(By.text(Books.DAMAGED)))
        assertTrue(app.library.shelf().none { it.title.contains("damaged") })
        screenshot("cant-open")
        Device.ui.pressBack()
        assertTrue(Device.ui.wait(Until.gone(By.res(TAG_CANT_OPEN)), 5_000))
    }

    /** Whether the screen shows some of the book's text, sampled down the middle of the screen. */
    private fun textOnScreen(view: ReaderView): Boolean = onMain {
        val book = view.book!!
        (1 until 10).any { step ->
            val position = view.positionAt(view.width / 2f, view.height * step / 10f) ?: return@any false
            Locators.locate(book, position).let { it.before + it.after }.isNotBlank()
        }
    }.also { assertNotNull(view.book) }
}
