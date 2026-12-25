package app.quokka

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import app.quokka.Device.onMain
import app.quokka.Device.openFromAnotherApp
import app.quokka.Device.reader
import app.quokka.Device.screenshot
import app.quokka.Device.settled
import app.quokka.Device.ui
import app.quokka.Selecting.actions
import app.quokka.Selecting.share
import app.quokka.engine.position.Contents
import app.quokka.engine.position.Position
import app.quokka.engine.position.ReadingStream
import app.quokka.reader.layout.Typography
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A highlight stays after the process is killed, and can be found and removed. `scripts/e2e.sh`
 * runs [keep], kills the app, then runs [returnAfterKill] in a new process.
 */
@RunWith(AndroidJUnit4::class)
class HighlightTest {
    private val step = InstrumentationRegistry.getArguments().getString("highlights")
    private val app get() = QuokkaApp.of(Device.instrumentation.targetContext)
    private val highlight = Typography.Colors.of(Device.instrumentation.targetContext).highlight

    @Test
    fun keep() {
        assumeTrue(step == "keep")
        openFromAnotherApp(Books.FRANKENSTEIN)
        val view = reader(Books.FRANKENSTEIN_TITLE)
        val bookId = app.library.lastOpened()!!.id
        val saw = Selecting.find(view.book!!, "saw")
        Selecting.longPress(view, saw)
        val bar = Selecting.dragToSentenceEnd(view, saw)
        val text = Selecting.selectedText(view)!!
        bar.findObject(By.res("action-highlight")).click()
        Selecting.barGone()

        // The sentence is highlighted on screen, and stored.
        assertTrue("Still selected", onMain { view.selected } == null)
        assertTrue("Not highlighted on screen", share(view, saw.at(saw.start), highlight) > 0.8f)
        val stored = Device.waitFor(what = "the highlight to be saved") { app.highlights.inBook(bookId).singleOrNull() }
        assertEquals(text, stored.text)
        assertEquals(saw.at(saw.start), stored.start.position)
        screenshot("highlight")

        // Leaving the app saves the place, as the reader's home gesture would.
        ui.pressHome()
        Device.waitForStopped()
    }

    @Test
    fun returnAfterKill() {
        assumeTrue(step == "return")
        val context = Device.instrumentation.targetContext
        context.startActivity(context.packageManager.getLaunchIntentForPackage(context.packageName)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val view = reader(Books.FRANKENSTEIN_TITLE)
        settled(view)
        val bookId = app.library.lastOpened()!!.id
        val stored = app.highlights.inBook(bookId).single()
        val start = stored.start.position

        // The highlight is still drawn where it was.
        // Highlights are read after the book is on screen, so they may come a moment later than its text.
        Device.waitFor(what = "the highlight to be drawn after relaunch") { Unit.takeIf { share(view, start, highlight) > 0.8f } }
        screenshot("highlight-relaunch")

        // The highlights sheet lists it under its chapter, and a tap on it goes there.
        onMain { view.jumpTo(Position(start.chapter, 0)) }
        Device.readOn(137)
        val origin = settled(view)
        val top = onMain { view.lineTopOf(origin.position) }
        Device.viewModel().openHighlights()
        val item = ui.wait(Until.findObject(By.textContains(stored.text.take(24))), 5_000)
        assertNotNull("The highlight isn't listed", item)
        val stream = ReadingStream(view.book!!)
        val contents = Contents(stream)
        val chapterTitle = contents.sections[contents.sectionAt(stream.indexAtOrAfter(start))].title
        assertTrue("No chapter title", item.text.contains(chapterTitle) || ui.findObject(By.text(chapterTitle)) != null)
        screenshot("highlights-sheet")

        // One tap offers every highlight to other apps, as text under the book and the chapter.
        var sent: Intent? = null
        val chooser = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_CHOOSER) return null
                sent = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                return Instrumentation.ActivityResult(Activity.RESULT_OK, null)
            }
        }
        Device.instrumentation.addMonitor(chooser)
        try {
            ui.findObject(By.res("share-highlights")).click()
            val shared = Device.waitFor(what = "the highlights to be shared") { sent }.getStringExtra(Intent.EXTRA_TEXT)!!
            assertTrue("Shared \"$shared\"", shared.startsWith(Books.FRANKENSTEIN_TITLE) && shared.endsWith("\n\n\n$chapterTitle\n\n${stored.text}\n"))
        } finally {
            Device.instrumentation.removeMonitor(chooser)
        }
        item.click()
        ui.wait(Until.gone(By.res("highlights-sheet")), 5_000)
        settled(view)
        assertEquals(Device.readingTop(view), onMain { view.lineTopOf(start) })

        // A tap on it selects it, and the bar offers to remove it first, right above it.
        val middle = checkNotNull(onMain { view.centerOf(start.copy(offset = start.offset + 1)) })
        Device.tap(middle.x.toInt(), middle.y.toInt())
        val bar = Selecting.bar()
        assertEquals("remove_highlight", actions(bar).first())
        Selecting.assertUnderTheFinger(view, bar)
        screenshot("highlight-selected")
        bar.findObject(By.res("action-remove_highlight")).click()
        Selecting.barGone()
        Device.waitFor(what = "the highlight to be removed") { app.highlights.inBook(bookId).takeIf { it.isEmpty() } }
        assertTrue("Still highlighted on screen", share(view, start, Color.WHITE) > 0.95f)
        screenshot("highlight-removed")
        ui.pressBack()
        assertEquals(origin, settled(view))
        assertEquals(top, onMain { view.lineTopOf(origin.position) })
        assertEquals(origin.position, onMain { view.markedLine })
    }
}
