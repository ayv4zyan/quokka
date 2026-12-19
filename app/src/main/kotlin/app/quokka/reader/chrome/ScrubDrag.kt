package app.quokka.reader.chrome

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * One drag, measured from the initial touch. The bubble starts at the inner edge of the
 * handle's touch target. Require a deliberate pull even if the finger landed on that edge.
 */
internal class ScrubDrag(
    distanceToBubble: Float,
    private val step: Float,
    private val lastChapter: Int,
) {
    private val enter = maxOf(distanceToBubble, step * 0.75f)
    private var anchor = 0f
    private var leftStart = false
    var atStart = false
        private set
    private var resumeHandle: Float? = null
    private var resumeDown = 0f
    private var drift = 0f
    private var edgeY: Float? = null

    /** The finger has been moving in chapter steps, so it may be far from the actual handle. */
    fun resumeAt(handle: Float, down: Float, slop: Float) {
        resumeHandle = handle
        resumeDown = down
        drift = slop
        leftStart = false
        atStart = false
    }

    /**
     * Only attract a returning finger. Use the clamped track distance so a drag past either end
     * can still come home, and keep chapter selection independent of the return marker.
     */
    fun freePosition(start: Float, down: Float, travel: Float, radius: Float): Float {
        val handle = resumeHandle
        val free = if (handle == null) {
            (start + down / travel).coerceIn(0f, 1f)
        } else {
            // Absorb the tail of the sideways gesture once. Keep only the excess so crossing
            // the threshold doesn't jump the text, and subsequent reversals respond immediately.
            if (drift > 0f) {
                val offset = down - resumeDown
                if (abs(offset) <= drift) return handle
                resumeDown += offset.sign * drift
                drift = 0f
                leftStart = abs(handle - start) * travel > radius * 2
            }
            val dy = down - resumeDown
            // Map the space remaining on each side of the finger to the corresponding end
            // of the book. A short minimum span keeps a reversal near an edge controllable.
            val above = start * travel + resumeDown
            val span = if (dy < 0f) above else travel - above
            val remaining = if (dy < 0f) handle else 1f - handle
            (handle + dy / maxOf(step, span) * remaining).coerceIn(0f, 1f)
        }
        val distance = abs(free - start) * travel
        if (distance > radius * 2) leftStart = true
        atStart = chapter == null && leftStart && distance <= radius * (if (atStart) 1.5f else 1f)
        return if (atStart) start else free
    }

    /** How far the finger has moved toward the bubble, from 0 to 1. */
    var pull = 0f
        private set

    /** Null while moving freely. */
    var chapter: Int? = null
        private set

    /** Wait at either end of the track to continue in single steps, until the book runs out. */
    fun edgeDirection(y: Float, height: Float): Int {
        val selected = chapter
        val direction = when {
            selected == null -> 0
            y <= step && selected > 0 -> -1
            y >= height - step && selected < lastChapter -> 1
            else -> 0
        }
        // A thumb can overshoot the track well into the bottom bar. Stop as soon as it
        // deliberately backs away, without requiring it to cross the whole bar again.
        val furthest = when (direction) {
            -1 -> minOf(edgeY ?: y, y)
            1 -> maxOf(edgeY ?: y, y)
            else -> null
        }
        edgeY = furthest
        return if (furthest != null && abs(furthest - y) > step / 4) 0 else direction
    }

    /** The thumb stays still while the selection advances. Resume manual steps from here. */
    fun stepAtEdge(direction: Int, down: Float): Boolean {
        val current = chapter ?: return false
        val next = current + direction
        if (next !in 0..lastChapter || next == current) return false
        chapter = next
        anchor = down
        return true
    }

    /** Returns true for one haptic tick on entering the bubble or changing chapters in it. */
    fun move(inward: Float, down: Float, displayed: Int): Boolean {
        if (lastChapter <= 0) return false
        val previous = chapter
        pull = (inward / enter).coerceIn(0f, 1f)
        if (previous == null) {
            if (pull < 1f) return false
            chapter = displayed
            anchor = down
            return true
        }
        // A little sideways drift during a vertical drag shouldn't switch back to free scrolling.
        if (pull <= 0.5f) {
            chapter = null
            return false
        }
        // Equal steps keep even chapters sharing a single pixel selectable. Leave a small
        // dead band on reversal so a finger resting on a boundary doesn't alternate chapters.
        val delta = (down - anchor) / step
        if (abs(delta) < 0.65f) return false
        val wanted = previous + delta.roundToInt()
        val next = wanted.coerceIn(0, lastChapter)
        anchor = if (next != wanted) down else anchor + (next - previous) * step
        chapter = next
        return next != previous
    }
}
