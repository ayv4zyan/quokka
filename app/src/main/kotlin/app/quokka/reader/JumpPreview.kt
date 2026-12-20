package app.quokka.reader

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.animation.doOnEnd
import androidx.core.graphics.withSave
import androidx.core.graphics.withTranslation
import app.quokka.reader.layout.Typography
import app.quokka.reader.viewport.Viewport
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * As Back moves the current passage aside, the passage underneath already sits at its final
 * coordinates. [other] holds the destination until commit, then the text sliding out of sight.
 */
internal class JumpPreview(private val view: View, val other: Viewport, private val fromLeft: Boolean) {
    private var progress = 0f
    private var committed = false
    private var animator: ValueAnimator? = null
    val settling get() = animator != null

    private val shadowWidth = 16f * view.resources.displayMetrics.density * if (fromLeft) -1 else 1
    private val shadow = Paint().apply {
        shader = LinearGradient(0f, 0f, shadowWidth, 0f, 0x33000000, 0, Shader.TileMode.CLAMP)
    }

    fun move(fraction: Float) {
        progress = fraction.coerceIn(0f, 1f)
        view.invalidate()
    }

    fun settle(committed: Boolean, done: () -> Unit) {
        this.committed = committed
        val target = if (committed) 1f else 0f
        if (progress == target) return done()
        animator = ValueAnimator.ofFloat(progress, target).apply {
            duration = (180 * abs(target - progress)).toLong()
            interpolator = DecelerateInterpolator()
            addUpdateListener { move(it.animatedValue as Float) }
            doOnEnd { done() }
        }
        animator?.start()
    }

    fun stop() {
        animator?.removeAllUpdateListeners()
        animator?.removeAllListeners()
        animator?.cancel()
        animator = null
    }

    inline fun draw(canvas: Canvas, live: Viewport, colors: Typography.Colors, draw: (Viewport) -> Unit) {
        val width = view.width.toFloat()
        val height = view.height.toFloat()
        val distance = (progress * width).roundToInt().toFloat()
        val edge = if (fromLeft) distance else width - distance
        canvas.withSave {
            if (fromLeft) clipRect(0f, 0f, edge, height) else clipRect(edge, 0f, width, height)
            draw(if (committed) live else other)
            translate(edge, 0f)
            shadow.alpha = (255f * ((width - distance) / abs(shadowWidth)).coerceAtMost(1f)).roundToInt()
            drawRect(minOf(0f, shadowWidth), 0f, maxOf(0f, shadowWidth), height, shadow)
        }
        canvas.withTranslation(if (fromLeft) distance else -distance, 0f) {
            clipRect(0f, 0f, width, height)
            drawColor(colors.page)
            draw(if (committed) other else live)
        }
    }
}
