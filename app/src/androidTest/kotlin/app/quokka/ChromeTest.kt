package app.quokka

import android.os.SystemClock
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
import app.quokka.reader.contents.TAG_CONTENTS_ENTRY
import app.quokka.reader.contents.TAG_CONTENTS_SHEET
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
        val barHeight = statusBarHeight()
        // If the fling stopped on a paragraph or chapter break, nudge forward until prose sits under the status bar.
        repeat(8) {
            if (Device.lineAcross(view, 0, barHeight)) return@repeat
            Device.readOn(barHeight * 2)
            settled(view)
        }
        assertTrue("The top bar's space stayed blank after hiding", topBandInk(barHeight) > 0.01f)
        screenshot("chrome-hidden")

        // A short drag back down the page, as a reader looks back.
        Device.scrollBack(ui.displayHeight / 4)
        assertChrome(shown = true)
        assertTrue("Text bled behind the status bar", topBandInk((barHeight * 0.65f).toInt()) < 0.005f)
        screenshot("chrome-shown")
    }

    @Test
    fun theChromeAndTheStatusBarFollowTheFingerAndComeToRestWhenItLifts() {
        openAt(Position(8, 2))
        val restingTop = ui.findObject(By.res(TAG_BAR)).visibleBounds.top
        val barHeight = statusBarHeight()
        val restingClock = statusBarClockBottom(below = barHeight * 3 / 4)
        assertTrue("No clock in the status bar", restingClock > 0)
        val dp = ui.displayWidth / 411f
        val x = ui.displayWidth / 2f
        val fromY = ui.displayHeight / 2f

        // Reading on: the finger pushes the text up a little and holds it there.
        holdDrag(x, fromY, fromY - 48 * dp) {
            val pushedTop = ui.findObject(By.res(TAG_BAR)).visibleBounds.top
            assertTrue("The bar didn't slide with the text: at $pushedTop from $restingTop", pushedTop > restingTop + 16 * dp)
            assertTrue("The bar left the screen with the finger still down", pushedTop < ui.displayHeight)
            // The window's insets report only where the status bar comes to rest, so its clock shows where it is.
            val clock = statusBarClockBottom(below = restingClock)
            val minSlide = minOf((8 * dp).toInt(), barHeight / 4)
            assertTrue("The status bar didn't slide with the bar: its clock ends at row $clock, at rest $restingClock", clock in 1 until restingClock - minSlide)
            screenshot("chrome-following")
        }
        // Let go, and the chrome moves on to hidden by itself.
        assertChrome(shown = false)

        // Looking back a line: the bar starts to come, then goes away again once the finger lifts.
        holdDrag(x, fromY, fromY + 40 * dp) {
            val peekingTop = ui.findObject(By.res(TAG_BAR))?.visibleBounds?.top
            assertNotNull("The bar didn't start to come back", peekingTop)
            assertTrue("The bar came all the way back for a line of rereading", peekingTop!! > restingTop)
        }
        assertChrome(shown = false)
    }

    @Test
    fun aTapOnTheTextTogglesTheChrome() {
        openAt(Position(8, 2))
        Device.tap(ui.displayWidth / 2, ui.displayHeight / 2)
        assertChrome(shown = false)
        Device.tap(ui.displayWidth / 2, ui.displayHeight / 2)
        assertChrome(shown = true)
    }

    @Test
    fun timeLeftInTheChapterFallsAsTheReaderReadsOn() {
        // Chapter 7, one of the book's longest.
        val view = openAt(Position(13, 0))
        val before = minutesLeft()
        assertEquals("Chapter 7", ui.findObject(By.res(TAG_TITLE)).text)
        // About a screen and a half, some 450 words: more than the 230 words a minute stands for.
        repeat(3) { Device.readOn(ui.displayHeight / 2) }
        settled(view)
        Device.tap(ui.displayWidth / 2, ui.displayHeight / 2)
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
        Device.touch(downTime, MotionEvent.ACTION_DOWN, x, from.y.toFloat())
        for (step in 1..20) {
            Device.touch(downTime, MotionEvent.ACTION_MOVE, x, from.y + (toY - from.y) * step / 20)
            SystemClock.sleep(16)
        }
        val bubble: UiObject2? = ui.wait(Until.findObject(By.res(TAG_BUBBLE)), 5_000)
        assertNotNull("No bubble while dragging", bubble)
        val bubbleTitle = bubble!!.text
        screenshot("scrub-bubble")
        Device.touch(downTime, MotionEvent.ACTION_UP, x, toY)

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
    fun aSlowScrubberDragThatEndsNearAChapterMarkLandsOnThatChaptersFirstLine() {
        val view = openAt(Position(3, 0))
        val start = settled(view)
        val stream = ReadingStream(view.book!!)
        val contents = Contents(stream)
        fun sectionOnScreen() = onMain { view.shown() }?.first?.let { contents.sectionAt(stream.indexAtOrAfter(it)) }
        val section = checkNotNull(sectionOnScreen())
        val next = contents.sections[section + 1]
        val handle = ui.findObject(By.res(TAG_SCRUBBER)).visibleCenter
        val dp = Device.instrumentation.targetContext.resources.displayMetrics.density
        val x = handle.x.toFloat()
        var y = handle.y.toFloat()

        // A dp at a time, as a reader looking for a chapter drags, until the text gets there.
        val downTime = SystemClock.uptimeMillis()
        Device.touch(downTime, MotionEvent.ACTION_DOWN, x, y)
        try {
            while ((sectionOnScreen() ?: section) <= section) {
                assertTrue("The text never reached ${next.title}", y < ui.displayHeight * 0.9f)
                y += dp
                Device.touch(downTime, MotionEvent.ACTION_MOVE, x, y)
                SystemClock.sleep(32)
            }
            // The finger stopped short of the chapter's mark, and the handle went ahead to sit on it.
            val center = ui.findObject(By.res(TAG_SCRUBBER)).visibleCenter.y
            assertTrue("The handle at row $center didn't snap ahead of the finger at row $y", center - y > 2 * dp)
            screenshot("scrub-marks")
        } finally {
            Device.touch(downTime, MotionEvent.ACTION_UP, x, y)
        }

        // The chapter's first line is the reader's line, and back returns to where the drag started.
        assertEquals(stream.position(next.start), settled(view).position)
        assertEquals(next.title, ui.findObject(By.res(TAG_TITLE)).text)
        ui.pressBack()
        assertEquals(start.position, settled(view).position)
    }

    @Test
    fun theChapterTitleOpensTheContentsWhereAnEntryGoesToItsHeadingAndBackReturns() {
        // Into Chapter 7, so its heading is off screen.
        val view = openAt(Position(13, 3))
        val start = settled(view)
        ui.findObject(By.res(TAG_TITLE)).click()
        assertNotNull("No contents sheet", ui.wait(Until.findObject(By.res(TAG_CONTENTS_SHEET)), 5_000))

        // The reader's chapter is in view, marked, with the time left in it. Compose tells
        // accessibility a selected entry outside tabs is checked, and TalkBack says "Selected".
        val current = ui.wait(Until.findObject(By.res(TAG_CONTENTS_ENTRY).checked(true)), 5_000)
        assertNotNull("No entry is marked as the reader's", current)
        assertNotNull("The marked entry isn't Chapter 7", current.findObject(By.text("Chapter 7")))
        assertNotNull("No time left", current.findObject(By.textEndsWith(" min left")))
        assertEquals(1, ui.findObjects(By.res(TAG_CONTENTS_ENTRY).checked(true)).size)
        screenshot("contents-sheet")

        // Another chapter: the sheet goes, and its heading is the reader's line.
        ui.findObject(By.res(TAG_CONTENTS_ENTRY).hasDescendant(By.text("Chapter 9"))).click()
        assertTrue("The sheet stayed", ui.wait(Until.gone(By.res(TAG_CONTENTS_SHEET)), 5_000))
        val stream = ReadingStream(view.book!!)
        val chapter9 = Contents(stream).outline.single { it.title == "Chapter 9" }
        assertEquals(stream.position(chapter9.start), settled(view).position)
        assertEquals("Chapter 9", ui.findObject(By.res(TAG_TITLE)).text)

        // Back returns to where the reader was.
        ui.pressBack()
        assertEquals(start.position, settled(view).position)
        assertEquals("Chapter 7", ui.findObject(By.res(TAG_TITLE)).text)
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
        Device.waitForStopped()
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
        // A defined word low on the screen, where its rising definition sheet would cover it, so the text moves up to keep it in sight.
        val dictionary = QuokkaApp.of(Device.instrumentation.targetContext).dictionary
        val book = view.book!!
        val (x, y) = (ui.displayHeight * 17 / 20 downTo ui.displayHeight * 3 / 4 step 20).firstNotNullOf { y ->
            listOf(ui.displayWidth / 2f, ui.displayWidth / 3f, ui.displayWidth * 2 / 3f).firstNotNullOfOrNull { x ->
                val position = onMain { view.positionAt(x, y.toFloat()) } ?: return@firstNotNullOfOrNull null
                val text = book.chapters[position.chapter].blocks[position.block].plainText()
                if (position.offset >= text.length || !text[position.offset].isLetter()) return@firstNotNullOfOrNull null
                var start = position.offset
                while (start > 0 && text[start - 1].isLetter()) start--
                var end = position.offset
                while (end < text.length && text[end].isLetter()) end++
                if (dictionary.lookup(text.substring(start, end)) != null) x to y.toFloat() else null
            }
        }
        Device.longPress(x, y)
        val sheet = Selecting.sheet()
        assertTrue("The text didn't move for the sheet", settled(view).position != before.position)
        // The actions ride up with the word and stay just under it, clear of the sheet.
        val bar = Selecting.bar()
        Selecting.assertUnderTheFinger(view, bar)
        assertTrue("The bar is under the sheet", bar.visibleBounds.bottom <= sheet.visibleBounds.top)
        // The sheet covers the bar; the system bars, which go with it, show the chrome stayed.
        assertTrue("The chrome hid for the selection", Device.statusBarVisible())

        ui.pressBack()
        Selecting.sheetGone()
        Selecting.barGone()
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
        if (!ui.wait(Until.hasObject(By.res(TAG_BAR)), 1_500)) Device.tap(ui.displayWidth / 2, ui.displayHeight / 2)
        assertChrome(shown = true)
        onMain {
            while (view.goBack()) Unit
            view.restore(Locators.locate(view.book!!, position))
        }
        settled(view)
        return view
    }

    private fun assertChrome(shown: Boolean) {
        val bar = if (shown) ui.wait(Until.hasObject(By.res(TAG_BAR)), 5_000) else ui.wait(Until.gone(By.res(TAG_BAR)), 5_000)
        assertTrue("The chrome should be ${if (shown) "shown" else "hidden"}", bar)
        // The system bars follow the chrome.
        assertEquals(shown, waitFor { Device.statusBarVisible().takeIf { it == shown } })
    }

    /** Puts a finger down at ([x], [fromY]) and drags it to [toY], where it is [held] before it lifts. */
    private fun holdDrag(x: Float, fromY: Float, toY: Float, held: () -> Unit) {
        val downTime = SystemClock.uptimeMillis()
        Device.touch(downTime, MotionEvent.ACTION_DOWN, x, fromY)
        try {
            for (step in 1..20) {
                Device.touch(downTime, MotionEvent.ACTION_MOVE, x, fromY + (toY - fromY) * step / 20)
                SystemClock.sleep(16)
            }
            // The frames after the last move draw.
            SystemClock.sleep(300)
            held()
        } finally {
            Device.touch(downTime, MotionEvent.ACTION_UP, x, toY)
        }
    }

    /** How tall the status bar is when it shows. */
    private fun statusBarHeight(): Int = Device.activity().let { activity ->
        onMain { activity.window.decorView.rootWindowInsets.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.statusBars()).top }
    }

    /**
     * The share of the middle of the top [height] pixels that holds dark ink, away from the
     * status bar's clock on the left and icons on the right.
     */
    private fun topBandInk(height: Int): Float {
        val shot = Device.pixels()
        try {
            var ink = 0
            var all = 0
            for (y in 0 until height step 2) {
                for (x in ui.displayWidth / 3 until ui.displayWidth * 2 / 3 step 2) {
                    all++
                    val pixel = shot.getPixel(x, y)
                    if (android.graphics.Color.red(pixel) + android.graphics.Color.green(pixel) + android.graphics.Color.blue(pixel) < 3 * 128) ink++
                }
            }
            return if (all == 0) 0f else ink / all.toFloat()
        } finally {
            shot.recycle()
        }
    }

    /**
     * The row below the lowest dark pixel of the status bar's clock, at its top left, looking only
     * above row [below], or 0 when it is out of sight. Scans from the top down and stops at the
     * clear fade band below the clock, so text revealed underneath as the status bar slides up
     * isn't mistaken for the clock.
     */
    private fun statusBarClockBottom(below: Int): Int {
        val shot = Device.pixels()
        try {
            val left = ui.displayWidth / 16
            var bottom = 0
            for (y in 0 until below) {
                var dark = false
                for (x in left until left + ui.displayWidth / 8) {
                    val pixel = shot.getPixel(x, y)
                    if (android.graphics.Color.red(pixel) + android.graphics.Color.green(pixel) + android.graphics.Color.blue(pixel) < 3 * 128) {
                        dark = true
                        break
                    }
                }
                if (dark) bottom = y + 1 else if (bottom > 0) break
            }
            return bottom
        } finally {
            shot.recycle()
        }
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
