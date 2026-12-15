package app.quokka

import android.graphics.PointF
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import app.quokka.Device.onMain
import app.quokka.Device.openFromAnotherApp
import app.quokka.Device.reader
import app.quokka.Device.screenshot
import app.quokka.Device.ui
import app.quokka.Selecting.actions
import app.quokka.Selecting.selectedText
import app.quokka.engine.model.Paragraph
import app.quokka.engine.position.Position
import app.quokka.engine.position.ReadingStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SelectionTest {
    private val app get() = QuokkaApp.of(Device.instrumentation.targetContext)

    @Test
    fun aWordShowsItsMeaningFirstAndASentenceWhatToDoWithIt() {
        openFromAnotherApp(Books.FRANKENSTEIN)
        val view = reader(Books.FRANKENSTEIN_TITLE)
        val saw = Selecting.find(view.book!!, "saw")

        // A long-press selects the word, and its meaning comes first: "saw" is most likely the verb "see".
        // The actions float just under the word, where the finger let go.
        var bar = Selecting.longPress(view, saw)
        assertEquals("saw", selectedText(view))
        val sheet = Selecting.sheet()
        assertEquals("see", sheet.findObject(By.res("headword")).text)
        assertNull("An action is in the sheet", sheet.findObject(By.res("action-highlight")))
        bar = Selecting.bar()
        assertEquals(listOf("highlight", "copy", "share", "translate"), actions(bar))
        Selecting.assertUnderTheFinger(view, bar)
        assertTrue("The bar is under the sheet", bar.visibleBounds.bottom <= sheet.visibleBounds.top)
        screenshot("select-word")

        // Dragging the end handle to the end of the sentence selects it; nothing is defined, so the
        // sheet leaves, and keeping it comes first on the bar.
        bar = Selecting.dragToSentenceEnd(view, saw) { screenshot("select-drag") }
        val text = (view.book!!.chapters[saw.chapter].blocks[saw.block] as Paragraph).text.text
        val selected = selectedText(view)
        assertTrue("Selected \"$selected\"", selected == text.substring(saw.start, saw.stop) || selected == text.substring(saw.start, saw.stop + 1))
        Selecting.sheetGone()
        assertEquals(listOf("highlight", "copy", "share", "translate"), actions(bar))
        Selecting.assertUnderTheFinger(view, bar)
        screenshot("select-sentence")

        // A long-press on an icon names it, above the finger, and does nothing else. The name shows
        // for a moment, so it is looked for while the finger is still down.
        val kept = app.highlights.inBook(app.library.lastOpened()!!.id).size
        val icon = bar.findObject(By.res("action-highlight")).visibleBounds
        val down = SystemClock.uptimeMillis()
        finger(down, MotionEvent.ACTION_DOWN, icon.exactCenterX(), icon.exactCenterY())
        try {
            assertTrue("The icon wasn't named", ui.wait(Until.hasObject(By.text("Highlight")), 3_000))
            screenshot("select-tooltip")
        } finally {
            finger(down, MotionEvent.ACTION_UP, icon.exactCenterX(), icon.exactCenterY())
        }
        assertEquals(selected, selectedText(view))
        assertEquals("Highlighted by a long-press", kept, app.highlights.inBook(app.library.lastOpened()!!.id).size)
        ui.wait(Until.gone(By.text("Highlight")), 5_000)

        // Other apps' text actions wait behind the more button, in a sheet; back closes only that sheet.
        bar.findObject(By.res("action-more"))?.let { more ->
            more.click()
            val rest = Selecting.sheet()
            assertTrue("Nothing behind the more button", rest.childCount > 0)
            screenshot("select-more")
            ui.pressBack()
            Selecting.sheetGone()
            assertEquals(selected, selectedText(view))
            bar = Selecting.bar()
        }

        // Scrolling moves the bar with the selected text instead of hiding it.
        val beforeScroll = bar.visibleBounds
        val handleBefore = checkNotNull(onMain { view.selectionHandles().second })
        val downScroll = SystemClock.uptimeMillis()
        val scrollX = ui.displayWidth / 2f
        val fromY = ui.displayHeight * 0.55f
        val deltaY = Device.px(80f)
        finger(downScroll, MotionEvent.ACTION_DOWN, scrollX, fromY)
        try {
            for (step in 1..10) {
                finger(downScroll, MotionEvent.ACTION_MOVE, scrollX, fromY + deltaY * step / 10)
                Device.pace(16)
            }
            val midBar = ui.findObject(By.res("selection-actions"))
            assertTrue("The bar hid while scrolling", midBar != null && !midBar.visibleBounds.isEmpty)
            val handleAfter = checkNotNull(onMain { view.selectionHandles().second })
            assertTrue("The bar didn't move with the selection", midBar!!.visibleBounds.top > beforeScroll.top + deltaY / 2)
            assertEquals("The bar drifted from the handle", (handleAfter.y - handleBefore.y).toDouble(), (midBar.visibleBounds.top - beforeScroll.top).toDouble(), Device.px(6f).toDouble())
        } finally {
            finger(downScroll, MotionEvent.ACTION_UP, scrollX, fromY + deltaY)
        }
        bar = Selecting.bar()

        // The end handle's lower half lies over the bar, in front of it. A press around the bulb
        // — even slightly below and beside it on the bar — moves the handle instead of pressing the
        // action under it: dragging it back to the word selects the word.
        val handle = checkNotNull(onMain { view.selectionHandles().second })
        val onBar = PointF(handle.x + Device.px(10f), bar.visibleBounds.top + Device.px(14f))
        assertTrue("The handle at $handle doesn't reach into the bar (${bar.visibleBounds})", bar.visibleBounds.contains(onBar.x.toInt(), onBar.y.toInt()))
        val wordEnd = checkNotNull(onMain { view.centerOf(saw.at(saw.end - 1)) })
        val sentenceEnd = checkNotNull(onMain { view.centerOf(saw.at(saw.stop - 1)) })
        Device.drag(onBar, PointF(onBar.x + wordEnd.x - sentenceEnd.x, onBar.y + wordEnd.y - sentenceEnd.y))
        assertEquals("saw", selectedText(view))
        assertEquals("Highlighted by a press on the handle", kept, app.highlights.inBook(app.library.lastOpened()!!.id).size)
        Selecting.assertUnderTheFinger(view, Selecting.bar())

        // Back clears the selection, and its actions go with it.
        ui.pressBack()
        Selecting.barGone()
        assertNull(onMain { view.selected })

        // Long-pressing the last word at the right edge of a justified line selects it.
        val nextBlock = saw.block + 1
        val paragraph = (view.book!!.chapters[saw.chapter].blocks[nextBlock] as Paragraph).text.text
        val rightEdge = checkNotNull(
            onMain {
                Regex("\\p{L}{3,}").findAll(paragraph)
                    .mapNotNull { match ->
                        val pos = Position(saw.chapter, nextBlock, (match.range.first + match.range.last) / 2)
                        val center = view.centerOf(pos) ?: return@mapNotNull null
                        if (center.y !in (view.height * 0.22f)..(view.height * 0.8f)) return@mapNotNull null
                        match.value to center
                    }
                    .maxByOrNull { it.second.x }
            },
        ) { "No word on screen" }
        Device.longPress(rightEdge.second.x, rightEdge.second.y) { view.selected != null }
        Selecting.bar()
        assertEquals(rightEdge.first, selectedText(view))
        ui.pressBack()
        Selecting.barGone()
        assertNull(onMain { view.selected })
    }

    @Test
    fun aWordInAnotherLanguageLeadsWithTranslate() {
        openFromAnotherApp(Books.FRENCH)
        val view = reader(Books.FRENCH_TITLE)
        val stream = ReadingStream(view.book!!)
        // A paragraph past the front matter whose first line has a long word.
        val word = Regex("\\p{L}{6,}")
        val (index, match) = (stream.size / 4 until stream.size).firstNotNullOf { index ->
            (stream.block(index) as? Paragraph)?.text?.text?.let { word.find(it) }?.takeIf { it.range.first < 30 }?.let { index to it }
        }
        val position = stream.position(index)
        val found = Selecting.Found(position.chapter, position.block, match.range.first, match.range.last + 1, match.range.last + 1)

        val bar = Selecting.longPress(view, found)
        assertEquals(match.value, selectedText(view))
        assertEquals("translate", actions(bar).first())
        // Not English, so there is nothing to define and no sheet.
        Selecting.sheetGone()
        assertNull(ui.findObject(By.res("headword")))
        assertNull(ui.findObject(By.res("no-definition")))
        screenshot("select-french")
        ui.pressBack()
        Selecting.barGone()
    }

    @Test
    fun aWordTheDictionaryLacksSaysSoInOneLine() {
        openFromAnotherApp(Books.FRANKENSTEIN)
        val view = reader(Books.FRANKENSTEIN_TITLE)
        // Victor's friend's surname is in no dictionary.
        val name = Selecting.find(view.book!!, "Clerval")
        val bar = Selecting.longPress(view, name)
        val sheet = Selecting.sheet()
        assertEquals("“Clerval” isn’t in the dictionary.", sheet.findObject(By.res("no-definition")).text)
        assertEquals("highlight", actions(Selecting.bar()).first())
        Selecting.assertUnderTheFinger(view, bar)
        screenshot("select-unknown")
        ui.pressBack()
        Selecting.sheetGone()
        Selecting.barGone()
        Device.waitFor(what = "the selection to clear") { Unit.takeIf { onMain { view.selected } == null } }
    }

    /** A finger touching the screen, as the system reports one: Material's tooltips answer a finger's long-press, not an unknown pointer's. */
    private fun finger(downTime: Long, action: Int, x: Float, y: Float) {
        val pointer = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_FINGER
        }
        val coords = MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
            pressure = 1f
            size = 1f
        }
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1, arrayOf(pointer), arrayOf(coords), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        check(Device.instrumentation.uiAutomation.injectInputEvent(event, true)) { "The system refused a touch at ($x, $y)" }
        event.recycle()
    }
}
