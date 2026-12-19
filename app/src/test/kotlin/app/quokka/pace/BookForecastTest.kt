package app.quokka.pace

import app.quokka.reader.chrome.Place
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A deterministic regression check for the rounded label on a long book.
 * The simulated reader finishes at a known speed. This cannot establish real reader accuracy.
 */
class BookForecastTest {
    @Test
    fun timeLeftImprovesOverFixedPaceAcrossReadingSpeeds() {
        val fixed = DoubleArray(6)
        val adaptive = DoubleArray(6)
        for (speed in listOf(120, 160, 200, 230, 260, 310, 370)) {
            repeat(20) { seed ->
                val random = Random(100 * speed + seed)
                var pace = ReadingPace().shown(0, null, Rate().minutes(80_000))
                var seconds = 0
                var above = 0
                repeat(6) { glance ->
                    val until = (glance + 1) * 300
                    while (seconds < until) {
                        val remaining = until - seconds
                        val duration = if (remaining < 16) remaining else random.nextInt(8, minOf(remaining - 7, 26))
                        seconds += duration
                        // Readers move the top line a little ahead of or behind the words they read.
                        val offset = if (seconds == until) 0 else random.nextInt(-6, 7)
                        val next = (seconds * speed / 60.0).roundToInt() + offset
                        val place = Place(next / 5000, 5000 - next % 5000, 80_000 - next, next, 0)
                        pace = pace.advance(next - above, duration * 1000, place, hidden = true)
                        above = next
                    }
                    val left = 80_000 - above
                    val truth = left.toDouble() / speed
                    val shown = pace.rates.book.minutes(left)
                    fixed[glance] += abs(Rate().minutes(left) - truth)
                    adaptive[glance] += abs(shown - truth)
                    pace = pace.shown(-1, null, shown)
                }
            }
        }
        // Measure the agreed checkpoints at five, fifteen and thirty minutes.
        fun error(values: DoubleArray) = values[0] + values[2] + values[5]
        assertTrue(adaptive[0] <= fixed[0])
        assertTrue(adaptive[2] <= 0.90 * fixed[2])
        assertTrue(adaptive[5] <= 0.80 * fixed[5])
        assertTrue(error(adaptive) <= 0.80 * error(fixed))
    }
}
