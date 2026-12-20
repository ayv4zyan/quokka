package app.quokka.reader.pictures

import android.app.Activity
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.splineBasedDecay
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * [open] fullscreen on black: it grows from its place in the text to rest on the screen, a
 * picture fitted and a drawing as wide as the screen, and shrinks back there when it closes.
 * Pinch or double-tap zooms it, a drag pans it, and while it isn't zoomed, a swipe up or down
 * takes it away, the black fading as it follows the finger. A tap or back closes it, and then
 * [onClosed] runs; a back gesture shrinks it toward the text as it goes. A picture that is a
 * drawing (SVG) is drawn from its vectors, sharp at any zoom.
 */
/** The page around an open drawing, as a share of its shorter side. */
private const val PAPER_MARGIN = 0.25f

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun PictureViewer(open: OpenPicture, onClosed: () -> Unit) {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val scope = rememberCoroutineScope()
    // A picture's copy in the text shows at once; its own pixels replace it when they are decoded.
    val pixels = open.content as? Viewable.Pixels
    val textCopy = remember(open) { pixels?.picture?.bitmap?.asImageBitmap() }
    val full by produceState<ImageBitmap?>(null, open) {
        if (pixels != null && !pixels.picture.vector) value = withContext(Dispatchers.IO) { pixels.picture.decodeFull()?.asImageBitmap() }
    }
    val drawing by produceState<android.graphics.Picture?>(null, open) {
        if (pixels != null && pixels.picture.vector) value = withContext(Dispatchers.IO) { pixels.picture.drawing() }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val window = Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
        val insets = WindowInsets.safeDrawing
        val safe = Rect(
            insets.getLeft(density, layoutDirection).toFloat(),
            insets.getTop(density).toFloat(),
            window.width - insets.getRight(density, layoutDirection),
            window.height - insets.getBottom(density),
        )
        val viewer = remember(open, window) { Viewer(open, safe, density) }
        val onBlack by remember(viewer) { derivedStateOf { viewer.lifted > 0.5f } }
        LightBars(onBlack)

        DisposableEffect(open) {
            onDispose { (open.content as? Viewable.Pixels)?.picture?.open = false }
        }
        LaunchedEffect(viewer) { viewer.startLift(this) }
        // The picture shrinks toward its place in the text as a back gesture goes, and lands there when it lets go.
        PredictiveBackHandler { progress ->
            try {
                progress.collect { viewer.followBack(it.progress) }
                viewer.close(onClosed)
            } catch (e: CancellationException) {
                viewer.cancelBack(scope)
                throw e
            }
        }

        Canvas(
            Modifier
                .fillMaxSize()
                .semantics {
                    testTagsAsResourceId = true
                    role = Role.Image
                    if (open.alt.isNotBlank()) contentDescription = open.alt
                }
                .testTag("picture-viewer")
                .pointerInput(viewer) {
                    detectTapGestures(
                        onDoubleTap = { viewer.startToggleZoom(scope, it) },
                        onTap = { scope.launch { viewer.close(onClosed) } },
                    )
                }
                .pointerInput(viewer) { coroutineScope { viewer.follow(this@pointerInput, this) { scope.launch { viewer.close(onClosed) } } } },
        ) {
            drawRect(Color.Black, alpha = viewer.backdrop)
            val bounds = viewer.bounds
            when (val content = open.content) {
                is Viewable.Pixels -> {
                    // A picture with see-through parts lifts off with what it stands on; a drawing, which
                    // ends where its lines do, with some of its page around it, as a table does.
                    content.picture.ground?.let { ground ->
                        val margin = if (content.picture.vector) min(bounds.width, bounds.height) * PAPER_MARGIN else 0f
                        drawRect(Color(ground), Offset(bounds.left - margin, bounds.top - margin), Size(bounds.width + 2 * margin, bounds.height + 2 * margin))
                    }
                    val vector = drawing
                    if (vector != null) {
                        if (vector.width <= 0 || vector.height <= 0) return@Canvas
                        withTransform({
                            translate(bounds.left, bounds.top)
                            scale(bounds.width / vector.width, bounds.height / vector.height, pivot = Offset.Zero)
                        }) {
                            drawIntoCanvas { it.nativeCanvas.drawPicture(vector) }
                        }
                        return@Canvas
                    }
                    val image = full ?: textCopy ?: return@Canvas
                    if (image.width <= 0 || image.height <= 0) return@Canvas
                    withTransform({
                        translate(bounds.left, bounds.top)
                        scale(bounds.width / image.width, bounds.height / image.height, pivot = Offset.Zero)
                    }) {
                        drawImage(image)
                    }
                }
                is Viewable.Drawing -> {
                    if (content.drawing.width <= 0 || content.drawing.height <= 0) return@Canvas
                    withTransform({
                        translate(bounds.left, bounds.top)
                        scale(bounds.width / content.drawing.width, bounds.height / content.drawing.height, pivot = Offset.Zero)
                    }) {
                        drawIntoCanvas { it.nativeCanvas.drawPicture(content.drawing) }
                    }
                }
            }
        }
    }
}

/** The status and navigation bars draw light while [onBlack], and as before otherwise. */
@Composable
private fun LightBars(onBlack: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, onBlack) {
        val window = (view.context as? Activity)?.window
        if (!onBlack || window == null) return@DisposableEffect onDispose { }
        val bars = WindowCompat.getInsetsController(window, view)
        val status = bars.isAppearanceLightStatusBars
        val navigation = bars.isAppearanceLightNavigationBars
        bars.isAppearanceLightStatusBars = false
        bars.isAppearanceLightNavigationBars = false
        onDispose {
            bars.isAppearanceLightStatusBars = status
            bars.isAppearanceLightNavigationBars = navigation
        }
    }
}

/**
 * Where an open picture is and how it moves. The picture is [fitted] in the [safe] part of the
 * screen, then zoomed [scale] times around its middle moved by [pan]; while fitted, [drag] is
 * how far a swipe took it. [lifted] goes from 0, in its place in the text, to 1, fullscreen.
 * It comes to rest at [rest] times fitted: fitted for a picture, as wide as the screen for a
 * drawing.
 */
@Stable
private class Viewer(private val open: OpenPicture, private val safe: Rect, density: Density) {
    private val aspect = open.content.aspect

    /** Where the text shows it: a drawing, laid out anew, sits inside the place the text gives it. */
    private val from = open.from.let { place ->
        val width = min(place.width(), place.height() * aspect)
        val height = width / aspect
        Rect(Offset(place.centerX() - width / 2, place.centerY() - height / 2), Size(width, height))
    }
    private val fitted: Rect
    private val decay = splineBasedDecay<Float>(density)
    private val dismissDistance = with(density) { DISMISS_DISTANCE.toPx() }
    private val dismissSpeed = with(density) { DISMISS_SPEED.toPx() }

    /** Zoom that fills the screen across the picture's other side: a tall map's width, a panorama's height. */
    private val fill: Float

    /** Pictures zoom generously: past filling the screen, and to several times their own pixels. */
    private val maxScale: Float

    var lifted by mutableFloatStateOf(0f)
        private set
    private var scale by mutableFloatStateOf(1f)
    private var pan by mutableStateOf(Offset.Zero)
    private var drag by mutableStateOf(Offset.Zero)
    private var closing = false

    /** The running animation of zoom, pan or drag; a finger stops it. */
    private var motion: Job? = null

    /** The running open/cancel-back lift animation; backing out or closing stops it. */
    private var liftJob: Job? = null

    /** The zoom a double tap goes to. */
    private val closeUp: Float
    private val rest: Float
    private val restPan: Offset

    init {
        val width = min(safe.width, safe.height * aspect)
        val height = width / aspect
        fitted = Rect(Offset(safe.center.x - width / 2, safe.center.y - height / 2), Size(width, height))
        fill = max(safe.width / width, safe.height / height)
        when (val content = open.content) {
            is Viewable.Pixels -> {
                rest = 1f
                restPan = Offset.Zero
                maxScale = maxOf(MIN_MAX_SCALE, fill * 2, content.picture.pixelWidth / width * 3)
                // A long picture fills the screen across its other side; a drawing, a formula as often as not, comes closer like a page.
                closeUp = min(maxScale, if (fill > 1.5f && !content.picture.vector) fill else DOUBLE_TAP_SCALE)
            }
            is Viewable.Drawing -> {
                // Across the screen, from the top: a long table reads from its first row.
                rest = safe.width / width
                restPan = bound(Offset(0f, safe.top + height * rest / 2 - fitted.center.y), rest)
                // At reading size the drawing is as wide as it was laid out.
                val reading = content.drawing.width / width
                maxScale = maxOf(MIN_MAX_SCALE, reading * 3, rest * 2)
                closeUp = maxOf(reading, rest * 1.5f)
            }
        }
        scale = rest
        pan = restPan
    }

    /** Where the picture is drawn now. */
    val bounds: Rect
        get() {
            val size = fitted.size * scale
            val zoomed = Rect(Offset(fitted.center.x + pan.x + drag.x - size.width / 2, fitted.center.y + pan.y + drag.y - size.height / 2), size)
            return lerp(from, zoomed, lifted)
        }

    /** How dark the screen is behind the picture: black once lifted, lighter as a swipe takes it away. */
    val backdrop: Float
        get() = lifted * (1 - min(1f, abs(drag.y) / (safe.height * 0.45f)) * 0.9f)

    private val zoomed get() = scale > 1.01f

    fun startLift(scope: CoroutineScope) {
        liftJob?.cancel()
        liftJob = scope.launch {
            // The copy is on screen over the text before the text lets the picture go, so it never blinks.
            withFrameNanos { }
            (open.content as? Viewable.Pixels)?.picture?.open = true
            animate(0f, 1f, animationSpec = tween(LIFT_MILLIS, easing = FastOutSlowInEasing)) { value, _ -> lifted = value }
        }
    }

    /** A back gesture has come [progress] of the way, from 0 to 1: the picture shrinks toward the text as far. */
    fun followBack(progress: Float) {
        if (closing) return
        liftJob?.cancel()
        motion?.cancel()
        lifted = 1f - progress * BACK_TRAVEL
    }

    /** The reader changed their mind: the picture goes back to rest. */
    fun cancelBack(scope: CoroutineScope) {
        if (closing) return
        liftJob?.cancel()
        liftJob = scope.launch {
            animate(lifted, 1f, animationSpec = tween(ZOOM_MILLIS, easing = FastOutSlowInEasing)) { value, _ -> lifted = value }
        }
    }

    /** Shrinks the picture back into its place in the text, from wherever it is now. */
    suspend fun close(onClosed: () -> Unit) {
        if (closing) return
        closing = true
        liftJob?.cancel()
        motion?.cancel()
        animate(lifted, 0f, animationSpec = tween(LIFT_MILLIS, easing = FastOutSlowInEasing)) { value, _ -> lifted = value }
        // The text draws the picture again under the copy before the copy goes.
        (open.content as? Viewable.Pixels)?.picture?.open = false
        repeat(LANDING_FRAMES) { withFrameNanos { } }
        onClosed()
    }

    /** A double tap zooms in around the tapped point, to fill the screen or to reading size, or back out to rest. */
    fun startToggleZoom(scope: CoroutineScope, at: Offset) {
        if (closing) return
        motion?.cancel()
        motion = scope.launch {
            if (scale > rest * 1.01f) {
                animateTo(rest, restPan)
                return@launch
            }
            // The point under the finger stays there as the picture grows.
            val point = (at - fitted.center - pan) / scale
            animateTo(closeUp, bound(at - fitted.center - point * closeUp, closeUp))
        }
    }

    /**
     * Follows fingers until each lifts: two pinch and pan, one pans a zoomed picture, and one
     * swipes a fitted picture away, which [onDismiss] completes.
     */
    suspend fun follow(input: PointerInputScope, scope: CoroutineScope, onDismiss: () -> Unit) = input.awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (closing) return@awaitEachGesture
        motion?.cancel()
        val velocity = VelocityTracker()
        velocity.addPosition(down.uptimeMillis, down.position)
        var mode = Mode.UNDECIDED
        var travel = Offset.Zero
        while (true) {
            val event = awaitPointerEvent()
            if (event.changes.any { it.isConsumed }) break
            val fingers = event.changes.count { it.pressed }
            if (fingers == 0) break
            val pan = event.calculatePan()
            event.changes.firstOrNull { it.id == down.id }?.let { velocity.addPosition(it.uptimeMillis, it.position) }
            if (mode == Mode.UNDECIDED) {
                travel += pan
                if (fingers > 1 || travel.getDistance() > viewConfiguration.touchSlop) {
                    mode = if (fingers > 1 || zoomed) Mode.ZOOM else Mode.SWIPE
                }
            }
            when (mode) {
                Mode.ZOOM -> transform(event.calculateCentroid(useCurrent = true), pan, event.calculateZoom())
                Mode.SWIPE -> drag += pan
                Mode.UNDECIDED -> continue
            }
            event.changes.forEach { if (it.positionChanged()) it.consume() }
        }
        val speed = velocity.calculateVelocity()
        val fling = Offset(speed.x, speed.y)
        when (mode) {
            Mode.ZOOM -> motion = scope.launch { settle(fling) }
            Mode.SWIPE -> {
                val away = abs(drag.y) > dismissDistance || abs(fling.y) > dismissSpeed && fling.y * drag.y > 0
                if (away) onDismiss() else motion = scope.launch { glide(drag, Offset.Zero) { value -> drag = value } }
            }
            Mode.UNDECIDED -> Unit
        }
    }

    private enum class Mode { UNDECIDED, ZOOM, SWIPE }

    /** Zooms by [zoom] around [centroid] and moves by [pan], following the fingers; past the limits it gives way slowly. */
    private fun transform(centroid: Offset, pan: Offset, zoom: Float) {
        val point = (centroid - fitted.center - this.pan) / scale
        val wanted = scale * zoom
        scale = when {
            wanted > maxScale -> maxScale * (wanted / maxScale).let { 1 + (it - 1) * 0.3f }
            wanted < 1f -> wanted.coerceAtLeast(MIN_PINCH_SCALE)
            else -> wanted
        }
        this.pan = centroid + pan - fitted.center - point * scale
    }

    /** After the fingers lift: back within the limits, then gliding on with the fling. */
    private suspend fun settle(fling: Offset) {
        val targetScale = scale.coerceIn(1f, maxScale)
        val targetPan = bound(pan * (targetScale / scale), targetScale)
        if (targetScale != scale || targetPan != pan) {
            animateTo(targetScale, if (targetScale == 1f) Offset.Zero else targetPan)
            return
        }
        val limit = limits(scale)
        coroutineScope {
            if (limit.x > 0f && fling.x != 0f) launch {
                AnimationState(pan.x, fling.x).animateDecay(decay) {
                    val clamped = value.coerceIn(-limit.x, limit.x)
                    pan = pan.copy(x = clamped)
                    if (clamped != value) cancelAnimation()
                }
            }
            if (limit.y > 0f && fling.y != 0f) launch {
                AnimationState(pan.y, fling.y).animateDecay(decay) {
                    val clamped = value.coerceIn(-limit.y, limit.y)
                    pan = pan.copy(y = clamped)
                    if (clamped != value) cancelAnimation()
                }
            }
        }
    }

    private suspend fun animateTo(targetScale: Float, targetPan: Offset) {
        val startScale = scale
        val startPan = pan
        val startDrag = drag
        animate(0f, 1f, animationSpec = tween(ZOOM_MILLIS, easing = FastOutSlowInEasing)) { t, _ ->
            scale = startScale + (targetScale - startScale) * t
            pan = lerp(startPan, targetPan, t)
            drag = lerp(startDrag, Offset.Zero, t)
        }
    }

    private suspend fun glide(start: Offset, target: Offset, onFrame: (Offset) -> Unit) {
        animate(0f, 1f, animationSpec = tween(ZOOM_MILLIS, easing = FastOutSlowInEasing)) { t, _ -> onFrame(lerp(start, target, t)) }
    }

    /** How far the middle of a picture zoomed [scale] times may move: until its edges meet the screen's. */
    private fun limits(scale: Float) = Offset(
        max(0f, (fitted.width * scale - safe.width) / 2),
        max(0f, (fitted.height * scale - safe.height) / 2),
    )

    private fun bound(pan: Offset, scale: Float): Offset {
        val limit = limits(scale)
        return Offset(pan.x.coerceIn(-limit.x, limit.x), pan.y.coerceIn(-limit.y, limit.y))
    }

    private companion object {
        const val LIFT_MILLIS = 320

        /** How far toward its place in the text a whole back gesture takes the picture, before it lets go. */
        const val BACK_TRAVEL = 0.5f

        /** Frames the text takes to draw a picture again once it is told to: one to hear, one to draw. */
        const val LANDING_FRAMES = 2
        const val ZOOM_MILLIS = 280
        const val DOUBLE_TAP_SCALE = 2.5f
        const val MIN_MAX_SCALE = 4f
        const val MIN_PINCH_SCALE = 0.6f
        val DISMISS_DISTANCE = 96.dp
        val DISMISS_SPEED = 900.dp
    }
}
