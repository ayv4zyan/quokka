package app.quokka

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import app.quokka.Device.flingForward
import app.quokka.Device.onMain
import app.quokka.Device.openFromAnotherApp
import app.quokka.Device.reader
import app.quokka.Device.screenshot
import app.quokka.Device.settled
import app.quokka.Device.ui
import app.quokka.engine.position.Contents
import app.quokka.engine.position.Locators
import app.quokka.engine.position.Position
import app.quokka.engine.position.ReadingStream
import app.quokka.reader.ReaderView
import app.quokka.reader.chrome.TAG_BAR
import app.quokka.reader.chrome.TAG_BUBBLE
import app.quokka.reader.chrome.TAG_LIBRARY
import app.quokka.reader.chrome.TAG_SCRUBBER
import app.quokka.reader.chrome.TAG_TIME_LEFT
import app.quokka.reader.chrome.TAG_TITLE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The chrome around the text, driven through the real UI: bars, the bottom bar, the scrubber and back. */
@RunWith(AndroidJUnit4::class)
class ChromeTest {
    @Test
    fun theChromeHidesOnScrollingOnAndComesBackOnScrollingBack() {
        val view = openAt(Position(8, 2))
        flingForward()
        settled(view)
        assertChrome(shown = false)
        screenshot("chrome-hidden")

        // A short drag back down the page, as a reader looks back.
        scrollBack(ui.displayHeight / 4)
        assertChrome(shown = true)
        screenshot("chrome-shown")
    }

    @Test
    fun aTapOnTheTextTogglesTheChrome() {
        openAt(Position(8, 2))
        ui.click(ui.displayWidth / 2, ui.displayHeight / 2)
        assertChrome(shown = false)
        ui.click(ui.displayWidth / 2, ui.displayHeight / 2)
        assertChrome(shown = true)
    }

    @Test
    fun timeLeftInTheChapterFallsAsTheReaderReadsOn() {
        // Chapter 7, one of the book's longest.
        val view = openAt(Position(13, 0))
        val before = minutesLeft()
        assertEquals("Chapter 7", ui.findObject(By.res(TAG_TITLE)).text)
        // About a screen and a half, some 450 words: more than the 230 words a minute stands for.
        repeat(3) { readOn(ui.displayHeight / 2) }
        settled(view)
        ui.click(ui.displayWidth / 2, ui.displayHeight / 2)
        assertChrome(shown = true)
        val after = minutesLeft()
        screenshot("time-left")
        assertEquals(13, settled(view).position.chapter)
        assertTrue("$before min, then $after min", after < before)
    }

    @Test
    fun draggingTheScrubberMovesThroughTheBookAndBackReturns() {
        val view = openAt(Position(3, 0))
        val start = settled(view)
        val handle = ui.findObject(By.res(TAG_SCRUBBER))
        val from = handle.visibleCenter

        // Drag the handle two thirds of the way down, holding the finger there to read the bubble.
        val downTime = SystemClock.uptimeMillis()
        val x = from.x.toFloat()
        val toY = ui.displayHeight * 2 / 3f
        touch(MotionEvent.ACTION_DOWN, x, from.y.toFloat(), downTime)
        for (step in 1..20) {
            touch(MotionEvent.ACTION_MOVE, x, from.y + (toY - from.y) * step / 20, downTime)
            SystemClock.sleep(16)
        }
        val bubble: UiObject2? = ui.wait(Until.findObject(By.res(TAG_BUBBLE)), 5_000)
        assertNotNull("No bubble while dragging", bubble)
        val bubbleTitle = bubble!!.text
        screenshot("scrub-bubble")
        touch(MotionEvent.ACTION_UP, x, toY, downTime)

        val landed = settled(view)
        assertTrue("Still in chapter ${landed.position.chapter}", landed.position.chapter > start.position.chapter + 5)
        // The bubble named the section the text moved to.
        assertEquals(sectionTitle(view, landed.position), bubbleTitle)
        assertEquals(bubbleTitle, ui.findObject(By.res(TAG_TITLE)).text)
        assertTrue(ui.wait(Until.gone(By.res(TAG_BUBBLE)), 5_000))
        screenshot("scrub-released")

        // Back returns to where the reader was before the scrub, then hides the chrome, then leaves the book for the library.
        ui.pressBack()
        assertEquals(start.position, settled(view).position)
        assertChrome(shown = true)
        ui.pressBack()
        assertChrome(shown = false)
        ui.pressBack()
        Device.library()
        assertTrue("The book is still open", ui.wait(Until.gone(By.res(PACKAGE, "reader")), 5_000))
    }

    @Test
    fun comingBackToTheAppMarksTheLineWhereReadingStopped() {
        val view = openAt(Position(8, 2))
        // A jump puts away the mark the book may have opened with.
        onMain { view.jumpTo(Position(8, 3)) }
        settled(view)
        assertEquals(null, onMain { view.markedLine })
        ui.pressHome()
        ui.wait(Until.gone(By.pkg(PACKAGE)), 5_000)
        val context = Device.instrumentation.targetContext
        context.startActivity(context.packageManager.getLaunchIntentForPackage(context.packageName)!!.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        ui.wait(Until.hasObject(By.pkg(PACKAGE)), 5_000)
        val here = settled(view).position
        assertEquals(here, waitFor { onMain { view.markedLine } })
    }

    @Test
    fun theLibraryButtonGoesToTheLibrary() {
        openAt(Position(8, 2))
        ui.findObject(By.res(TAG_LIBRARY)).click()
        Device.library()
        assertTrue(ui.wait(Until.gone(By.res(TAG_BAR)), 5_000))
        assertTrue(ui.wait(Until.gone(By.res(PACKAGE, "reader")), 5_000))
        screenshot("library-from-bar")
    }

    @Test
    fun theHighlightsButtonOpensTheBooksHighlights() {
        openAt(Position(8, 2))
        ui.findObject(By.res(TAG_BAR)).findObject(By.desc("Highlights")).click()
        assertNotNull(ui.wait(Until.findObject(By.res("highlights-sheet")), 5_000))
        screenshot("highlights-from-bar")
        ui.pressBack()
        assertTrue(ui.wait(Until.gone(By.res("highlights-sheet")), 5_000))
    }

    @Test
    fun aSelectionLeavesTheChromeAsItIs() {
        val view = openAt(Position(8, 2))
        val before = settled(view)
        // A word low on the screen, where the rising sheet would cover it, so the text moves up to keep it in sight.
        val book = view.book!!
        val x = ui.displayWidth / 2f
        val y = (ui.displayHeight * 3 / 4 until ui.displayHeight * 9 / 10 step 20).first { y ->
            val position = onMain { view.positionAt(x, y.toFloat()) } ?: return@first false
            val text = book.chapters[position.chapter].blocks[position.block].plainText()
            position.offset < text.length && text[position.offset].isLetter()
        }
        Device.longPress(x, y.toFloat())
        Selecting.sheet()
        assertTrue("The text didn't move for the sheet", settled(view).position != before.position)
        // The sheet covers the bar; the system bars, which go with it, show the chrome stayed.
        assertTrue("The chrome hid for the selection", Device.statusBarVisible())

        ui.pressBack()
        Selecting.sheetGone()
        assertChrome(shown = true)
    }

    @Test
    fun withTheChromeHiddenOneBackSwipeFromTheEdgeLeavesTheBook() {
        openAt(Position(8, 2))
        flingForward()
        assertChrome(shown = false)
        // The gesture handle stays over the text while the status bar is away.
        assertTrue("The navigation bar hid", Device.activity().let { activity -> onMain { activity.window.decorView.rootWindowInsets.isVisible(android.view.WindowInsets.Type.navigationBars()) } })
        screenshot("bars-hidden")
        // A real back gesture: a finger from the very left edge toward the middle, through the system's gesture navigation.
        val y = ui.displayHeight / 2
        ui.swipe(0, y, ui.displayWidth * 2 / 3, y, 30)
        Device.library()
        assertTrue("One swipe didn't leave the book", ui.wait(Until.gone(By.res(PACKAGE, "reader")), 5_000))
    }

    @Test
    fun leavingTheReaderBringsTheSystemBarsBack() {
        openAt(Position(8, 2))
        flingForward()
        assertChrome(shown = false)
        ui.pressBack()
        Device.library()
        assertEquals(true, waitFor { Device.statusBarVisible().takeIf { it } })
    }

    /** Opens Frankenstein at [position] with the chrome shown, as a book opens; nothing is left for back to undo. */
    private fun openAt(position: Position): ReaderView {
        openFromAnotherApp(Books.FRANKENSTEIN)
        val view = reader(Books.FRANKENSTEIN_TITLE)
        onMain {
            while (view.goBack()) Unit
            view.restore(Locators.locate(view.book!!, position))
        }
        settled(view)
        if (!ui.hasObject(By.res(TAG_BAR))) scrollBack(ui.displayHeight / 4)
        assertChrome(shown = true)
        settled(view)
        return view
    }

    /** Drags the page down by [pixels], slowly enough not to fling, toward the start of the book. */
    private fun scrollBack(pixels: Int) {
        val x = ui.displayWidth / 2
        val y = ui.displayHeight / 3
        ui.swipe(x, y, x, y + pixels, 40)
    }

    /** Drags the page up by [pixels] and holds still before lifting, so the book moves exactly that far and doesn't fling. */
    private fun readOn(pixels: Int) {
        val x = ui.displayWidth / 2f
        val from = ui.displayHeight * 3 / 4f
        val downTime = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN, x, from, downTime)
        for (step in 1..20) {
            touch(MotionEvent.ACTION_MOVE, x, from - pixels * step / 20f, downTime)
            SystemClock.sleep(16)
        }
        repeat(4) {
            SystemClock.sleep(50)
            touch(MotionEvent.ACTION_MOVE, x, from - pixels, downTime)
        }
        touch(MotionEvent.ACTION_UP, x, from - pixels, downTime)
    }

    private fun assertChrome(shown: Boolean) {
        val bar = if (shown) ui.wait(Until.hasObject(By.res(TAG_BAR)), 5_000) else ui.wait(Until.gone(By.res(TAG_BAR)), 5_000)
        assertTrue("The chrome should be ${if (shown) "shown" else "hidden"}", bar)
        // The system bars follow the chrome.
        assertEquals(shown, waitFor { Device.statusBarVisible().takeIf { it == shown } })
    }

    private fun minutesLeft(): Int {
        val text = ui.wait(Until.findObject(By.res(TAG_TIME_LEFT)), 5_000).text
        val match = Regex("""(\d+) min left in chapter""").matchEntire(text)
        assertNotNull("Time left reads \"$text\"", match)
        return match!!.groupValues[1].toInt()
    }

    private fun sectionTitle(view: ReaderView, position: Position): String {
        val stream = ReadingStream(view.book!!)
        val contents = Contents(stream)
        return contents.sections[contents.sectionAt(stream.indexAtOrAfter(position))].title
    }

    private fun touch(action: Int, x: Float, y: Float, downTime: Long) {
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        Device.instrumentation.uiAutomation.injectInputEvent(event, true)
        event.recycle()
    }

    /** Polls [value] until it isn't null, for up to five seconds. */
    private fun <T : Any> waitFor(value: () -> T?): T? {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            value()?.let { return it }
            SystemClock.sleep(50)
        }
        return null
    }

    private companion object {
        const val PACKAGE = "app.quokka.reader"
    }
}
