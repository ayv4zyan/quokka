package app.quokka.reader.chrome

import android.os.CancellationSignal
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsAnimationControlListenerCompat
import androidx.core.view.WindowInsetsAnimationControllerCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlin.math.roundToInt

/**
 * Moves the status bar with the chrome, frame by frame: it slides up out of sight as far as the
 * chrome has gone, and comes to rest shown or hidden with it. The system's own show and hide
 * would start their animation only once the chrome came to rest.
 */
internal class StatusBarMotion(private val controller: WindowInsetsControllerCompat) {
    /** The status bar's place, handed over by the system, while the chrome is between shown and hidden. */
    private var control: WindowInsetsAnimationControllerCompat? = null

    /** Takes back a request for the status bar's place that the system hasn't answered yet. */
    private var pending: CancellationSignal? = null

    /**
     * The system took the status bar back, as it does when the reader pulls it down with a swipe:
     * it stays the system's until the chrome comes to rest.
     */
    private var refused = false

    /** How much of the status bar shows, from 0 to 1. */
    private var revealed = 1f

    /** Shows [revealed] of the status bar, from 0, hidden, to 1, shown. */
    fun follow(revealed: Float) {
        this.revealed = revealed
        if (revealed <= 0f || revealed >= 1f) {
            rest(shown = revealed >= 1f)
            return
        }
        val control = control
        when {
            control != null -> place(control)
            pending == null && !refused -> request()
        }
    }

    /** The reader leaves the book: the status bar comes back. */
    fun release() = rest(shown = true)

    private fun request() {
        val signal = CancellationSignal()
        pending = signal
        controller.controlWindowInsetsAnimation(
            WindowInsetsCompat.Type.statusBars(),
            -1,
            null,
            signal,
            object : WindowInsetsAnimationControlListenerCompat {
                override fun onReady(controller: WindowInsetsAnimationControllerCompat, types: Int) {
                    if (pending !== signal) return
                    pending = null
                    control = controller
                    place(controller)
                }

                override fun onFinished(controller: WindowInsetsAnimationControllerCompat) {
                    if (control === controller) control = null
                }

                override fun onCancelled(controller: WindowInsetsAnimationControllerCompat?) {
                    if (pending !== signal && (controller == null || control !== controller)) return
                    pending = null
                    control = null
                    refused = true
                }
            },
        )
    }

    private fun place(control: WindowInsetsAnimationControllerCompat) {
        if (!control.isReady) return
        val hidden = control.hiddenStateInsets.top
        val shown = control.shownStateInsets.top
        control.setInsetsAndAlpha(Insets.of(0, (hidden + (shown - hidden) * revealed).roundToInt(), 0, 0), 1f, revealed)
    }

    private fun rest(shown: Boolean) {
        val control = control
        val pending = pending
        this.control = null
        this.pending = null
        refused = false
        if (control != null && control.isReady) {
            control.finish(shown)
        } else {
            pending?.cancel()
            if (shown) controller.show(WindowInsetsCompat.Type.statusBars()) else controller.hide(WindowInsetsCompat.Type.statusBars())
        }
    }
}
