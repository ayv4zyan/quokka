package app.quokka

import android.graphics.Color
import android.graphics.PointF
import android.graphics.Rect
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiObject2
import app.quokka.Device.onMain
import app.quokka.Device.openFromAnotherApp
import app.quokka.Device.reader
import app.quokka.Device.readingTop
import app.quokka.Device.screenshot
import app.quokka.Device.settled
import app.quokka.Device.ui
import app.quokka.engine.model.Image
import app.quokka.engine.model.InlineImage
import app.quokka.engine.model.Paragraph
import app.quokka.engine.model.Table
import app.quokka.engine.position.Position
import app.quokka.engine.position.ReadingStream
import app.quokka.reader.ReaderView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PictureTest {
    @Test
    fun aPictureOpensFullscreenZoomsAndSwipesBackIntoTheText() {
        openFromAnotherApp(Books.PRIDE)
        val view = reader(Books.PRIDE_TITLE)
        val (at, alt) = illustration(view)
        val inText = openPicture(view, at)
        val viewer = viewer()
        assertEquals(alt, viewer.contentDescription)

        // Fitted to the screen on black, from edge to edge.
        val fitted = still()
        assertTrue("Not fitted: $fitted", fitted.width() > ui.displayWidth * 0.95f)
        assertTrue("Not on black", isBlack(fitted.centerX(), (readingTop(view) + fitted.top) / 2))
        screenshot("picture-open")

        // A double tap zooms in around the tap, to fill the screen; another fits it again.
        Device.doubleTap(fitted.exactCenterX(), fitted.exactCenterY())
        val zoomed = still()
        assertTrue("Not zoomed: $zoomed", zoomed.height() > fitted.height() * 1.15f && zoomed.width() >= fitted.width())
        screenshot("picture-zoomed")
        Device.doubleTap(fitted.exactCenterX(), fitted.exactCenterY())
        assertClose(fitted, still())

        // Pinching zooms too.
        viewer.pinchOpen(0.4f)
        val pinched = still()
        assertTrue("Not pinched: $pinched", pinched.height() > fitted.height() * 1.15f)
        screenshot("picture-pinched")
        Device.doubleTap(ui.displayWidth / 2f, ui.displayHeight / 2f)
        assertClose(fitted, still())

        // A swipe down takes it back into the text, which hasn't moved.
        ui.swipe(ui.displayWidth / 2, ui.displayHeight / 2, ui.displayWidth / 2, ui.displayHeight * 9 / 10, 25)
        viewerGone()
        assertEquals(inText, onMain { view.lineTopOf(at) })
        screenshot("picture-closed")
    }

    @Test
    fun backClosesThePictureBeforeItUndoesAJump() {
        openFromAnotherApp(Books.PRIDE)
        val view = reader(Books.PRIDE_TITLE)
        val before = settled(view)
        val (at, _) = illustration(view)
        openPicture(view, at)
        viewer()
        val place = settled(view)

        ui.pressBack()
        viewerGone()
        assertEquals(place, settled(view))
        ui.pressBack()
        assertEquals(before, settled(view))
    }

    @Test
    fun aPictureInTheTextOpensToo() {
        openFromAnotherApp(Books.PRIDE)
        val view = reader(Books.PRIDE_TITLE)
        // A decorated initial, set in the line like a letter.
        val stream = ReadingStream(view.book!!)
        val (index, offset) = (stream.size / 10 until stream.size).firstNotNullOf { index ->
            (stream.block(index) as? Paragraph)?.text?.spans?.firstOrNull { it.style is InlineImage }?.let { index to it.start }
        }
        val initial = stream.position(index, offset)
        onMain { view.jumpTo(initial) }
        settled(view)
        val center = checkNotNull(onMain { view.centerOf(initial) })
        ui.click(center.x.toInt(), center.y.toInt())
        viewer()
        val fitted = still()
        assertTrue("Not fitted: $fitted", fitted.width() > ui.displayWidth * 0.95f || fitted.height() > ui.displayHeight * 0.85f)
        screenshot("picture-inline")
        ui.pressBack()
        viewerGone()
    }

    @Test
    fun aTableTooNarrowForItsWordsOpensAtItsNaturalWidth() {
        openFromAnotherApp(Books.INTERNAL_LINKS)
        val view = reader(Books.INTERNAL_LINKS_TITLE)
        // Five columns of product names, too wide for the screen without breaking their words: drawn smaller, whole.
        val (at, text) = table(view) { it.rows.maxOf { row -> row.cells.size } == 5 }
        tapTableText(view, at, text, "MathMLサポート")
        screenshot("table-fitted")
        val viewer = viewer()
        assertTrue(viewer.contentDescription, viewer.contentDescription.contains("Readium 0.5.3"))
        // As wide as the screen on black, from the table's top.
        val rest = still()
        assertTrue("Not across the screen: $rest", rest.width() > ui.displayWidth * 0.95f)
        screenshot("table-open")

        // A double tap goes to reading size, wider than the screen.
        Device.doubleTap(ui.displayWidth / 3f, rest.exactCenterY())
        val reading = still()
        assertTrue("Not at reading size: $reading", reading.height() > rest.height() * 1.3f)
        screenshot("table-reading-size")
        ui.pressBack()
        viewerGone()
    }

    @Test
    fun aTableThatFitsStaysText() {
        openFromAnotherApp(Books.PRIDE)
        val view = reader(Books.PRIDE_TITLE)
        // The list of illustrations: two columns, titles and pages.
        val (at, text) = table(view) { table -> table.rows.any { row -> row.cells.any { it.text.text == "Title-page" } } }
        tapTableText(view, at, text, "Title-page")
        SystemClock.sleep(1_500)
        assertNull("A table that fits opened", ui.findObject(By.res("picture-viewer")))
    }

    @Test
    fun aPictureTapLeavesTheChromeAndBackClosesThePictureBeforeTheChrome() {
        openFromAnotherApp(Books.PRIDE)
        val view = reader(Books.PRIDE_TITLE)
        val (at, _) = illustration(view)
        Noting.showWithChrome(view, at)
        val top = checkNotNull(onMain { view.lineTopOf(at) })
        ui.click(ui.displayWidth / 2, top + ui.displayHeight / 6)
        viewer()
        still()

        ui.pressBack()
        viewerGone()
        assertTrue("The picture tap or back toggled the chrome", Noting.chromeShown())
        ui.pressBack()
        assertTrue("Back left the chrome up", !Noting.chromeShown())
    }

    /** The first table in the reading stream that passes [accept], and its plain text. */
    private fun table(view: ReaderView, accept: (Table) -> Boolean): Pair<Position, String> {
        val stream = ReadingStream(view.book!!)
        val index = (0 until stream.size).first { (stream.block(it) as? Table)?.let(accept) == true }
        return stream.position(index) to stream.block(index).plainText()
    }

    /** Shows the table at [at] at the top of the screen and taps [cell], the text of one of its cells. */
    private fun tapTableText(view: ReaderView, at: Position, text: String, cell: String) {
        onMain { view.jumpTo(at) }
        settled(view)
        val offset = text.indexOf(cell)
        assertTrue("No \"$cell\" in the table", offset >= 0)
        // A table drawn smaller than its words has no text to aim at: a tap near its top.
        val center = onMain { view.centerOf(Position(at.chapter, at.block, offset + 1)) }
            ?: PointF(ui.displayWidth / 2f, checkNotNull(onMain { view.lineTopOf(at) }) + Device.px(16f))
        ui.click(center.x.toInt(), center.y.toInt())
    }

    /** "Reading Jane's Letters", the illustration facing the title page, and its description. */
    private fun illustration(view: ReaderView): Pair<Position, String> {
        val stream = ReadingStream(view.book!!)
        val index = (0 until stream.size).first { (stream.block(it) as? Image)?.alt?.startsWith("Reading Jane") == true }
        return stream.position(index) to (stream.block(index) as Image).alt
    }

    /** Puts the picture at [at] at the top of the screen and taps it. Returns where it is drawn. */
    private fun openPicture(view: ReaderView, at: Position): Int {
        onMain { view.jumpTo(at) }
        settled(view)
        val top = checkNotNull(onMain { view.lineTopOf(at) })
        ui.click(ui.displayWidth / 2, top + ui.displayHeight / 6)
        return top
    }

    private fun viewer(): UiObject2 = checkNotNull(ui.wait(androidx.test.uiautomator.Until.findObject(By.res("picture-viewer")), 5_000)) {
        "The picture never opened"
    }

    private fun viewerGone() {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (ui.findObject(By.res("picture-viewer")) == null) return
            SystemClock.sleep(100)
        }
        assertNull("The picture stayed open", ui.findObject(By.res("picture-viewer")))
    }

    /** Waits until the picture stops moving, and returns where on screen it is: what isn't black. */
    private fun still(): Rect {
        var last = Rect()
        var since = SystemClock.uptimeMillis()
        val deadline = since + 8_000
        while (SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(80)
            val now = pictureOnScreen()
            if (now != last) {
                last = now
                since = SystemClock.uptimeMillis()
            } else if (SystemClock.uptimeMillis() - since > 400) {
                return now
            }
        }
        error("The picture never stopped moving")
    }

    /** The smallest rectangle holding everything that isn't black, below the status bar and above the navigation bar. */
    private fun pictureOnScreen(): Rect {
        val pixels = Device.pixels()
        val bars = Device.px(48f).toInt()
        val found = Rect(pixels.width, pixels.height, 0, 0)
        for (y in bars until pixels.height - bars step 6) {
            for (x in 0 until pixels.width step 6) {
                if (!black(pixels.getPixel(x, y))) found.union(x, y)
            }
        }
        return found
    }

    private fun isBlack(x: Int, y: Int) = black(Device.pixels().getPixel(x, y))

    private fun black(color: Int) = Color.red(color) + Color.green(color) + Color.blue(color) < 40

    private fun assertClose(expected: Rect, actual: Rect) {
        val slack = Device.px(8f)
        assertTrue(
            "Expected about $expected, was $actual",
            kotlin.math.abs(expected.left - actual.left) < slack && kotlin.math.abs(expected.top - actual.top) < slack &&
                kotlin.math.abs(expected.right - actual.right) < slack && kotlin.math.abs(expected.bottom - actual.bottom) < slack,
        )
    }
}
