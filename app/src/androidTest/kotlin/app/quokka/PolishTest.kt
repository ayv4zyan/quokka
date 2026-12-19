package app.quokka

import android.graphics.Color
import android.graphics.PointF
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import app.quokka.Device.onMain
import app.quokka.Device.openFromAnotherApp
import app.quokka.Device.reader
import app.quokka.Device.screenshot
import app.quokka.Device.settled
import app.quokka.Device.ui
import app.quokka.Device.waitFor
import app.quokka.engine.epub.EpubArchive
import app.quokka.engine.model.Heading
import app.quokka.engine.model.Image
import app.quokka.engine.model.InlineImage
import app.quokka.engine.model.NoteRef
import app.quokka.engine.model.Paragraph
import app.quokka.engine.model.Superscript
import app.quokka.engine.position.ReadingStream
import app.quokka.reader.chrome.TAG_BAR
import app.quokka.reader.chrome.TAG_BUBBLE
import app.quokka.reader.chrome.TAG_SCRUBBER
import app.quokka.reader.chrome.TAG_TITLE
import app.quokka.reader.layout.Pictures
import app.quokka.style.Theme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The reader's polish, each where the screen shows it. */
@RunWith(AndroidJUnit4::class)
class PolishTest {
    @Test
    fun aNoteReferenceTheBookSetsOnTheLineIsRaised() {
        openFromAnotherApp(Books.GEORGIA)
        val view = reader(Books.GEORGIA_TITLE)
        val stream = ReadingStream(view.book!!)
        // "Savannah1": a reference the book sets on the line, not as superscript.
        val index = (0 until stream.size).first { index ->
            val text = (stream.block(index) as? Paragraph)?.text ?: return@first false
            text.spans.any { span -> span.style is NoteRef && text.spans.none { it.style == Superscript && it.start <= span.start && it.end >= span.end } }
        }
        val text = (stream.block(index) as Paragraph).text
        val ref = text.spans.first { it.style is NoteRef }
        onMain { view.jumpTo(stream.position(index, ref.start)) }
        settled(view)
        screenshot("note-raised")
        // Smaller: the reference's glyphs take less of the line than the same digits at the text's size.
        val drawn = checkNotNull(onMain { view.advanceOf(stream.position(index, ref.start), ref.end - ref.start) })
        val full = Device.px(view.textSizeSp) * 0.5f * (ref.end - ref.start)
        assertTrue("A reference ${drawn}px wide for ${ref.end - ref.start} digits", drawn < full)
    }

    @Test
    fun formulasDrawnAsPicturesAreTheSizeOfTheText() {
        openFromAnotherApp(Books.CALCULUS)
        val view = reader(Books.CALCULUS_TITLE)
        val stream = ReadingStream(view.book!!)
        // "Let us begin with the simple expression y = x²": formulas in the line, then one on its own.
        val inline = (0 until stream.size).first { index ->
            (stream.block(index) as? Paragraph)?.text?.let { it.text.startsWith("Let us begin with the simple expression") && it.spans.any { s -> s.style is InlineImage } } == true
        }
        onMain { view.jumpTo(stream.position(inline)) }
        settled(view)
        val display = (inline until stream.size).first { (stream.block(it) as? Image)?.source?.endsWith(".svg") == true }
        val formula = stream.block(display) as Image
        val node = waitFor { pictureNode(formula.alt) }
        val bounds = Rect().also(node::getBoundsInScreen)
        val textSize = Device.px(view.textSizeSp)
        // Its size in ex, at the text's x-height: about 2.5 lines' worth of text, never the column's width.
        assertTrue("A formula $bounds tall for text $textSize px", bounds.height() in (textSize * 0.8f).toInt()..(textSize * 3).toInt())
        assertTrue("A formula $bounds wide", bounds.width() < ui.displayWidth * 0.8f)
        Device.waitFor(what = "the formula to draw") { Unit.takeIf { inked(bounds) } }
        screenshot("svg-math")

        // Opened, it zooms sharp: a drawing, not pixels.
        assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        assertNotNull(ui.wait(Until.findObject(By.res("picture-viewer")), 5_000))
        val picture = Viewing.still()
        Device.doubleTap(ui.displayWidth / 2f, ui.displayHeight / 2f)
        Viewing.still { it.width() > picture.width() || it.height() > picture.height() }
        screenshot("svg-zoomed")
        ui.pressBack()
        assertTrue(ui.wait(Until.gone(By.res("picture-viewer")), 5_000))
    }

    @Test
    fun aThemeChangeWhileDecodingKeepsEachDrawingsInk() {
        val file = File.createTempFile("drawing", ".epub", Device.instrumentation.targetContext.cacheDir)
        try {
            file.writeBytes(Books.epub("Drawing", withCover = false))
            EpubArchive(file).use { archive ->
                Pictures(archive, 1f, Color.BLACK, Color.WHITE) {}.use { pictures ->
                    val source = pictures.drawn(
                        """<svg xmlns="http://www.w3.org/2000/svg" width="128" height="128"><rect width="128" height="128" fill="black"/></svg>""",
                    )
                    val day = checkNotNull(pictures.block(source, 128, 128))
                    pictures.recolor(Color.WHITE, Color.BLACK)
                    val night = checkNotNull(pictures.block(source, 128, 128))
                    assertEquals(Color.BLACK, waitFor { day.bitmap }.getPixel(64, 64))
                    assertEquals(Color.WHITE, waitFor { night.bitmap }.getPixel(64, 64))
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun formulasDrawnInBlackTakeTheTextsColorOnADarkPage() {
        openFromAnotherApp(Books.CALCULUS)
        val view = reader(Books.CALCULUS_TITLE)
        val stream = ReadingStream(view.book!!)
        val display = (0 until stream.size).first { (stream.block(it) as? Image)?.source?.endsWith(".svg") == true }
        onMain { view.jumpTo(stream.position(display)) }
        settled(view)
        val app = QuokkaApp.of(Device.instrumentation.targetContext)
        try {
            onMain { app.style.choose(Theme.DARK) }
            val formula = stream.block(display) as Image
            // The book draws its formulas in black; on the dark page they are drawn in its light text color.
            waitFor(what = "the formula in light ink on a dark page") {
                Device.instrumentation.uiAutomation.clearCache()
                val node = pictureNode(formula.alt) ?: return@waitFor null
                Rect().also(node::getBoundsInScreen).takeIf { lit(it) }
            }
            screenshot("svg-math-dark")
        } finally {
            onMain { app.style.choose(Theme.AUTO) }
        }
    }

    @Test
    fun thePictureShrinksTowardTheTextAsABackGestureGoes() {
        openFromAnotherApp(Books.PRIDE)
        val view = reader(Books.PRIDE_TITLE)
        val stream = ReadingStream(view.book!!)
        val index = (0 until stream.size).first { (stream.block(it) as? Image)?.alt?.startsWith("Reading Jane") == true }
        onMain { view.jumpTo(stream.position(index)) }
        settled(view)
        val top = checkNotNull(onMain { view.lineTopOf(stream.position(index)) })
        Device.tap(ui.displayWidth / 2, top + ui.displayHeight / 6)
        assertNotNull(ui.wait(Until.findObject(By.res("picture-viewer")), 5_000))
        val rest = Device.waitForStable("the picture to stop opening") { bright().takeUnless { it.isEmpty } }
        // A back gesture from the screen's left edge, held partway: the picture heads for its place in the text, smaller.
        Device.drag(PointF(1f, ui.displayHeight / 2f), PointF(ui.displayWidth * 0.45f, ui.displayHeight / 2f)) {
            Device.waitFor(what = "the picture to follow the back gesture") {
                bright().takeIf { !it.isEmpty && it.width() < rest.width() && it.top < rest.top }
            }
            screenshot("picture-back-gesture")
        }
        assertTrue(ui.wait(Until.gone(By.res("picture-viewer")), 5_000))
    }

    @Test
    fun theScrubberBubbleNamesThePartToo() {
        openFromAnotherApp(Books.WAR_AND_PEACE)
        val view = reader(Books.WAR_AND_PEACE_TITLE)
        val stream = ReadingStream(view.book!!)
        val chapter = (0 until stream.size).first { (stream.block(it) as? Heading)?.text?.text == "CHAPTER III" }
        Device.restoreAt(view, stream.position(chapter))
        settled(view)
        if (!ui.hasObject(By.res(TAG_BAR))) Device.tap(ui.displayWidth / 2, ui.displayHeight / 2)
        val handle = checkNotNull(ui.wait(Until.findObject(By.res(TAG_SCRUBBER)), 5_000)).visibleCenter
        val down = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN, handle.x.toFloat(), handle.y.toFloat(), down)
        for (step in 1..20) {
            touch(MotionEvent.ACTION_MOVE, handle.x.toFloat(), handle.y + (ui.displayHeight / 2f - handle.y) * step / 20, down)
            Device.pace(16)
        }
        val bubble = checkNotNull(ui.wait(Until.findObject(By.res(TAG_BUBBLE)), 5_000)).text
        screenshot("scrub-bubble-part")
        touch(MotionEvent.ACTION_UP, handle.x.toFloat(), ui.displayHeight / 2f, down)
        assertTrue(bubble, Regex("""(BOOK \w+|\w+ EPILOGUE): .* · CHAPTER [IVXL]+""").matches(bubble))
        settled(view)
        // The bar keeps the section's own title.
        assertEquals(bubble.substringAfter(" · "), ui.findObject(By.res(TAG_TITLE)).text)
    }

    @Test
    fun prideAndPrejudicesChaptersAreNamedWithoutTheirCaptions() {
        openFromAnotherApp(Books.PRIDE)
        val view = reader(Books.PRIDE_TITLE)
        val stream = ReadingStream(view.book!!)
        val chapter = (0 until stream.size).first { (stream.block(it) as? Heading)?.text?.text?.trim() == "CHAPTER II." }
        onMain { view.jumpTo(stream.position(chapter)) }
        settled(view)
        if (!ui.hasObject(By.res(TAG_BAR))) Device.tap(ui.displayWidth / 2, ui.displayHeight / 2)
        assertEquals("CHAPTER II.", waitFor { ui.findObject(By.res(TAG_TITLE))?.text })
        // The heading's picture and its caption stand above it, as the book's headpiece.
        onMain { view.jumpTo(stream.position(chapter - 2)) }
        settled(view)
        screenshot("pride-headpiece")
    }

    private fun pictureNode(alt: String): AccessibilityNodeInfo? {
        val root = Device.instrumentation.uiAutomation.rootInActiveWindow ?: return null
        val reader = root.findAccessibilityNodeInfosByViewId("app.quokka.reader:id/reader").firstOrNull() ?: return null
        return (0 until reader.childCount).mapNotNull { reader.getChild(it) }.firstOrNull { it.className == "android.widget.ImageView" && it.contentDescription?.toString() == alt }
    }

    /** Wait for the margin to turn dark too, so the old white page can't pass as light ink. */
    private fun lit(bounds: Rect): Boolean {
        val pixels = Device.pixels()
        try {
            if (Color.red(pixels.getPixel(4, pixels.height / 3)) > 128) return false
            for (y in bounds.top until bounds.bottom step 2) for (x in bounds.left until bounds.right step 2) {
                val color = pixels.getPixel(x, y)
                if (Color.red(color) + Color.green(color) + Color.blue(color) > 450) return true
            }
            return false
        } finally {
            pixels.recycle()
        }
    }

    /** Whether anything is drawn in [bounds] on the white page. */
    private fun inked(bounds: Rect): Boolean {
        val pixels = Device.pixels()
        try {
            for (y in bounds.top until bounds.bottom step 2) for (x in bounds.left until bounds.right step 2) {
                val color = pixels.getPixel(x, y)
                if (Color.red(color) + Color.green(color) + Color.blue(color) < 300) return true
            }
            return false
        } finally {
            pixels.recycle()
        }
    }

    /**
     * The smallest rectangle holding the white of the open picture's paper, between the system bars:
     * the page behind shows only dimmed, through what is left of the black.
     */
    private fun bright(): Rect {
        val pixels = Device.pixels()
        try {
            val bars = Device.px(48f).toInt()
            val found = Rect(pixels.width, pixels.height, 0, 0)
            for (y in bars until pixels.height - bars step 6) for (x in 0 until pixels.width step 6) {
                val color = pixels.getPixel(x, y)
                if (Color.red(color) + Color.green(color) + Color.blue(color) >= 690) found.union(x, y)
            }
            return found
        } finally {
            pixels.recycle()
        }
    }

    private fun touch(action: Int, x: Float, y: Float, downTime: Long) {
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        Device.instrumentation.uiAutomation.injectInputEvent(event, true)
        event.recycle()
    }
}
