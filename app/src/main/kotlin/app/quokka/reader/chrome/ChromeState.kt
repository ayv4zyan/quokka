package app.quokka.reader.chrome

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.quokka.engine.text.TextStats
import app.quokka.reader.ReaderView
import kotlin.math.roundToInt

/**
 * The chrome around the text: whether it shows, and what it says about the reader's place. It
 * follows the [reader] view through its listener. Main thread.
 */
@Stable
class ChromeState(private val progress: Progress, density: Float) {
    private val visibility = ChromeVisibility(showAfter = (SHOW_AFTER_DP * density).roundToInt(), hideAfter = (HIDE_AFTER_DP * density).roundToInt())

    var reader: ReaderView? = null

    var shown by mutableStateOf(visibility.shown)
        private set

    /** Whether the reader's place is known: the book has been laid out. The chrome waits for it rather than show a wrong place. */
    var ready by mutableStateOf(false)
        private set

    /** The section of [sections] that holds the reader's line. */
    var section by mutableIntStateOf(0)
        private set

    var minutesLeft by mutableIntStateOf(0)
        private set

    val sections get() = progress.contents.sections

    /** The place on screen when it last changed. */

    fun scrolled(requested: Int, moved: Int) {
        visibility.scrolled(requested, moved)
        show()
    }

    fun tapped() {
        visibility.tapped()
        show()
    }

    fun hide() {
        visibility.hide()
        show()
    }

    private fun show() {
        shown = visibility.shown
    }

    /** Reads the reader's place again after the screen changed. */
    fun moved() {
        val shown = reader?.shown() ?: return
        val place = progress.of(shown.first, shown.next)
        section = place.section
        minutesLeft = TextStats.minutes(place.wordsLeft)
        ready = true
    }

    private companion object {
        /** Scrolling back this far brings the chrome back: a line or two of rereading doesn't. */
        const val SHOW_AFTER_DP = 64

        /** Scrolling on this far hides it. */
        const val HIDE_AFTER_DP = 16
    }
}
