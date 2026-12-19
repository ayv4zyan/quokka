package app.quokka

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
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
import app.quokka.engine.position.Position
import app.quokka.engine.position.ReadingStream
import app.quokka.reader.ReaderView
import app.quokka.reader.Screen
import app.quokka.reader.chrome.PICKER_DISCOVERED
import app.quokka.reader.chrome.PICKER_PREVIEWED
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
        val restingTop = Device.steadyNode(By.res(TAG_BAR)).visibleBounds.top
        val barHeight = statusBarHeight()
        val restingClock = statusBarClockBottom(below = barHeight * 3 / 4)
        assertTrue("No clock in the status bar", restingClock > 0)
        val dp = ui.displayWidth / 411f
        val x = ui.displayWidth / 2f
        val fromY = ui.displayHeight / 2f

        // Move through about half of the bar's travel, leaving both bars partly on screen.
        val dragDistance = (ui.displayHeight - restingTop) * 0.55f
        holdDrag(x, fromY, fromY - dragDistance) {
            Device.waitFor(what = "the bar to slide with the text and stay on screen") {
                ui.findObject(By.res(TAG_BAR))?.let(Device::boundsOrNull)?.top
                    ?.takeIf { it > restingTop + 16 * dp && it < ui.displayHeight }
            }
            // Insets report where the status bar comes to rest. Its clock must move visibly while
            // the finger is still down, even on displays where the system bar has little travel.
            val minSlide = (2 * dp).toInt().coerceAtLeast(2)
            var clock = restingClock
            val moved = Device.waitForOrNull(5_000) {
                clock = statusBarClockBottom(below = restingClock)
                clock.takeIf { it in 1..(restingClock - minSlide) }
            }
            screenshot("chrome-following")
            assertNotNull("The status bar clock ends at row $clock, at rest $restingClock", moved)
        }
        // Let go, and the chrome moves on to hidden by itself.
        assertChrome(shown = false)

        // Looking back a line: the bar starts to come, then goes away again once the finger lifts.
        holdDrag(x, fromY, fromY + 40 * dp) {
            val peekingTop = Device.waitFor(what = "the bar to start coming back") {
                ui.findObject(By.res(TAG_BAR))?.let(Device::boundsOrNull)?.top
            }
            assertTrue("The bar came all the way back for a line of rereading", peekingTop > restingTop)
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
            Device.pace(16)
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
    fun pullingIntoTheBubbleStepsFromTheNamedChapterAndBackReturnsOnce() {
        val view = openAt(Position(13, 3))
        val start = settled(view)
        val stream = ReadingStream(view.book!!)
        val contents = Contents(stream)
        val section = contents.sectionAt(stream.indexAtOrAfter(start.position))
        val current = contents.sections[section]
        val next = contents.sections[section + 1]
        val handle = Device.steadyNode(By.res(TAG_SCRUBBER)).visibleCenter
        val dp = Device.instrumentation.targetContext.resources.displayMetrics.density
        // Start directly on the visible handle, inside Android's Back gesture area.
        val x = ui.displayWidth - 8 * dp
        var y = handle.y.toFloat()
        val down = SystemClock.uptimeMillis()
        Device.touch(down, MotionEvent.ACTION_DOWN, x, y)
        val bubble = Device.steadyNode(By.res(TAG_BUBBLE))
        val inside = bubble.visibleBounds.right - 12 * dp
        try {
            assertEquals(current.title, bubble.text)
            Device.touch(down, MotionEvent.ACTION_MOVE, inside, y)
            assertEquals(start, settled(view))
            val picker = Device.steadyNode(By.res(TAG_BUBBLE)).visibleBounds
            assertTrue("Short chapter titles occupied the whole screen", picker.width() < 220 * dp)
            y += 28 * dp
            Device.touch(down, MotionEvent.ACTION_MOVE, inside, y)
            assertEquals(stream.position(next.start), settled(view).position)
            assertEquals(next.title, Device.steadyNode(By.res(TAG_BUBBLE)).text)
            screenshot("scrub-marks")
        } finally {
            Device.touch(down, MotionEvent.ACTION_UP, inside, y)
        }
        assertEquals(stream.position(next.start), settled(view).position)
        assertEquals(next.title, ui.findObject(By.res(TAG_TITLE)).text)
        ui.pressBack()
        assertEquals(start.position, settled(view).position)
        assertTrue(ui.wait(Until.gone(By.res(TAG_BUBBLE)), 5_000))
    }

    @Test
    fun slidingBackOutOfTheBubbleRestoresTheFreePositionEvenNearAMark() {
        val view = openAt(Position(13, 0))
        val start = settled(view)
        val handle = Device.steadyNode(By.res(TAG_SCRUBBER)).visibleCenter
        val dp = Device.instrumentation.targetContext.resources.displayMetrics.density
        val down = SystemClock.uptimeMillis()
        val x = handle.x.toFloat()
        val y = handle.y + 4 * dp
        Device.touch(down, MotionEvent.ACTION_DOWN, x, handle.y.toFloat())
        try {
            Device.steadyNode(By.res(TAG_BUBBLE))
            Device.touch(down, MotionEvent.ACTION_MOVE, x, y)
            val free = settled(view).position
            assertTrue("Free dragging stuck at the chapter start", free != start.position)
            assertEquals(start.position.chapter, free.chapter)
            val bubble = Device.steadyNode(By.res(TAG_BUBBLE))
            Device.touch(down, MotionEvent.ACTION_MOVE, bubble.visibleCenter.x.toFloat(), y)
            assertEquals(free, settled(view).position)
            Device.touch(down, MotionEvent.ACTION_MOVE, x, y)
            assertEquals(free, settled(view).position)
        } finally {
            Device.touch(down, MotionEvent.ACTION_UP, x, y)
        }
        assertTrue(settled(view).position != start.position)
        ui.pressBack()
        assertEquals(start.position, settled(view).position)
    }

    @Test
    fun steppingAndSlidingOutIgnoresDriftThenScrollsFromTheHeading() {
        val view = openAt(Position(13, 3))
        val start = settled(view)
        val stream = ReadingStream(view.book!!)
        val contents = Contents(stream)
        val index = contents.sectionAt(stream.indexAtOrAfter(start.position))
        val next = stream.position(contents.sections[index + 1].start)
        val dp = Device.instrumentation.targetContext.resources.displayMetrics.density
        val handle = Device.steadyNode(By.res(TAG_SCRUBBER)).visibleCenter
        val x = handle.x.toFloat()
        var y = handle.y.toFloat()
        val down = SystemClock.uptimeMillis()
        Device.touch(down, MotionEvent.ACTION_DOWN, x, y)
        try {
            val bubble = Device.steadyNode(By.res(TAG_BUBBLE)).visibleBounds
            val inside = bubble.centerX().toFloat()
            Device.touch(down, MotionEvent.ACTION_MOVE, inside, y)
            Device.steadyNode(By.res(TAG_BUBBLE)) { it.height() > bubble.height() }
            assertEquals(start, settled(view))
            for (step in 1..7) {
                y += 4 * dp
                Device.touch(down, MotionEvent.ACTION_MOVE, inside, y)
                Device.pace(16)
            }
            assertEquals(next, settled(view).position)
            val heading = Device.steadyNode(By.res(TAG_SCRUBBER)).visibleCenter.y
            for (step in 1..8) {
                Device.touch(down, MotionEvent.ACTION_MOVE, inside + (x - inside) * step / 8, y)
                Device.pace(16)
            }
            assertEquals(next, settled(view).position)
            assertEquals(heading, Device.steadyNode(By.res(TAG_SCRUBBER)).visibleCenter.y)
            y += 3 * dp
            Device.touch(down, MotionEvent.ACTION_MOVE, x, y)
            assertEquals(next, settled(view).position)
            y += 8 * dp
            Device.touch(down, MotionEvent.ACTION_MOVE, x, y)
            val after = settled(view).position
            assertTrue(after != next)
            assertEquals(next.chapter, after.chapter)
        } finally {
            Device.touch(down, MotionEvent.ACTION_UP, x, y)
        }
        ui.pressBack()
        assertEquals(start, settled(view))
    }

    @Test
    fun holdingAtEitherEdgeStepsUntilTheThumbLeavesOrLifts() {
        openFromAnotherApp(Books.WAR_AND_PEACE)
        val view = reader(Books.WAR_AND_PEACE_TITLE)
        val stream = ReadingStream(view.book!!)
        val contents = Contents(stream)
        Device.restoreAt(view, stream.position(contents.sections[contents.sections.size / 2].start))
        val start = settled(view)
        if (!ui.hasObject(By.res(TAG_BAR))) Device.tap(ui.displayWidth / 2, ui.displayHeight / 2)
        val dp = Device.instrumentation.targetContext.resources.displayMetrics.density
        fun selected() = onMain { view.currentLocator()?.position }?.let { contents.sectionAt(stream.indexAtOrAfter(it)) }
        for (direction in listOf(-1, 1)) {
            val handle = Device.steadyNode(By.res(TAG_SCRUBBER)).visibleCenter
            val x = handle.x - 55 * dp
            val edge = if (direction < 0) statusBarHeight() + 16 * dp else ui.displayHeight - 90 * dp
            var y = handle.y.toFloat()
            val down = SystemClock.uptimeMillis()
            Device.touch(down, MotionEvent.ACTION_DOWN, handle.x.toFloat(), y)
            try {
                val compact = Device.steadyNode(By.res(TAG_BUBBLE)).visibleBounds
                Device.touch(down, MotionEvent.ACTION_MOVE, x, y)
                Device.steadyNode(By.res(TAG_BUBBLE)) { it.height() > compact.height() }
                for (step in 1..24) {
                    y = handle.y + (edge - handle.y) * step / 24
                    Device.touch(down, MotionEvent.ACTION_MOVE, x, y)
                    Device.pace(20)
                }
                val first = contents.sectionAt(stream.indexAtOrAfter(settled(view).position))
                Device.assertStays(180, "a brief pause should keep the selected chapter") { selected() == first }
                val last = Device.waitFor(4_000, "two automatic chapter steps") {
                    selected()?.takeIf { (it - first) * direction >= 2 }
                }
                if (direction < 0) {
                    // A small retreat stops the repeat even while still in the hold strip.
                    y = statusBarHeight() + 28 * dp
                    Device.touch(down, MotionEvent.ACTION_MOVE, x, y)
                    Device.assertStays(800, "stepping should stop on retreat") { selected() == last }
                }
            } finally {
                Device.touch(down, MotionEvent.ACTION_UP, x, y)
            }
            val released = settled(view).position
            Device.assertStays(800, "stepping should stop on release") { onMain { view.currentLocator()?.position } == released }
            ui.pressBack()
            assertEquals(start, settled(view))
        }
    }

    @Test
    fun releasingInsideThePickerOpensThePreviewAndRemembersDiscovery() {
        val view = openAt(Position(13, 3))
        val start = settled(view)
        val stream = ReadingStream(view.book!!)
        val contents = Contents(stream)
        val chapter = contents.sections[contents.sectionAt(stream.indexAtOrAfter(start.position))]
        val prefs = Device.instrumentation.targetContext.getSharedPreferences("reader", Context.MODE_PRIVATE)
        prefs.edit().remove(PICKER_DISCOVERED).remove(PICKER_PREVIEWED).apply()
        val handle = Device.steadyNode(By.res(TAG_SCRUBBER)).visibleCenter
        val down = SystemClock.uptimeMillis()
        val y = handle.y.toFloat()
        var x = handle.x.toFloat()
        Device.touch(down, MotionEvent.ACTION_DOWN, x, y)
        try {
            Device.waitFor(5_000, "the first stationary grab to preview its neighbors") {
                prefs.getBoolean(PICKER_PREVIEWED, false).takeIf { it }
            }
            assertEquals(start, settled(view))
            x = Device.steadyNode(By.res(TAG_BUBBLE)).visibleCenter.x.toFloat()
            assertTrue(!prefs.getBoolean(PICKER_DISCOVERED, false))
            Device.touch(down, MotionEvent.ACTION_MOVE, x, y)
            assertEquals(start, settled(view))
            assertTrue(prefs.getBoolean(PICKER_DISCOVERED, false))
        } finally {
            Device.touch(down, MotionEvent.ACTION_UP, x, y)
        }
        assertEquals(stream.position(chapter.start), settled(view).position)
        ui.pressBack()
        assertEquals(start, settled(view))
    }

    @Test
    fun thePickerOpensClearOfTheThumbAtBothEndsAndFoldsBackIntoTheTitle() {
        openAt(Position(13, 3))
        val dp = Device.instrumentation.targetContext.resources.displayMetrics.density
        val handle = Device.steadyNode(By.res(TAG_SCRUBBER)).visibleCenter
        val x = ui.displayWidth - 8 * dp
        val down = SystemClock.uptimeMillis()
        var y = handle.y.toFloat()
        Device.touch(down, MotionEvent.ACTION_DOWN, x, y)
        try {
            Device.steadyNode(By.res(TAG_BUBBLE))
            for (nearTop in listOf(true, false)) {
                val from = y
                y = ui.displayHeight * if (nearTop) 0.16f else 0.77f
                // Move and come to rest before pulling inward. Consecutive large jumps in
                // a single frame let Android extrapolate the finger beyond the intended row.
                for (step in 1..12) {
                    Device.touch(down, MotionEvent.ACTION_MOVE, x, from + (y - from) * step / 12)
                    Device.pace(24)
                }
                Device.touch(down, MotionEvent.ACTION_MOVE, x, y)
                val free = Device.steadyNode(By.res(TAG_BUBBLE))
                val title = free.text
                val height = free.visibleBounds.height()
                Device.touch(down, MotionEvent.ACTION_MOVE, x - 16 * dp, y)
                val preview = Device.steadyNode(By.res(TAG_BUBBLE)) { it.height() > height }
                assertEquals(title, preview.text)
                val partial = preview.visibleBounds.height()
                Device.touch(down, MotionEvent.ACTION_MOVE, x - 48 * dp, y)
                val picker = Device.steadyNode(By.res(TAG_BUBBLE)) { it.height() > partial }
                assertEquals(title, picker.text)
                val bounds = picker.visibleBounds
                assertTrue("Picker $bounds overlaps touch at $y", if (nearTop) bounds.top > y else bounds.bottom < y)
                Device.touch(down, MotionEvent.ACTION_MOVE, x, y)
                Device.steadyNode(By.res(TAG_BUBBLE)) { it.height() == height }
            }
        } finally {
            Device.touch(down, MotionEvent.ACTION_UP, x, y)
        }
    }

    @Test
    fun returningNearTheDotRestoresTheExactScreenAndLeavesNoExtraBackStep() {
        val view = openAt(Position(13, 3))
        Device.readOn(-137)
        val start = settled(view)
        val id = (Device.viewModel().screen.value as Screen.Reading).book.id
        val pace = checkNotNull(QuokkaApp.of(view.context).shelf.paces).record(id)
        val seen = Device.waitFor(what = "time before scrubbing") { pace.value.chapterSeen }
        val lineTop = onMain { view.lineTopOf(start.position) }
        val handle = Device.steadyNode(By.res(TAG_SCRUBBER)).visibleCenter
        val dp = Device.instrumentation.targetContext.resources.displayMetrics.density
        val x = handle.x.toFloat()
        val y = handle.y + 4 * dp
        val down = SystemClock.uptimeMillis()
        Device.touch(down, MotionEvent.ACTION_DOWN, x, handle.y.toFloat())
        try {
            Device.touch(down, MotionEvent.ACTION_MOVE, x, handle.y + 80 * dp)
            assertTrue(settled(view) != start)
            Device.touch(down, MotionEvent.ACTION_MOVE, x, y)
            assertEquals(start, settled(view))
            assertEquals(handle.y, Device.steadyNode(By.res(TAG_SCRUBBER)).visibleCenter.y)
        } finally {
            Device.touch(down, MotionEvent.ACTION_UP, x, y)
        }
        assertEquals(start, settled(view))
        assertEquals(seen, pace.value.chapterSeen)
        assertEquals(lineTop, onMain { view.lineTopOf(start.position) })
        ui.pressBack()
        assertChrome(shown = false)
    }

    @Test
    fun theChapterTitleOpensTheContentsWhereAnEntryGoesToItsHeadingAndBackReturns() {
        // Into Chapter 7, so its heading is off screen.
        val view = openAt(Position(13, 3))
        Device.readOn(-Device.px(12f).toInt())
        val start = settled(view)
        val lineTop = onMain { view.lineTopOf(start.position) }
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
        assertEquals(lineTop, onMain { view.lineTopOf(start.position) })
        assertEquals(start.position, onMain { view.markedLine })
    }

    @Test
    fun predictiveBackRevealsTheOriginalTextAndOnlyCommitsOnRelease() {
        val view = openAt(Position(8, 2))
        Device.readOn(-Device.px(12f).toInt())
        val origin = settled(view)
        val top = checkNotNull(onMain { view.lineTopOf(origin.position) })
        assertTrue(top > Device.readingTop(view))
        val back = (Device.activity() as ComponentActivity).onBackPressedDispatcher

        // Sample the exposed half away from the bars, moving edge and margin mark.
        fun passage(left: Boolean): Bitmap {
            val frame = Device.pixels()
            val x = if (left) frame.width / 10 else frame.width * 6 / 10
            val part = Bitmap.createBitmap(frame, x, frame.height / 4, frame.width * 3 / 10, frame.height / 2)
            frame.recycle()
            return part
        }
        fun visible(expected: Bitmap, left: Boolean) {
            Device.waitFor(what = "the passage to be visible at the original pixels") {
                val part = passage(left)
                val same = part.sameAs(expected)
                part.recycle()
                Unit.takeIf { same }
            }
        }
        val left = passage(true)
        val right = passage(false)
        onMain { view.jumpTo(Position(13, 3)) }
        val away = settled(view)
        val awayPixels = passage(true)
        assertTrue(!awayPixels.sameAs(left))
        fun peek(edge: Int) {
            val y = ui.displayHeight / 2f
            val start = if (edge == BackEventCompat.EDGE_LEFT) 0f else ui.displayWidth.toFloat()
            onMain { back.dispatchOnBackStarted(BackEventCompat(start, y, 0f, edge)) }
            onMain { back.dispatchOnBackProgressed(BackEventCompat(ui.displayWidth / 2f, y, 0.5f, edge)) }
        }
        peek(BackEventCompat.EDGE_LEFT)
        visible(left, true)
        screenshot("jump-back-half")
        assertEquals(away, onMain { view.currentLocator() })
        onMain { view.savePlace() }
        assertEquals(away, Device.viewModel().resumeAt?.place?.locator)
        onMain { back.dispatchOnBackCancelled() }
        assertEquals(away, settled(view))
        visible(awayPixels, true)
        assertEquals(null, onMain { view.markedLine })

        peek(BackEventCompat.EDGE_RIGHT)
        visible(right, false)
        onMain { back.onBackPressed() }
        assertEquals(origin, settled(view))
        assertEquals(top, onMain { view.lineTopOf(origin.position) })
        assertEquals(origin.position, onMain { view.markedLine })
        visible(left, true)
        visible(right, false)
        assertTrue(!onMain { view.goBack() })
        listOf(left, right, awayPixels).forEach { it.recycle() }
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
        assertEquals(here, Device.waitFor(5_000) { onMain { view.markedLine } })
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
        Device.longPress(x, y) { view.selected != null }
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
        assertEquals(true, Device.waitFor(5_000) { Device.statusBarVisible().takeIf { it } })
    }

    /** Opens Frankenstein at [position] with the chrome shown, as a book opens; nothing is left for back to undo. */
    private fun openAt(position: Position): ReaderView {
        openFromAnotherApp(Books.FRANKENSTEIN)
        val view = reader(Books.FRANKENSTEIN_TITLE)
        if (!ui.wait(Until.hasObject(By.res(TAG_BAR)), 1_500)) Device.tap(ui.displayWidth / 2, ui.displayHeight / 2)
        assertChrome(shown = true)
        Device.restoreAt(view, position)
        settled(view)
        return view
    }

    private fun assertChrome(shown: Boolean) {
        val bar = if (shown) ui.wait(Until.hasObject(By.res(TAG_BAR)), 5_000) else ui.wait(Until.gone(By.res(TAG_BAR)), 5_000)
        assertTrue("The chrome should be ${if (shown) "shown" else "hidden"}", bar)
        // The system bars follow the chrome.
        assertEquals(shown, Device.waitFor(5_000) { Device.statusBarVisible().takeIf { it == shown } })
    }

    /** Puts a finger down at ([x], [fromY]) and drags it to [toY], where it is [held] before it lifts. */
    private fun holdDrag(x: Float, fromY: Float, toY: Float, held: () -> Unit) {
        val downTime = SystemClock.uptimeMillis()
        Device.touch(downTime, MotionEvent.ACTION_DOWN, x, fromY)
        try {
            for (step in 1..20) {
                Device.touch(downTime, MotionEvent.ACTION_MOVE, x, fromY + (toY - fromY) * step / 20)
                Device.pace(16)
            }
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

    private companion object {
        const val PACKAGE = "app.quokka.reader"
    }
}
