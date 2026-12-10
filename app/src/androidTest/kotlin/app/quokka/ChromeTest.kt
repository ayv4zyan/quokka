package app.quokka

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import app.quokka.Device.flingForward
import app.quokka.Device.onMain
import app.quokka.Device.openFromAnotherApp
import app.quokka.Device.reader
import app.quokka.Device.screenshot
import app.quokka.Device.settled
import app.quokka.Device.ui
import app.quokka.engine.position.Locators
import app.quokka.engine.position.Position
import app.quokka.reader.ReaderView
import app.quokka.reader.chrome.TAG_BAR
import app.quokka.reader.chrome.TAG_LIBRARY
import app.quokka.reader.chrome.TAG_TIME_LEFT
import app.quokka.reader.chrome.TAG_TITLE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The chrome around the text, driven through the real UI: bars, the bottom bar and the re-entry mark. */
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
        flingForward()
        settled(view)
        ui.click(ui.displayWidth / 2, ui.displayHeight / 2)
        assertChrome(shown = true)
        val after = minutesLeft()
        screenshot("time-left")
        assertEquals(13, settled(view).position.chapter)
        assertTrue("$before min, then $after min", after < before)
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
    fun theLibraryButtonClosesTheBook() {
        openAt(Position(8, 2))
        ui.findObject(By.res(TAG_LIBRARY)).click()
        assertNotNull(ui.wait(Until.findObject(By.text("Welcome to Quokka")), 5_000))
        assertTrue(ui.wait(Until.gone(By.res(TAG_BAR)), 5_000))
        screenshot("library-closes-book")
    }

    @Test
    fun leavingTheReaderBringsTheSystemBarsBack() {
        openAt(Position(8, 2))
        flingForward()
        assertChrome(shown = false)
        // A book that can't be opened replaces the reader.
        openFromAnotherApp(Books.DAMAGED)
        assertNotNull(ui.wait(Until.findObject(By.textContains("damaged")), 30_000))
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
