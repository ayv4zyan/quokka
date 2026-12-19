package app.quokka.reader.chrome

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.quokka.engine.position.Position
import app.quokka.pace.PaceStore
import app.quokka.pace.Rates
import app.quokka.reader.ReaderView
import app.quokka.reader.viewport.Viewport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * The chrome around the text: whether it shows, how much of it is on screen, what it says about
 * the reader's place, and the scrubber's drag. It follows the [reader] view through its listener,
 * and moves in [scope], the composition's. Main thread.
 */
@Stable
class ChromeState(internal val progress: Progress, density: Float, private val scope: CoroutineScope, initiallyHidden: Boolean) {
    private val visibility = ChromeVisibility(showAfter = (SHOW_AFTER_DP * density).roundToInt(), hideAfter = (HIDE_AFTER_DP * density).roundToInt()).apply {
        range = (RANGE_DP * density).roundToInt()
        if (initiallyHidden) hide()
        revealed = 0f
    }

    internal var pace: PaceStore.Record? = null
    private val defaults = Rates()
    internal val rates get() = pace?.value?.rates ?: defaults

    var reader: ReaderView? = null
        set(value) {
            field = value
            value?.statusBarShown = statusBar
        }

    /** Where the chrome comes to rest: shown or hidden. */
    var shown by mutableStateOf(visibility.shown)
        private set

    /**
     * How much of the chrome is on screen, from 0, hidden, to 1, shown. It follows the reader's
     * scroll pixel for pixel, and moves on by itself to where [shown] says once the scroll stops.
     */
    var revealed by mutableFloatStateOf(visibility.revealed)
        private set

    /**
     * How much of the status bar shows. When opening with controls, it stays while the rest of
     * the chrome first comes in, and follows the chrome from then on.
     */
    val statusBar get() = if (arrived) revealed else 1f

    /** Whether the chrome has come in once since the book opened, or the reader scrolled before it had. */
    private var arrived by mutableStateOf(initiallyHidden)

    /** The chrome moving by itself to rest, at [settlingTo]. */
    private var settling: Job? = null
    private var settlingTo = 1f

    /** Whether the reader's place is known: the book has been laid out. The chrome waits for it rather than show a wrong place. */
    var ready by mutableStateOf(false)
        private set

    /** The section of [sections] that holds the reader's line. */
    var section by mutableIntStateOf(0)
        private set

    /** The reading time from the reader's line to the end of the section, and to the end of the book. */
    var minutesLeft by mutableIntStateOf(0)
        private set
    var minutesLeftInBook by mutableIntStateOf(0)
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

    /** Where each section starts on the handle's track while the reader drags it, from [Progress.marks]; empty otherwise. */
    var marks by mutableStateOf(NO_MARKS)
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
            sync()
            settle()
        }

    /** Whether back hides the chrome: it shows and isn't [pinned]. */
    val hideable get() = shown && !pinned

    val sections get() = progress.contents.sections

    /** Whether each of [sections] begins one of the book's parts. */
    val parts get() = progress.parts

    /** The screen moved while the chrome was hidden; its place is read again when the chrome shows. */
    private var stale = false

    /** The place on screen when it last changed. */
    private var place: Place? = null
    private var first: Position? = null

    /** The screen a drag started from, which sets how words map to the handle for the whole drag. */
    private var scrubFrom: Place? = null
    private var scrubJumped = false
    private var scrubOrigin: Viewport.Anchor? = null
    var scrubStart by mutableFloatStateOf(0f)
        private set

    /** The reader's finger or fling moved the text: the chrome slides with it, taking over from any move of its own. */
    fun scrolled(requested: Int, moved: Int) {
        settling?.cancel()
        arrived = true
        visibility.scrolled(requested, moved)
        if (pinned) visibility.revealed = 1f
        revealed = visibility.revealed
        reader?.statusBarShown = statusBar
        sync()
    }

    /** The reader's scroll stopped: the chrome moves on to rest from wherever the scroll left it. */
    fun scrollEnded() = settle()

    fun tapped() {
        visibility.tapped()
        sync()
        settle()
    }

    fun restoreVisibility(hidden: Boolean) {
        visibility.show(!hidden)
        sync()
        settle()
    }

    fun hide() = restoreVisibility(hidden = true)

    /** The bar, the part of the chrome that moves farthest, is [height] pixels tall: scrolling that far slides it all the way. */
    fun barMeasured(height: Int) {
        visibility.range = height
    }

    /** Whether any of the chrome can be seen, or is coming. */
    private val onScreen get() = shown || revealed > 0f

    private fun sync() {
        val visible = visibility.shown || pinned
        if (visible && !shown) backProgress = 0f
        shown = visible
        if (!shown) reader?.coveredBottom = 0
        if (onScreen && stale) moved()
    }

    /** Moves the chrome from where it is to where [shown] says, unless the book isn't laid out yet. */
    private fun settle() {
        if (!ready) return
        val target = if (shown) 1f else 0f
        if (settling?.isActive == true && settlingTo == target) return
        settling?.cancel()
        if (revealed == target) {
            arrived = true
            reader?.statusBarShown = statusBar
            return
        }
        settlingTo = target
        settling = scope.launch {
            animate(revealed, target, animationSpec = SETTLE) { value, _ ->
                visibility.revealed = value
                revealed = value
                reader?.statusBarShown = statusBar
            }
            arrived = true
            reader?.statusBarShown = statusBar
        }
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
        if (ready && !onScreen && scrubbing < 0) {
            stale = true
            return
        }
        stale = false
        val shown = reader?.shown() ?: return
        val place = progress.of(shown.first, shown.next)
        this.place = place
        first = shown.first
        section = place.section
        val current = rates
        minutesLeft = current.chapterMinutes(place, section == sections.lastIndex)
        minutesLeftInBook = current.book.minutes(place.wordsLeftInBook)
        finished = shown.finished
        if (scrubbing < 0) handle = place.handle
        if (!ready) {
            ready = true
            settle()
        }
    }

    fun startScrub() {
        val place = place ?: return
        reader?.pace?.interrupt()
        scrubFrom = place
        scrubOrigin = reader?.scrubAnchor()
        scrubStart = handle
        scrubJumped = false
        scrubbing = place.section
        marks = progress.marks(place)
    }

    /**
     * Free dragging follows the finger exactly. In the bubble the handle points at the chosen
     * chapter's first line. Both share a single jump, so Back always returns to the original line.
     */
    fun scrubTo(to: Float, chapter: Int? = null) {
        val from = scrubFrom ?: return
        val reader = reader ?: return
        handle = if (chapter == null) to.coerceIn(0f, 1f) else marks[chapter]
        if (chapter == null && handle == scrubStart) {
            if (scrubJumped) reader.goBack(scrubOrigin)
            scrubJumped = false
            scrubbing = from.section
            return
        }
        val target = if (chapter == null) progress.at(handle, from) else progress.startOf(chapter)
        scrubbing = chapter ?: progress.sectionOf(target)
        if (target != first && reader.jumpTo(target, remember = !scrubJumped)) scrubJumped = true
    }

    /** Ends a drag. The handle stays where the finger left it until the screen moves some other way. */
    fun endScrub() {
        scrubFrom = null
        scrubOrigin = null
        scrubbing = -1
        reader?.pace?.interrupt(navigated = scrubJumped)
        marks = NO_MARKS
    }

    private companion object {
        val NO_MARKS = FloatArray(0)

        /** Scrolling back this far brings the chrome back: a line or two of rereading doesn't. */
        const val SHOW_AFTER_DP = 64

        /** Scrolling on this far hides it. */
        const val HIDE_AFTER_DP = 16

        /** How far the chrome slides until the bar is measured: about the bar's height on a phone with gesture navigation. */
        const val RANGE_DP = 108

        /** Coming to rest decelerates without a bounce, and takes longer the farther it has to go. */
        val SETTLE = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
    }
}
