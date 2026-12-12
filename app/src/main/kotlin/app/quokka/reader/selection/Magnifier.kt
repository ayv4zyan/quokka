package app.quokka.reader.selection

import android.animation.ValueAnimator
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.graphics.drawable.Drawable
import android.view.Choreographer
import android.view.View
import android.view.animation.PathInterpolator
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The lens above the finger while it moves an end of the selection, showing the text under it
 * larger. It is drawn here rather than by Android's magnifier so it moves like the rest of the
 * reader: it glides from line to line instead of jumping, and fades in and out instead of flashing.
 *
 * The view draws its text through [drawContent]. While the lens shows, that drawing is kept in a
 * render node that the lens draws again, scaled, in the window's overlay above everything else. The
 * glyphs are drawn at the lens's scale, not enlarged from pixels, so they stay sharp.
 */
internal class Magnifier(private val view: View) {
    private val density = view.resources.displayMetrics.density
    private val lensWidth = (100 * density).roundToInt()
    private val lensHeight = (48 * density).roundToInt()
    private val zoom = 1.25f
    /** From the middle of the line being magnified up to the middle of the lens, clear of the finger. */
    private val lift = 42 * density

    private val lensRadius = 12 * density
    private val borderWidth = 1f * density
    private val shadowOffsetY = 4 * density
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = borderWidth
    }
    private val liftShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        maskFilter = BlurMaskFilter(12 * density, BlurMaskFilter.Blur.NORMAL)
    }
    private val contactShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        maskFilter = BlurMaskFilter(3 * density, BlurMaskFilter.Blur.NORMAL)
    }

    private val content = RenderNode("magnifier content")
    private val lens = RenderNode("magnifier").apply {
        setPosition(0, 0, lensWidth, lensHeight)
        setOutline(
            Outline().apply {
                setRoundRect(0, 0, lensWidth, lensHeight, lensRadius)
                // Opaque, so it clips cleanly to the rounded lens shape.
                alpha = 1f
            },
        )
        setClipToOutline(true)
        setPivotX(lensWidth / 2f)
        // It grows out of the line it magnifies, below it.
        setPivotY(lensHeight.toFloat())
    }

    /** The view whose overlay holds the lens while any of it shows. */
    private var host: View? = null
    private val viewAt = IntArray(2)
    private val hostAt = IntArray(2)

    private val drawable = object : Drawable() {
        override fun draw(canvas: Canvas) = drawLens(canvas)
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** Whether the lens is wanted: true from [show] until [dismiss], while it may still be fading in. */
    private var shown = false
    private var background = 0

    /** Where the lens is going, and where it is, as the point it magnifies in the view. */
    private var targetX = 0f
    private var targetY = 0f
    private val x = Spring(omega = 60f)
    private val y = Spring(omega = 40f)

    /** 0 hidden, 1 fully shown. */
    private var visibility = 0f
    private var fade: ValueAnimator? = null

    private val choreographer = Choreographer.getInstance()
    private val frame = Choreographer.FrameCallback { step(it) }
    private var ticking = false
    private var lastFrame = 0L

    /** Draws the view's text with [draw]; while the lens shows, through the render node it magnifies. */
    fun drawContent(canvas: Canvas, draw: (Canvas) -> Unit) {
        if (!shown || !canvas.isHardwareAccelerated) {
            draw(canvas)
            return
        }
        content.setPosition(0, 0, view.width, view.height)
        val recording = content.beginRecording()
        try {
            draw(recording)
        } finally {
            content.endRecording()
        }
        canvas.drawRenderNode(content)
    }

    /** Shows the text around ([x], [y]) in the view, gliding there when already showing. [background] fills behind it. */
    fun show(x: Float, y: Float, background: Int) {
        this.background = background
        targetX = x
        targetY = y
        if (!shown) {
            shown = true
            // A new drag: the lens appears where the finger is, never flying in from the last one.
            this.x.snap(x)
            this.y.snap(y)
            attach()
            fadeTo(1f)
            // The next frame records the text the lens shows.
            view.invalidate()
        }
        tick()
    }

    fun dismiss() {
        if (!shown) return
        shown = false
        fadeTo(0f)
    }

    private fun attach() {
        if (host != null) return
        val root = view.rootView
        host = root
        drawable.setBounds(0, 0, root.width, root.height)
        root.overlay.add(drawable)
    }

    private fun detach() {
        choreographer.removeFrameCallback(frame)
        ticking = false
        host?.overlay?.remove(drawable)
        host = null
        content.discardDisplayList()
        lens.discardDisplayList()
    }

    private fun fadeTo(target: Float) {
        fade?.cancel()
        val appearing = target > visibility
        fade = ValueAnimator.ofFloat(visibility, target).apply {
            duration = if (appearing) 150 else 120
            interpolator = if (appearing) emphasizedDecelerate else emphasizedAccelerate
            addUpdateListener {
                visibility = it.animatedValue as Float
                drawable.invalidateSelf()
                if (visibility == 0f && !shown) detach()
            }
            start()
        }
    }

    private fun tick() {
        if (ticking) return
        ticking = true
        lastFrame = 0L
        choreographer.postFrameCallback(frame)
    }

    private fun step(frameTime: Long) {
        ticking = false
        val dt = if (lastFrame == 0L) 1 / 60f else ((frameTime - lastFrame) / 1e9f).coerceIn(0f, 1 / 20f)
        lastFrame = frameTime
        val settled = if (ValueAnimator.areAnimatorsEnabled()) {
            x.step(targetX, dt) and y.step(targetY, dt)
        } else {
            x.snap(targetX)
            y.snap(targetY)
            true
        }
        drawable.invalidateSelf()
        if (!settled && host != null) {
            ticking = true
            choreographer.postFrameCallback(frame)
        }
    }

    private fun drawLens(canvas: Canvas) {
        val host = host ?: return
        if (!canvas.isHardwareAccelerated || visibility == 0f) return
        view.getLocationInWindow(viewAt)
        host.getLocationInWindow(hostAt)
        val frame = lensFrame(
            x = x.value,
            y = y.value,
            viewLeft = (viewAt[0] - hostAt[0]).toFloat(),
            viewTop = (viewAt[1] - hostAt[1]).toFloat(),
            viewWidth = view.width,
            areaWidth = host.width,
            areaHeight = host.height,
            width = lensWidth,
            height = lensHeight,
            zoom = zoom,
            lift = lift,
        )
        val scale = 0.9f + 0.1f * visibility
        lens.setTranslationX(frame.left)
        lens.setTranslationY(frame.top)
        lens.setAlpha(visibility)
        lens.setScaleX(scale)
        lens.setScaleY(scale)
        val luma = (Color.red(background) * 299 + Color.green(background) * 587 + Color.blue(background) * 114) / 1000
        val dark = luma < 128
        val recording = lens.beginRecording()
        try {
            recording.drawColor(background)
            recording.save()
            recording.translate(lensWidth / 2f, lensHeight / 2f)
            recording.scale(zoom, zoom)
            recording.translate(-frame.contentX, -frame.contentY)
            recording.drawRenderNode(content)
            recording.restore()
            // A crisp rim around the lens so its edge stays clear over both light and dark text.
            borderPaint.color = if (dark) DARK_BORDER else LIGHT_BORDER
            val inset = borderWidth / 2f
            recording.drawRoundRect(inset, inset, lensWidth - inset, lensHeight - inset, lensRadius - inset, lensRadius - inset, borderPaint)
        } finally {
            lens.endRecording()
        }
        // Soft lift + tight contact shadow behind the lens, matching the floating action bar.
        canvas.save()
        canvas.translate(frame.left, frame.top)
        canvas.scale(scale, scale, lensWidth / 2f, lensHeight.toFloat())
        liftShadowPaint.alpha = ((if (dark) DARK_LIFT_ALPHA else LIGHT_LIFT_ALPHA) * visibility).roundToInt()
        canvas.drawRoundRect(0f, shadowOffsetY, lensWidth.toFloat(), lensHeight + shadowOffsetY, lensRadius, lensRadius, liftShadowPaint)
        contactShadowPaint.alpha = ((if (dark) DARK_CONTACT_ALPHA else LIGHT_CONTACT_ALPHA) * visibility).roundToInt()
        canvas.drawRoundRect(0f, density, lensWidth.toFloat(), lensHeight + density, lensRadius, lensRadius, contactShadowPaint)
        canvas.restore()
        canvas.drawRenderNode(lens)
    }

    private companion object {
        val emphasizedDecelerate = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
        val emphasizedAccelerate = PathInterpolator(0.3f, 0f, 0.8f, 0.15f)
        const val LIGHT_BORDER = 0x33000000
        const val DARK_BORDER = 0x4DFFFFFF
        const val LIGHT_LIFT_ALPHA = 48
        const val LIGHT_CONTACT_ALPHA = 32
        const val DARK_LIFT_ALPHA = 140
        const val DARK_CONTACT_ALPHA = 110
    }
}

/**
 * Where the lens goes in the overlay, and which point of the view it centers on, while it magnifies
 * ([x], [y]) in a view at [viewLeft], [viewTop]. The lens sits [lift] above that point, inside the
 * overlay's [areaWidth] by [areaHeight]; what it shows stays inside the view's width, so near an edge
 * the point moves off center in the lens instead of the lens showing past the text.
 */
internal fun lensFrame(
    x: Float,
    y: Float,
    viewLeft: Float,
    viewTop: Float,
    viewWidth: Int,
    areaWidth: Int,
    areaHeight: Int,
    width: Int,
    height: Int,
    zoom: Float,
    lift: Float,
): LensFrame {
    val left = (viewLeft + x - width / 2f).coerceIn(0f, max(0f, (areaWidth - width).toFloat()))
    val top = (viewTop + y - lift - height / 2f).coerceIn(0f, max(0f, (areaHeight - height).toFloat()))
    val half = width / zoom / 2f
    val contentX = if (viewWidth >= 2 * half) x.coerceIn(half, viewWidth - half) else viewWidth / 2f
    return LensFrame(left, top, contentX, y)
}

/** The lens's top-left corner in the overlay, and the point of the view at its middle. */
internal data class LensFrame(val left: Float, val top: Float, val contentX: Float, val contentY: Float)

/**
 * A critically damped spring in pixels: it closes on its target as fast as it can without
 * overshooting, and a target that jumps is reached smoothly rather than at once. [omega] is how
 * stiff it is, per second.
 */
internal class Spring(private val omega: Float) {
    var value = 0f
        private set
    var velocity = 0f
        private set

    fun snap(to: Float) {
        value = to
        velocity = 0f
    }

    /** Moves [dt] seconds toward [target], exactly however long the step. Returns whether it arrived. */
    fun step(target: Float, dt: Float): Boolean {
        val offset = value - target
        val a = velocity + omega * offset
        val decay = exp(-omega * dt)
        val next = (offset + a * dt) * decay
        velocity = (velocity - omega * a * dt) * decay
        value = target + next
        if (abs(next) < 0.25f && abs(velocity) < 4f) {
            snap(target)
            return true
        }
        return false
    }
}
