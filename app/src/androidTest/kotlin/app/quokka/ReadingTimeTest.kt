package app.quokka

import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import app.quokka.Device.onMain
import app.quokka.engine.position.Position
import app.quokka.engine.text.TextStats
import app.quokka.library.Shelf
import app.quokka.library.TAG_PROGRESS
import app.quokka.pace.Rate
import app.quokka.reader.ReaderView
import app.quokka.reader.Screen
import app.quokka.reader.chrome.TAG_TIME_LEFT
import app.quokka.reader.chrome.TAG_TITLE
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ReadingTimeTest {
    @Test
    fun touchEvidenceChangesTheReaderContentsAndShelfTogether() = verifyEstimates(longBook = false)

    @Test
    fun sustainedReadingCorrectsALongBookWithoutChangingTheChapterLimit() = verifyEstimates(longBook = true)

    private fun verifyEstimates(longBook: Boolean) {
        val app = QuokkaApp.of(Device.instrumentation.targetContext)
        val title = "The reading clock"
        val paragraph = "<p>The wind shook the leaves and the birds rose above the old green trees by the river.</p>"
        val secondSize = if (longBook) 4_250 else 250
        val body = "<h1 id='first'>First</h1>" + paragraph.repeat(250) + "<h1 id='second'>Second</h1>" + paragraph.repeat(secondSize)
        val file = File.createTempFile("clock", ".epub", app.cacheDir)
        val contents = "<li><a href='chapter.xhtml#first'>First</a></li><li><a href='chapter.xhtml#second'>Second</a></li>"
        file.writeBytes(Books.epub(title, false, contents, body))
        Device.emptyLibrary()
        Device.launch()
        Device.library()
        val model = Device.viewModel()
        try {
            onMain { model.start(Intent(Intent.ACTION_VIEW, Uri.fromFile(file))) }
            val view = Device.reader(title)
            val open = (model.screen.value as Screen.Reading).book
            assertEquals(2, open.contents.sections.size)
            val record = checkNotNull(app.shelf.paces).record(open.id)
            var now = 0L
            onMain { checkNotNull(view.pace).clock = { now } }
            Device.restoreAt(view, Position(0, 2))
            Device.settled(view)
            Device.waitFor(what = "visible chapter reference") { record.value.chapterSeen }

            fun read(ms: Long) {
                onMain { now += ms }
                Device.readOn(view.height / 3)
                Device.settled(view)
            }
            read(200) // A traversal, not enough time to read the text.
            assertEquals(0, record.value.elapsed)
            read(90_001)
            assertEquals(0, record.value.elapsed)
            // A long look at the contents earns nothing. Only the time after dismissal counts.
            showControls(view)
            Device.steadyNode(By.res(TAG_TITLE)).click()
            Device.waitFor { record.value.bookSeen }
            onMain { now += 50_000L }
            Device.ui.pressBack()
            Device.steadyNode(By.res(TAG_TITLE))
            Device.waitFor { onMain { Unit.takeIf { view.hasWindowFocus() } } }
            Device.settled(view)
            // A look back can reveal chapter time without exposing the book total.
            val seen = checkNotNull(record.value.bookSeen)
            onMain { now += 15_000 }
            Device.readOn(-view.height / 6)
            Device.settled(view)
            assertEquals(seen, record.value.bookSeen)
            read(20_000) // Recross the previously reached line.
            assertEquals(0, record.value.elapsed)
            assertEquals(seen, record.value.bookSeen)
            read(20_000)
            Device.waitFor(what = "only active time after the sheet") { record.value.takeIf { it.elapsed == 20_000 } }
            assertTrue(record.value.recent.isEmpty())
            repeat(if (longBook) 5 else 3) { sample ->
                read(if (sample == 0) 25_000 else 45_000)
                Device.waitFor(what = "reading sample ${sample + 1}") { record.value.takeIf { it.recent.size == sample + 1 } }
                if (sample < 2) assertEquals(Rate(), record.value.rates.book)
            }
            val rates = record.value.rates
            assertTrue(rates.book.ticks > Rate().ticks)
            val first = onMain { checkNotNull(view.shown()).first }
            val above = open.words.before(first)
            val left = open.words.total - above
            val total = rates.book.minutes(left)
            assertTrue(total > TextStats.minutes(left))
            if (longBook) assertTrue("Book rose from ${seen.minutes} to $total", total - seen.minutes in 6..12)
            val label = when {
                total < 60 -> "$total min"
                total % 60 == 0 -> "${total / 60} h"
                else -> "${total / 60} h ${total % 60} min"
            }
            val chapter = rates.chapter.minutes(open.words.before(open.contents.sections.first().end) - above)
            assertTrue(chapter <= checkNotNull(record.value.chapterSeen).minutes + 1)
            showControls(view)
            assertEquals("$chapter min left in chapter", Device.steadyNode(By.res(TAG_TIME_LEFT)).text)
            Device.steadyNode(By.res(TAG_TITLE)).click()
            Device.waitFor(what = "book time in contents") { Device.ui.findObject(By.text("$label left in book")) }
            Device.waitFor { record.value.bookSeen?.takeIf { it.minutes == total } }
            Device.ui.pressBack()
            Device.waitFor { Device.ui.findObject(By.res(TAG_TITLE)) }
            val history = record.value.recent
            onMain {
                now += 40_000
                view.jumpTo(Position(0, secondSize + 20))
            }
            Device.settled(view)
            val finalLeft = open.words.total - open.words.before(onMain { checkNotNull(view.shown()).first })
            val finalMinutes = rates.book.minutes(finalLeft)
            assertEquals("$finalMinutes min left in chapter", Device.steadyNode(By.res(TAG_TIME_LEFT)).text)
            onMain {
                view.previewBack(.5f, true)
                view.cancelBackPreview()
            }
            Device.settled(view)
            onMain { view.goBack() }
            Device.settled(view)
            assertEquals(history, record.value.recent)
            assertEquals(0, record.value.elapsed)
            onMain { view.savePlace() }
            Device.closeReader()
            Device.library()
            Device.waitFor(what = "matching library time") {
                Device.ui.findObject(By.res(TAG_PROGRESS))?.text?.takeIf { it == "$label left" }
            }
            // A cold library must not briefly show 230 wpm before the tile's saved time.
            val fresh = Shelf(app.books, app.library, app.highlights, app.contentResolver, app.diskScope, File(app.noBackupFilesDir, "pace"))
            runBlocking(app.disk) { fresh.load() }
            assertEquals(null, fresh.state.value.books!!.single().minutesLeft)
            fresh.restoreTime(open.id)
            Device.waitFor(what = "restored tile time") { fresh.state.value.books!!.single().minutesLeft?.takeIf { it == total } }
            assertEquals(rates, checkNotNull(fresh.paces).record(open.id).value.rates)
        } finally {
            Device.emptyLibrary()
            file.delete()
        }
    }

    private fun showControls(view: ReaderView) {
        if (onMain { view.listener?.controlsHidden == true }) Device.tap(view.width / 2, view.height / 2)
    }
}
