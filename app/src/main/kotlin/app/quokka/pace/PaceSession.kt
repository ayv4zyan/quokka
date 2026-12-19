package app.quokka.pace

import android.os.SystemClock
import app.quokka.library.Shelf
import app.quokka.reader.ReaderView
import app.quokka.reader.chrome.ChromeState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The live observation belongs to this view only. Capture layout positions on the UI thread,
 * count on a worker, then validate the generation and current visibility before publication.
 */
internal class PaceSession(
    private val view: ReaderView,
    private val chrome: ChromeState,
    private val tracker: ReadingTracker,
    private val record: PaceStore.Record,
    private val shelf: Shelf,
    private val scope: CoroutineScope,
) {
    internal var clock: () -> Long = SystemClock::elapsedRealtime
    private var anchor: Window? = null
    private var pending: Job? = null
    private var resumed = false
    private var obstructed = false
    private var generation = 0
    private var furthest = -1
    private val active get() = resumed && !obstructed && view.hasWindowFocus() && view.pace === this
    private val hidden get() = !chrome.shown && chrome.revealed == 0f && chrome.scrubbing < 0 && !chrome.pinned
    private val restart = Runnable {
        if (active && view.isSettled) anchor = view.readingWindow(clock())
    }

    fun resume(value: Boolean) {
        resumed = value
        interrupt()
    }

    fun obstruct(value: Boolean) {
        if (obstructed == value) return
        obstructed = value
        interrupt()
    }

    fun interrupt(navigated: Boolean = false) {
        generation++
        pending?.cancel()
        anchor = null
        view.removeCallbacks(restart)
        // Scrub previews can return to the origin. Only a committed destination starts over.
        if (navigated && chrome.scrubbing < 0) {
            furthest = -1
            record.update(record.value.navigated())
        }
        if (active) view.post(restart)
    }

    /** Called once at touch down. Refresh the bottom boundary if the reader toggled the bar. */
    fun touching() {
        if (!active || !view.isSettled) return
        view.removeCallbacks(restart)
        val previous = anchor
        val now = view.readingWindow(clock())
        anchor = if (previous != null && now?.first == previous.first) now.copy(time = previous.time) else now
    }

    fun settled() {
        if (!active || !view.isSettled) {
            interrupt()
            return
        }
        val previous = anchor
        val current = view.readingWindow(clock())
        anchor = current
        if (previous == null || current == null) return
        if (previous.first == current.first) {
            anchor = previous
            return
        }
        val token = ++generation
        val high = furthest
        val eligible = hidden
        pending?.cancel()
        pending = scope.launch {
            val result = withContext(Dispatchers.Default) { tracker.resolve(previous, current, high) }
            if (token != generation || !active) return@launch
            furthest = result.high
            // Rereading changes neither the last visible answers nor the words already credited.
            val interval = result.interval ?: return@launch
            val old = record.value
            val next = old.advance(interval.words, interval.ms, interval.place, eligible && hidden && view.isSettled)
            if (!record.update(next) || next.rates == old.rates) return@launch
            // The last pixel of a drag can hide the bar after its last position calculation.
            // Invalidate that cached time even when no further movement follows.
            chrome.moved()
            if (next.rates.book != old.rates.book) shelf.published(record.id, next.rates.book)
        }
    }

    fun rememberVisible(contents: Boolean = false) {
        if (!resumed || !chrome.ready || chrome.finished || chrome.scrubbing >= 0) return
        if (!contents && (!active || !chrome.shown || chrome.revealed != 1f)) return
        val last = chrome.section == chrome.sections.lastIndex
        val chapter = if (last) null else chrome.minutesLeft
        val book = if (contents || last) chrome.minutesLeftInBook else null
        record.update(record.value.shown(chrome.section, chapter, book))
    }
}
