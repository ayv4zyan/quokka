package app.quokka.reader.chrome

/**
 * Whether the chrome shows, decided by what the reader does, like Chrome and X: it hides when
 * they scroll on toward the end, and comes back when they scroll back a little, tap the text, or
 * reach either end of the book. A book opens with it shown.
 */
class ChromeVisibility(
    /** Pixels of scrolling back toward the start that bring the chrome back. */
    private val showAfter: Int,
    /** Pixels of scrolling on toward the end that hide it. */
    private val hideAfter: Int,
) {
    var shown = true
        private set

    /** Pixels scrolled since the direction last changed: positive toward the end, negative toward the start. */
    private var travel = 0

    /** The reader scrolled by [requested] pixels, positive toward the end, and the book moved [moved] of them. */
    fun scrolled(requested: Int, moved: Int) {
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

    private fun show(shown: Boolean) {
        this.shown = shown
        travel = 0
    }
}
