package app.quokka

import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.util.Log
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import app.quokka.Device.onMain
import app.quokka.Device.openFromAnotherApp
import app.quokka.Device.reader
import app.quokka.Device.screenshot
import app.quokka.Device.settled
import app.quokka.Device.ui
import app.quokka.engine.model.NoteRef
import app.quokka.engine.model.Stream
import app.quokka.engine.position.Position
import app.quokka.engine.position.ReadingStream
import app.quokka.engine.search.BookSearch
import app.quokka.engine.search.Match
import app.quokka.engine.search.Place
import app.quokka.library.OpenBook
import app.quokka.reader.ReaderView
import app.quokka.reader.Screen
import app.quokka.reader.chrome.TAG_BAR
import app.quokka.reader.search.TAG_COUNT
import app.quokka.reader.search.TAG_FIELD
import app.quokka.reader.search.TAG_RESULT
import app.quokka.reader.search.TAG_SHEET
import app.quokka.reader.selection.TextPoint
import app.quokka.reader.selection.TextRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Search inside the book: find as you type, go to a match, and come back. */
@RunWith(AndroidJUnit4::class)
class SearchTest {
    private val accent get() = Device.instrumentation.targetContext.getColor(android.R.color.system_accent1_600)

    @Test
    fun aWordIsFoundAsItIsTypedATapGoesThereAndBackReturns() {
        val view = open(Books.FRANKENSTEIN, Books.FRANKENSTEIN_TITLE)
        Noting.showWithChrome(view, ReadingStream(view.book!!).position(READING))
        val before = settled(view)

        val field = openSearch()
        assertTrue("The field isn't focused", field.isFocused)
        assertTrue("The keyboard isn't up", waitFor { keyboardShown().takeIf { it } } == true)
        screenshot("search-open")

        field.text = "Clerval"
        val expected = openBook().search.find("Clerval").matches
        assertEquals("${expected.size} matches", waitForCount("${expected.size} matches"))
        assertTrue("The first result doesn't show the word", results().first().findObjects(By.textContains("Clerval")).isNotEmpty())
        screenshot("search-typing")

        // The keyboard's search key puts it away, to show more results.
        pressSearchKey()
        val hid = waitFor(3_000, pollMs = 200) { (!keyboardShown()).takeIf { it } } == true || run {
            pressSearchKey()
            waitFor(7_000, pollMs = 200) { (!keyboardShown()).takeIf { it } } == true
        }
        assertTrue("The keyboard stayed up", hid)
        SystemClock.sleep(500)
        screenshot("search-results")

        // A tap on the second result goes there, a quarter of the way down the screen, and marks it.
        results()[1].click()
        val landed = expected[1].inStream()
        // The mark on the match lasts a moment, so it is read as the tap lands, before the sheet's slide away, which a slow device stretches.
        assertEquals(landed, waitFor { onMain { view.landedMatch } })
        assertTrue("The sheet stayed up", ui.wait(Until.gone(By.res(TAG_SHEET)), 5_000))
        val pixels = Device.pixels()
        assertTrue("The match isn't marked on screen", tint(view, pixels, landed) > 0.3f)
        screenshot("search-landed")
        val top = checkNotNull(onMain { view.lineTopOf(landed.start.position(view)) })
        val readingTop = Device.readingTop(view)
        assertTrue("The match sits at the top ($top)", top > readingTop + Device.px(18f * 1.5f * 3))
        assertTrue("The match sits low ($top)", top < ui.displayHeight / 2)
        // The mark fades.
        assertNotNull("The mark never faded", waitFor { if (onMain { view.landedMatch } == null) Unit else null })
        assertTrue("Still marked after fading", tint(view, Device.pixels(), landed) < 0.1f)

        // Reopened, the sheet keeps the query and its results, and the next result is one tap away.
        val again = openSearch()
        assertEquals("Clerval", again.text)
        assertEquals("${expected.size} matches", waitForCount("${expected.size} matches"))
        SystemClock.sleep(500)
        assertFalse("The keyboard came up over the results", keyboardShown())
        screenshot("search-reopened")
        // The match gone to shows above the sheet, marked with the others on screen.
        val landedAt = checkNotNull(onMain { view.centerOf(landed.start.position(view)) }).y
        assertTrue("The sheet (top ${sheetTop()}) covers the match gone to (at $landedAt)", landedAt < sheetTop())
        assertTrue("The match gone to isn't marked above the sheet", tint(view, Device.pixels(), landed, soft = true) > 0.5f)
        results()[2].click()
        assertEquals(expected[2].inStream(), waitFor { onMain { view.landedMatch } })
        assertTrue(ui.wait(Until.gone(By.res(TAG_SHEET)), 5_000))

        // Results gone to one after another share one step back, to where the reader was before searching.
        ui.pressBack()
        assertEquals(before, settled(view))
        assertFalse("Back left a step to undo", onMain { view.goBack() })
    }

    @Test
    fun aQueryWithoutAccentsFindsWordsWithThem() {
        val view = open(Books.FRANKENSTEIN, Books.FRANKENSTEIN_TITLE)
        Noting.showWithChrome(view, ReadingStream(view.book!!).position(READING))
        openSearch().text = "saleve"
        assertEquals("4 matches", waitForCount("4 matches"))
        screenshot("search-accents")
        results().first().click()
        val landed = checkNotNull(waitFor { onMain { view.landedMatch } })
        assertTrue(ui.wait(Until.gone(By.res(TAG_SHEET)), 5_000))
        assertEquals("Salêve", text(view, landed))
        ui.pressBack()
    }

    @Test
    fun aQueryWithNothingToFindSaysSo() {
        val view = open(Books.FRANKENSTEIN, Books.FRANKENSTEIN_TITLE)
        Noting.showWithChrome(view, ReadingStream(view.book!!).position(READING))
        openSearch().text = "quokka"
        assertEquals("“quokka” isn’t in this book.", waitForCount("“quokka” isn’t in this book."))
        assertTrue(results().isEmpty())
        screenshot("search-nothing")
        ui.pressBack()
        ui.pressBack()
        assertTrue(ui.wait(Until.gone(By.res(TAG_SHEET)), 5_000))
    }

    @Test
    fun matchesOnScreenAreMarkedWhileTheSheetIsUp() {
        val view = open(Books.FRANKENSTEIN, Books.FRANKENSTEIN_TITLE)
        // A match on the first line of its paragraph, put at the top of the screen, where the sheet leaves the text in sight.
        val match = openBook().search.find("Elizabeth").matches.first { it.place is Place.Text && it.start in 1..20 }
        val range = match.inStream()
        Noting.showWithChrome(view, range.start.position(view).copy(offset = 0))
        assertTrue("Marked before searching", tint(view, Device.pixels(), range) < 0.1f)

        openSearch().text = "Elizabeth"
        waitForCount(null)
        SystemClock.sleep(500)
        screenshot("search-marks")
        val at = checkNotNull(onMain { view.centerOf(range.start.position(view)) }).y
        assertTrue("The sheet (top ${sheetTop()}) covers the match (at $at)", at < sheetTop())
        val share = tint(view, Device.pixels(), range, soft = true)
        assertTrue("The match above the sheet isn't marked ($share)", share > 0.5f)

        // Closing the sheet takes the marks away.
        ui.pressBack()
        if (ui.hasObject(By.res(TAG_SHEET))) ui.pressBack()
        assertTrue(ui.wait(Until.gone(By.res(TAG_SHEET)), 5_000))
        SystemClock.sleep(300)
        assertTrue("Still marked after closing", tint(view, Device.pixels(), range) < 0.1f)
    }

    @Test
    fun aMatchInANoteOpensTheNoteOverWhereTheTextRefersToIt() {
        val view = open(Books.GEORGIA, Books.GEORGIA_TITLE)
        val ref = Noting.find(view.book!!) { style, label -> style is NoteRef && style.target.stream == Stream.NOTES && label == "1" }
        Noting.showWithChrome(view, ReadingStream(view.book!!).position(0))
        val before = settled(view)
        openSearch().text = "Chattooga"
        waitForCount(null)
        val note = ui.wait(Until.findObject(By.text("Note")), 5_000)
        assertNotNull("No result is marked as a note", note)
        screenshot("search-note-result")
        note.parent.click()

        // Read the landed mark as soon as the passage attaches so slower software rendering can't
        // outlive its 1.5s hold timer while UI Automator waits for sheet bounds to settle.
        val activity = Device.activity()
        val (passage, landed) = checkNotNull(
            waitFor(10_000) {
                onMain {
                    val found = activity.findViewById<app.quokka.reader.notes.PassageView>(R.id.note)
                    val mark = found?.landedMatch
                    if (found != null && mark != null) found to mark else null
                }
            },
        ) { "The note doesn't mark the match" }
        Noting.sheet()
        val text = onMain { passage.excerpt.block(landed.start.index).plainText().substring(landed.start.offset, landed.end.offset) }
        assertEquals("Chattooga", text)
        // The text went to the reference, which shows above the sheet.
        assertNotNull("The reference isn't on screen", onMain { view.centerOf(ref.at) })
        screenshot("search-note")

        // The search sheet's keyboard finishes hiding first, so back reaches the note, not the keyboard.
        waitFor { onMain { view.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) != true }.takeIf { it } }
        ui.pressBack()
        Noting.sheetGone()
        ui.pressBack()
        assertEquals(before, settled(view))
    }

    /** Times search where it runs, on the phone, on War and Peace; `scripts/e2e.sh` keeps the numbers. */
    @Test
    fun searchTimesOnWarAndPeace() {
        open("pg2600.epub3.epub", "War and Peace")
        val book = openBook()
        val runs = 7
        lateinit var search: BookSearch
        val builds = List(runs) { time { search = BookSearch(book.stream, book.contents) } }
        val lines = mutableListOf("War and Peace: ${book.stream.size} blocks, ${search.length} folded characters", "build ${summary(builds)}")
        for (query in listOf("the", "prince", "borodino", "telescope")) {
            var count = 0
            repeat(2) { count = search.find(query).matches.size }
            val finds = List(runs) { time { count = search.find(query).matches.size } }
            lines += "\"$query\" $count matches, find ${summary(finds)}"
            assertTrue(count > 0)
        }
        lines.forEach { Log.i("QuokkaSearch", it) }
        Device.writeShared("search-times.txt", lines.joinToString("\n", postfix = "\n"))
    }

    private companion object {
        /** A stream block in Frankenstein's first letter, past its contents. */
        const val READING = 120
    }

    private fun open(file: String, title: String): ReaderView {
        openFromAnotherApp(file)
        return reader(title)
    }

    private fun openBook(): OpenBook = (Device.viewModel().screen.value as Screen.Reading).book

    /** Taps the bottom bar's search button and returns the field, once the sheet is up. */
    private fun openSearch(): UiObject2 {
        ui.wait(Until.findObject(By.res(TAG_BAR)), 5_000).findObject(By.desc("Search")).click()
        val field = ui.wait(Until.findObject(By.res(TAG_FIELD)), 5_000)
        assertNotNull("The search sheet didn't open", field)
        return field
    }

    /** Waits for the line above the results to read [text], or to show at all when [text] is null; returns what it reads. */
    private fun waitForCount(text: String?): String {
        val deadline = SystemClock.uptimeMillis() + 15_000
        var last: String? = null
        while (SystemClock.uptimeMillis() < deadline) {
            last = ui.findObject(By.res(TAG_COUNT))?.text
            if (last != null && (text == null || last == text)) return last
            SystemClock.sleep(100)
        }
        error("The count reads \"$last\", not \"$text\"")
    }

    /** Where the search sheet's top edge is on screen: its drag handle sits above the field. */
    private fun sheetTop(): Float = ui.findObject(By.res(TAG_FIELD)).visibleBounds.top - Device.px(48f)

    /** The results on the sheet, top to bottom. */
    private fun results(): List<UiObject2> {
        repeat(5) { attempt ->
            try {
                return ui.findObjects(By.res(TAG_RESULT)).sortedBy { it.visibleBounds.top }
            } catch (e: StaleObjectException) {
                if (attempt == 4) throw e
                SystemClock.sleep(100)
            }
        }
        error("unreachable")
    }

    /**
     * The keyboard's search key, as it reaches the field: an editor action, not a key press, which
     * would take the window out of touch mode and draw focus highlights a reader never sees.
     */
    private fun pressSearchKey() {
        Device.instrumentation.uiAutomation.clearCache()
        val nodes = ArrayDeque(listOf(checkNotNull(Device.instrumentation.uiAutomation.rootInActiveWindow)))
        while (nodes.isNotEmpty()) {
            val node = nodes.removeFirst()
            if (node.viewIdResourceName == TAG_FIELD) {
                check(node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) { "The field took no search key" }
                return
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let(nodes::addLast)
        }
        error("No search field on screen")
    }

    private fun keyboardShown() =Device.shell("dumpsys input_method").contains("mInputShown=true")

    private fun Match.inStream(): TextRange {
        val index = (place as Place.Text).index
        return TextRange(TextPoint(index, start), TextPoint(index, end))
    }

    private fun TextPoint.position(view: ReaderView): Position = ReadingStream(view.book!!).position(index, offset)

    private fun text(view: ReaderView, range: TextRange) = ReadingStream(view.book!!).block(range.start.index).plainText().substring(range.start.offset, range.end.offset)

    /**
     * How much of a band just inside the top of [range]'s first line shows the accent painted over
     * the page: a mark. [soft] asks for the faint mark of matches on screen, otherwise any strength counts.
     */
    private fun tint(view: ReaderView, pixels: Bitmap, range: TextRange, soft: Boolean = false): Float {
        try {
            val start = range.start.position(view)
            val last = start.copy(offset = range.end.offset - 1)
            val top = checkNotNull(onMain { view.lineTopOf(start) })
            val from = checkNotNull(onMain { view.centerOf(start) }).x.toInt()
            val to = checkNotNull(onMain { view.centerOf(last) }).x.toInt()
            val xs = (minOf(from, to)..maxOf(from, to) step 3).toList()
            return xs.count { x -> strength(pixels.getPixel(x, top + 4)).let { if (soft) it in 0.1f..0.28f else it > 0.1f } } / xs.size.toFloat()
        } finally {
            pixels.recycle()
        }
    }

    /** How strongly [pixel] shows the accent over a white page: 0 for white, 1 for the accent; -1 when it isn't the accent's tint. */
    private fun strength(pixel: Int): Float {
        val accent = accent
        val channels = listOf(Color.red(pixel) to Color.red(accent), Color.green(pixel) to Color.green(accent), Color.blue(pixel) to Color.blue(accent))
            .filter { (_, a) -> a < 200 }
            .map { (p, a) -> (255 - p) / (255f - a) }
        if (channels.isEmpty() || channels.max() - channels.min() > 0.12f) return -1f
        return channels.average().toFloat()
    }

    private fun <T : Any> waitFor(timeoutMs: Long = 5_000, pollMs: Long = 50, value: () -> T?): T? {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            value()?.let { return it }
            SystemClock.sleep(pollMs)
        }
        return null
    }

    private inline fun time(block: () -> Unit): Double {
        val start = System.nanoTime()
        block()
        return (System.nanoTime() - start) / 1e6
    }

    private fun summary(ms: List<Double>): String {
        val sorted = ms.sorted()
        return "median %.1f ms (%.1f to %.1f, %d runs)".format(sorted[sorted.size / 2], sorted.first(), sorted.last(), sorted.size)
    }
}
