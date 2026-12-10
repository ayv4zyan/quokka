package app.quokka.reader.chrome

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import app.quokka.engine.position.Locators
import app.quokka.engine.position.Position
import app.quokka.engine.text.TextStats
import app.quokka.reader.ReaderView
import kotlin.math.roundToInt

/**
 * The chrome around the text: whether it shows, what it says about the reader's place, and the
 * scrubber's drag. It follows the [reader] view through its listener. Main thread.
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

    /** Whether the card that ends the book shows: there is no time left, the book is finished. */
    var finished by mutableStateOf(false)
        private set

    /** Where the scrubber's handle sits, from 0 at the start of the book to 1 at its end. */
    var handle by mutableFloatStateOf(0f)
        private set

    /** The section under the handle while the reader drags it, or -1. */
    var scrubbing by mutableIntStateOf(-1)
        private set

    /** How far a back gesture that would hide the chrome has come, from 0 to 1. */
    var backProgress by mutableFloatStateOf(0f)

    /**
     * Whether the chrome stays, because TalkBack explores the screen by touch: hidden, it would
     * take away the buttons a reader finds by touch.
     */
    var pinned = false
        set(value) {
            field = value
            show()
        }

    /** Whether back hides the chrome: it shows and isn't [pinned]. */
    val hideable get() = shown && !pinned

    val sections get() = progress.contents.sections

    /** The screen moved while the chrome was hidden; its place is read again when the chrome shows. */
    private var stale = false

    /** The place on screen when it last changed. */
    private var place: Place? = null
    private var first: Position? = null

    /** The screen a drag started from, which sets how words map to the handle for the whole drag. */
    private var scrubFrom: Place? = null
    private var scrubJumped = false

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
        val visible = visibility.shown || pinned
        if (visible && !shown) backProgress = 0f
        shown = visible
        if (!shown) reader?.coveredBottom = 0
        if (shown && stale) moved()
    }

    /** The bar's top is at row [top] of the window: TalkBack keeps what it reads above it. */
    fun barPlaced(top: Int) {
        val reader = reader ?: return
        if (shown) reader.coveredBottom = maxOf(0, reader.height - top)
    }

    /**
     * Reads the reader's place again after the screen changed, while anything shows it: hidden
     * chrome waits until it shows. While a drag lasts, the handle follows the finger instead.
     */
    fun moved() {
        if (!shown && scrubbing < 0) {
            stale = true
            return
        }
        stale = false
        val shown = reader?.shown() ?: return
        val place = progress.of(shown.first, shown.next)
        this.place = place
        first = shown.first
        section = place.section
        minutesLeft = TextStats.minutes(place.wordsLeft)
        finished = shown.finished
        if (scrubbing < 0) handle = place.handle
        ready = true
    }

    fun startScrub() {
        val place = place ?: return
        scrubFrom = place
        scrubJumped = false
        scrubbing = place.section
    }

    /**
     * Shows the place at [to] on the handle's track. The first move remembers where the reader
     * was, so back returns there; [haptics] ticks as the handle crosses into another section.
     */
    fun scrubTo(to: Float, haptics: HapticFeedback) {
        val from = scrubFrom ?: return
        val reader = reader ?: return
        handle = to.coerceIn(0f, 1f)
        val target = progress.at(handle, from)
        val section = progress.sectionOf(target)
        if (section != scrubbing) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        scrubbing = section
        val book = reader.book ?: return
        when {
            scrubJumped -> reader.restore(Locators.locate(book, target))
            target != first -> scrubJumped = reader.jumpTo(target)
        }
    }

    /** Ends a drag. The handle stays where the finger left it until the screen moves some other way. */
    fun endScrub() {
        scrubFrom = null
        scrubbing = -1
    }

    private companion object {
        /** Scrolling back this far brings the chrome back: a line or two of rereading doesn't. */
        const val SHOW_AFTER_DP = 64

        /** Scrolling on this far hides it. */
        const val HIDE_AFTER_DP = 16
    }
}
