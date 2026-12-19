package app.quokka.reader.chrome

/**
 * Whether the chrome shows, decided by what the reader does, like Chrome and X: it hides when
 * they scroll on toward the end, and comes back when they scroll back a little, tap the text, or
 * reach either end of the book. Choosing a book shows it. Automatic resume keeps its previous state.
 *
 * While the reader scrolls, the chrome slides with the text, pixel for pixel, so it answers the
 * first pixel of a scroll instead of jumping once a threshold is passed. When the scrolling stops,
 * it comes to rest where [shown] says.
 */
class ChromeVisibility(
    /** Pixels of scrolling back toward the start that bring the chrome back. */
    private val showAfter: Int,
    /** Pixels of scrolling on toward the end that hide it. */
    private val hideAfter: Int,
) {
    /** Where the chrome comes to rest once the scrolling stops. */
    var shown = true
        private set

    /** How much of the chrome is on screen, from 0, hidden, to 1, shown. */
    var revealed = 1f
        set(value) {
            field = value.coerceIn(0f, 1f)
        }

    /** The pixels of scrolling that slide the chrome all the way between hidden and shown: the bar's height. */
    var range = 1
        set(value) {
            field = value.coerceAtLeast(1)
        }

    /** Pixels scrolled since the direction last changed: positive toward the end, negative toward the start. */
    private var travel = 0

    /** The reader scrolled by [requested] pixels, positive toward the end, and the book moved [moved] of them. */
    fun scrolled(requested: Int, moved: Int) {
        revealed -= moved.toFloat() / range
        if (moved != requested) {
            // The book ran into its start or its end.
            show(true)
            return
        }
        if (travel != 0 && (moved > 0) != (travel > 0)) travel = 0
        travel += moved
        if (travel >= hideAfter) show(false) else if (travel <= -showAfter) show(true)
    }

    fun tapped() = show(!shown)

    fun hide() = show(false)

    fun show(shown: Boolean) {
        this.shown = shown
        travel = 0
    }
}
