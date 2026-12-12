package app.quokka

import android.graphics.PointF
import android.graphics.Rect
import android.os.SystemClock
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import app.quokka.Device.onMain
import app.quokka.Device.settled
import app.quokka.Device.ui
import app.quokka.engine.model.Book
import app.quokka.engine.model.Paragraph
import app.quokka.engine.model.SpanStyle
import app.quokka.engine.position.Locators
import app.quokka.engine.position.Position
import app.quokka.engine.position.ReadingStream
import app.quokka.reader.ReaderView
import app.quokka.reader.chrome.TAG_BAR
import app.quokka.reader.notes.PassageView

/** Notes and the sheet they open in, reached the way a reader does: by tapping the text. */
object Noting {
    /** A link in the text: the middle of its label, and the label itself. */
    data class Found(val at: Position, val label: String, val style: SpanStyle)

    /** The first link in the reading stream, past [from] blocks, whose style and label pass [accept]. */
    fun find(book: Book, from: Int = 0, accept: (SpanStyle, String) -> Boolean): Found {
        val stream = ReadingStream(book)
        for (index in from until stream.size) {
            val text = (stream.block(index) as? Paragraph)?.text ?: continue
            for (span in text.spans) {
                val label = text.text.substring(span.start, span.end)
                if (!accept(span.style, label)) continue
                val position = stream.position(index, (span.start + span.end - 1) / 2)
                return Found(position, label, span.style)
            }
        }
        error("No such link in ${book.metadata.title}")
    }

    /** Shows the line holding [found] at the top of the screen and taps its label. */
    fun tap(view: ReaderView, found: Found) {
        onMain { view.jumpTo(found.at) }
        settled(view)
        val center = checkNotNull(onMain { view.centerOf(found.at) }) { "\"${found.label}\" isn't on screen" }
        Device.tap(center.x.toInt(), center.y.toInt())
    }

    /** Waits for the note sheet to be up and still, and returns it with the view showing the note. */
    fun sheet(): Pair<UiObject2, PassageView> {
        val deadline = SystemClock.uptimeMillis() + 10_000
        var last: Rect? = null
        while (SystemClock.uptimeMillis() < deadline) {
            val found = ui.findObject(By.res("note-sheet"))
            val bounds = found?.let(::boundsOrNull)
            if (bounds != null && shown(bounds)) {
                if (bounds == last) {
                    val activity = Device.activity()
                    val note = checkNotNull(onMain { activity.findViewById<PassageView>(R.id.note) })
                    return (ui.findObject(By.res("note-sheet")) ?: found) to note
                }
                last = bounds
            }
            SystemClock.sleep(150)
        }
        Device.screenshot("note-sheet-missing")
        error("The note sheet never came up")
    }

    /** Waits until the note sheet has slid away. */
    fun sheetGone() {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            val found = ui.findObject(By.res("note-sheet")) ?: return
            val bounds = boundsOrNull(found)
            if (bounds != null && !shown(bounds)) return
            SystemClock.sleep(100)
        }
        error("The note sheet stayed up")
    }

    private fun boundsOrNull(sheet: UiObject2): Rect? = try {
        sheet.visibleBounds
    } catch (_: StaleObjectException) {
        null
    }

    /** A hidden sheet keeps its last page below the screen; a short note shows only a line or two above its bottom. */
    private fun shown(bounds: Rect) = !bounds.isEmpty && bounds.height() > Device.px(18f)

    /**
     * Whether the reader's chrome is up, once it has settled. The system bars come and go with it,
     * and unlike its bottom bar, a sheet never covers the status bar.
     */
    fun chromeShown(): Boolean {
        SystemClock.sleep(250)
        return Device.statusBarVisible()
    }

    /** Shows the line holding [at] at the top, with nothing for back to undo, and the chrome up. */
    fun showWithChrome(view: ReaderView, at: Position) {
        onMain {
            while (view.goBack()) Unit
            view.restore(Locators.locate(view.book!!, at))
        }
        settled(view)
        // A short drag back down the page, as a reader looks back, brings the chrome.
        if (!chromeShown()) ui.swipe(ui.displayWidth / 2, ui.displayHeight / 3, ui.displayWidth / 2, ui.displayHeight / 3 + ui.displayHeight / 10, 40)
        check(ui.wait(Until.hasObject(By.res(TAG_BAR)), 5_000)) { "The chrome never came" }
        settled(view)
    }

    /** What the note on screen says to TalkBack: its blocks' text, one after another. */
    fun text(): String {
        val passage = Device.waitFor {
            Device.instrumentation.uiAutomation.rootInActiveWindow
                ?.findAccessibilityNodeInfosByViewId("app.quokka.reader:id/note")?.firstOrNull()
                ?.takeIf { it.childCount > 0 }
        }
        return (0 until passage.childCount).mapNotNull { passage.getChild(it) }
            .joinToString("\n\n") { (it.text ?: it.contentDescription).toString() }
    }

    /** The middle of character [offset] of block [index] of [note], on screen. */
    fun centerOf(note: PassageView, index: Int, offset: Int): PointF = onMain {
        val location = IntArray(2)
        note.getLocationOnScreen(location)
        val center = checkNotNull(note.centerOf(index, offset)) { "No text at $index:$offset" }
        PointF(location[0] + center.x, location[1] + center.y)
    }
}
