package app.quokka.pace

import app.quokka.engine.model.InlineFormula
import app.quokka.engine.model.Paragraph
import app.quokka.engine.model.StyledText
import app.quokka.engine.position.Position
import app.quokka.engine.position.ReadingStream
import app.quokka.reader.chrome.Place
import app.quokka.reader.chrome.Progress

internal data class Window(val first: Position, val end: Position?, val time: Long)

/** Accept only text that could have been read on the previous screen. Called off the UI thread. */
internal class ReadingTracker(private val stream: ReadingStream, private val progress: Progress) {
    data class Interval(val words: Int, val ms: Int, val place: Place)

    /** Return a new high-water mark with the observation. Only a still-current result may commit it. */
    data class Result(val high: Int, val interval: Interval?)

    fun resolve(from: Window, to: Window, high: Int = -1): Result {
        val start = progress.of(from.first, from.end)
        val next = progress.of(to.first, to.end)
        val count = next.above - start.above
        val elapsed = to.time - from.time
        val limit = start.wordsLeftInBook - start.below
        val credible = start.above >= high && count in 1..limit && elapsed in 1..MAX_GAP_MS.toLong() &&
            plausiblePace(count, elapsed) && prose(from.first, to.first)
        val interval = if (credible) Interval(count, elapsed.toInt(), next) else null
        return Result(maxOf(high, start.above, next.above), interval)
    }

    private fun prose(start: Position, end: Position): Boolean {
        for (i in stream.indexAtOrAfter(start)..stream.indexAtOrAfter(end)) {
            val block = stream.block(i) as? Paragraph ?: return false
            if (StyledText.OBJECT_REPLACEMENT in block.text.text || block.text.spans.any { it.style is InlineFormula }) return false
        }
        return true
    }
}
