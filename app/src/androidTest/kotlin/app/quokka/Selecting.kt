package app.quokka

import android.graphics.Color
import android.graphics.PointF
import android.graphics.Rect
import android.os.SystemClock
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiObject2
import app.quokka.Device.onMain
import app.quokka.Device.settled
import app.quokka.Device.ui
import app.quokka.engine.model.Book
import app.quokka.engine.model.Paragraph
import app.quokka.engine.position.Position
import app.quokka.engine.position.ReadingStream
import app.quokka.reader.ReaderView
import app.quokka.reader.selection.text
import org.junit.Assert.assertTrue
import java.util.regex.Pattern
import kotlin.math.abs
import kotlin.math.min

/** Selecting text the way a reader does, with a long-press and a handle. */
object Selecting {
    /** [word] at characters [start] up to [end] of a paragraph, whose sentence ends with the period at [stop]. */
    data class Found(val chapter: Int, val block: Int, val start: Int, val end: Int, val stop: Int) {
        fun at(offset: Int) = Position(chapter, block, offset)
    }

    /**
     * The first [word] in a paragraph past the front matter, near the paragraph's start, whose
     * sentence ends a few lines later in the same paragraph, so both are on screen when the
     * paragraph is at the top.
     */
    fun find(book: Book, word: String): Found {
        val pattern = Regex("\\b$word\\b")
        for (chapter in book.chapters.filter { it.linear }.drop(2)) {
            for ((index, block) in chapter.blocks.withIndex()) {
                val text = (block as? Paragraph)?.text?.text ?: continue
                for (match in pattern.findAll(text)) {
                    if (match.range.first > 120) break
                    val stop = text.indexOf('.', match.range.last)
                    if (stop - match.range.first in 40..150) return Found(chapter.index, index, match.range.first, match.range.last + 1, stop)
                }
            }
        }
        error("No \"$word\" with a short sentence after it in ${book.metadata.title}")
    }

    /** Puts [found]'s paragraph at the top and long-presses the middle of its word. Returns the action bar. */
    fun longPress(view: ReaderView, found: Found): UiObject2 {
        onMain { view.jumpTo(Position(found.chapter, found.block)) }
        settled(view)
        val middle = checkNotNull(onMain { view.centerOf(found.at((found.start + found.end) / 2)) }) { "The word isn't on screen" }
        Device.longPress(middle.x, middle.y)
        return bar()
    }

    /** Drags the selection's end handle from the end of [found]'s word to the end of its sentence. Returns the action bar. */
    fun dragToSentenceEnd(view: ReaderView, found: Found, held: () -> Unit = {}): UiObject2 {
        val handle = checkNotNull(onMain { view.selectionHandles().second }) { "No end handle on screen" }
        val from = checkNotNull(onMain { view.centerOf(found.at(found.end - 1)) })
        val to = checkNotNull(onMain { view.centerOf(found.at(found.stop - 1)) })
        Device.drag(handle, PointF(handle.x + to.x - from.x, handle.y + to.y - from.y), held)
        return bar()
    }

    /**
     * Waits for the action bar to show by the selection and hold still. For a word it comes once the
     * definition has risen, which the first selection after a fresh start on a slow emulator takes a
     * while to look up.
     */
    fun bar(): UiObject2 {
        val deadline = SystemClock.uptimeMillis() + 15_000
        var last: Rect? = null
        while (SystemClock.uptimeMillis() < deadline) {
            val bar = ui.findObject(By.res("selection-actions"))
            val bounds = bar?.let(::boundsOrNull)
            if (bounds != null && !bounds.isEmpty) {
                if (bounds == last) return bar
                last = bounds
            }
            SystemClock.sleep(150)
        }
        val sheet = ui.findObject(By.res("selection-sheet"))?.let(::boundsOrNull)
        error("The action bar never held still by the selection: last at $last, the sheet at $sheet")
    }

    /** Waits until the action bar has faded away. */
    fun barGone() {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            val bar = ui.findObject(By.res("selection-actions")) ?: return
            if (boundsOrNull(bar)?.isEmpty == true) return
            SystemClock.sleep(100)
        }
        error("The action bar stayed")
    }

    /**
     * Checks [bar] leaves the selection in sight: it is above the line holding the selection's
     * start, at [start], or below the end handle. Returns whether it is above.
     */
    fun assertClearOfSelection(view: ReaderView, bar: UiObject2, start: Position): Boolean {
        val top = checkNotNull(onMain { view.lineTopOf(start) })
        val handle = checkNotNull(onMain { view.selectionHandles().second }) { "No end handle on screen" }
        val bounds = bar.visibleBounds
        assertTrue("The bar ($bounds) covers the selection, from $top to ${handle.y}", bounds.bottom <= top || bounds.top >= handle.y)
        return bounds.bottom <= top
    }

    /** Waits for the selection sheet to be up and still. A hidden sheet keeps its last content below the screen. */
    fun sheet(): UiObject2 {
        val deadline = SystemClock.uptimeMillis() + 10_000
        var last: Rect? = null
        while (SystemClock.uptimeMillis() < deadline) {
            val sheet = ui.findObject(By.res("selection-sheet"))
            val bounds = sheet?.let(::boundsOrNull)
            if (bounds != null && shown(bounds)) {
                if (bounds == last) return sheet
                last = bounds
            }
            SystemClock.sleep(150)
        }
        error("The selection sheet never came up")
    }

    /** A sheet holding only a line saying the dictionary lacks a word is low, but its top is in sight; a hidden one is below the screen. */
    private fun shown(bounds: Rect) = !bounds.isEmpty && bounds.top < ui.displayHeight * 19 / 20

    /** The bar's actions, left to right, without the more button. */
    fun actions(bar: UiObject2): List<String> = bar.findObjects(By.res(Pattern.compile("action-.*")))
        .sortedBy { it.visibleBounds.left }
        .map { it.resourceName.removePrefix("action-") }
        .filter { it != "more" }

    fun selectedText(view: ReaderView): String? = onMain { view.selected?.let { ReadingStream(view.book!!).text(it) } }

    /**
     * How much of a band just inside the top of the line holding [position] shows [color], from that
     * character on. Line tops sit above the letters, so the band shows what is painted behind them.
     */
    fun share(view: ReaderView, position: Position, color: Int): Float {
        val top = checkNotNull(onMain { view.lineTopOf(position) })
        val start = checkNotNull(onMain { view.centerOf(position) })
        val pixels = Device.pixels()
        return try {
            val xs = (start.x.toInt() until min(pixels.width - 80, start.x.toInt() + 400) step 4).toList()
            assertTrue("No room to sample", xs.size > 10)
            xs.count { close(pixels.getPixel(it, top + 4), color) } / xs.size.toFloat()
        } finally {
            pixels.recycle()
        }
    }

    private fun close(a: Int, b: Int) = abs(Color.red(a) - Color.red(b)) + abs(Color.green(a) - Color.green(b)) + abs(Color.blue(a) - Color.blue(b)) < 24

    /** Waits until the selection sheet has slid away. */
    fun sheetGone() {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            val sheet = ui.findObject(By.res("selection-sheet")) ?: return
            val bounds = boundsOrNull(sheet)
            if (bounds != null && !shown(bounds)) return
            SystemClock.sleep(100)
        }
        error("The selection sheet stayed up")
    }

    /** [sheet]'s bounds, or null when its node changed between finding it and reading it; the callers look again. */
    private fun boundsOrNull(sheet: UiObject2): Rect? = try {
        sheet.visibleBounds
    } catch (_: StaleObjectException) {
        null
    }
}
