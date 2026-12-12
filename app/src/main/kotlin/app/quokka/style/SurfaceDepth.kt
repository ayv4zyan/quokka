package app.quokka.style

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.FrameRateCategory
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.preferredFrameRate
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Shared visual depth for every layer over the reading page and the library: bottom sheets, the
 * floating selection bar and the scrubber bubble.
 *
 * The reading page is pure white in light mode and warm near-black (#1A1815) in dark mode.
 * Material's default sheet surface (surfaceContainerLow) nearly matches both, and hardware
 * shadows cast downward off a bottom sheet and disappear on dark ground. Every elevated layer
 * here steps up in tone and casts a layered shadow in the right direction; in dark mode, where
 * shadows are lost, a hairline edge keeps its shape.
 */

val SheetCornerRadius = 28.dp
val SheetShape = RoundedCornerShape(topStart = SheetCornerRadius, topEnd = SheetCornerRadius)
private val SheetEdgeWidth = 1.dp

/** Surface color for bottom sheets: clearly above the reading page, and another step up when [stacked] over a note sheet. */
@Composable
fun sheetContainerColor(stacked: Boolean = false): Color {
    val scheme = MaterialTheme.colorScheme
    return if (stacked) scheme.surfaceContainerHighest else scheme.surfaceContainerHigh
}

/** Surface color for cards and fields inside a sheet, keeping clear contrast against [sheetContainerColor]. */
@Composable
fun sheetControlSurfaceColor(): Color {
    val scheme = MaterialTheme.colorScheme
    return if (isSystemInDarkTheme()) scheme.surfaceContainerHighest else scheme.surfaceContainerLowest
}

/** Surface color for floating controls (the selection action bar), a step above both the page and an open note sheet. */
@Composable
fun floatingSurfaceColor(): Color = MaterialTheme.colorScheme.surfaceContainerHighest

/**
 * The hairline around an elevated surface. Dark mode only, where shadows vanish into the page;
 * in light mode the tone step and the shadow already separate it, so the edge is transparent.
 */
@Composable
fun surfaceEdgeColor(): Color =
    if (isSystemInDarkTheme()) MaterialTheme.colorScheme.outlineVariant else Color.Transparent

/**
 * A bottom sheet's drag handle with the [surfaceEdgeColor] rim hugging the 28dp rounded top corners.
 * Shares the exact height of [BottomSheetDefaults.DragHandle] so peek measurements stay unchanged.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SheetDragHandle(modifier: Modifier = Modifier) {
    val edge = surfaceEdgeColor()
    Box(
        modifier
            .fillMaxWidth()
            .drawWithContent {
                drawContent()
                drawSheetTopRim(edge, SheetCornerRadius.toPx(), SheetEdgeWidth.toPx())
            },
        contentAlignment = Alignment.Center,
    ) {
        BottomSheetDefaults.DragHandle()
    }
}

/**
 * Soft upward shadow behind a bottom sheet ([androidx.compose.material3.BottomSheetScaffold] or
 * [androidx.compose.material3.BottomSheet]), following [sheet]'s offset in the graphics layer
 * without recomposing or running CPU blurs during drags or animations.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SheetBackdropShadow(sheet: SheetState, modifier: Modifier = Modifier) {
    val dark = isSystemInDarkTheme()
    val windowWidth = LocalWindowInfo.current.containerSize.width.toFloat()
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Box(
            Modifier
                .widthIn(max = BottomSheetDefaults.SheetMaxWidth)
                .fillMaxSize()
                .preferredFrameRate(FrameRateCategory.High)
                .graphicsLayer {
                    val top = sheet.offsetOrNull()
                    if (top == null || top >= size.height) {
                        alpha = 0f
                    } else {
                        translationY = top
                        val fade = SheetCornerRadius.toPx()
                        alpha = ((size.height - top) / fade).coerceIn(0f, 1f)
                    }
                }
                .drawWithCache {
                    val shadow = SheetShadowBrushes.of(
                        width = size.width,
                        cornerRadius = SheetCornerRadius.toPx(),
                        spread = SHEET_SHADOW_SPREAD.toPx(),
                        dark = dark,
                    )
                    val drawSides = windowWidth > size.width + 1f
                    onDrawBehind {
                        shadow.draw(this, alpha = 1f, sideHeight = size.height, drawSides = drawSides)
                    }
                },
        )
    }
}

/**
 * Soft upward shadow behind a [androidx.compose.material3.ModalBottomSheet]. Applied to the
 * sheet's modifier, which sits outside its drag-offset node, so the shadow tracks [sheet]'s offset
 * in the draw phase without recomposing. Uses cached GPU gradients instead of Compose's
 * `dropShadow` block modifier, which allocates full-sheet software bitmaps and blurs them on the
 * CPU whenever alpha changes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Modifier.modalSheetShadow(sheet: SheetState): Modifier {
    val dark = isSystemInDarkTheme()
    val container = LocalWindowInfo.current.containerSize
    val windowWidth = container.width.toFloat()
    val windowHeight = container.height.toFloat()
    return this
        .preferredFrameRate(FrameRateCategory.High)
        .drawWithCache {
            val cornerPx = SheetCornerRadius.toPx()
            val shadow = SheetShadowBrushes.of(
                width = size.width,
                cornerRadius = cornerPx,
                spread = SHEET_SHADOW_SPREAD.toPx(),
                dark = dark,
            )
            val drawSides = windowWidth > size.width + 1f
            onDrawBehind {
                val top = sheet.offsetOrNull() ?: return@onDrawBehind
                if (top >= windowHeight) return@onDrawBehind
                val fade = ((windowHeight - top) / cornerPx).coerceIn(0f, 1f)
                if (fade <= 0f) return@onDrawBehind
                translate(top = top) {
                    shadow.draw(this, alpha = fade, sideHeight = (windowHeight - top).coerceAtLeast(0f), drawSides = drawSides)
                }
            }
        }
}

/**
 * Layered elevation shadow, fill, and [surfaceEdgeColor] hairline for pills floating directly over
 * text (the selection action bar and the scrubber's chapter bubble).
 */
@Composable
fun Modifier.floatingPillSurface(shape: Shape, color: Color): Modifier {
    val dark = isSystemInDarkTheme()
    val edge = surfaceEdgeColor()
    return this
        .dropShadow(
            shape,
            Shadow(
                radius = PILL_LIFT_RADIUS,
                color = Color.Black,
                offset = DpOffset(0.dp, PILL_LIFT_OFFSET),
                alpha = if (dark) PILL_LIFT_DARK else PILL_LIFT_LIGHT,
            ),
        )
        .dropShadow(
            shape,
            Shadow(
                radius = PILL_CONTACT_RADIUS,
                color = Color.Black,
                offset = DpOffset(0.dp, PILL_CONTACT_OFFSET),
                alpha = if (dark) PILL_CONTACT_DARK else PILL_CONTACT_LIGHT,
            ),
        )
        .background(color, shape)
        .then(if (edge.alpha > 0f) Modifier.border(SheetEdgeWidth, edge, shape) else Modifier)
}

/** The sheet's top pixel offset, or null before its anchors are laid out. */
@OptIn(ExperimentalMaterial3Api::class)
internal fun SheetState.offsetOrNull(): Float? =
    if (hasPartiallyExpandedState || hasExpandedState) runCatching { requireOffset() }.getOrNull() else null

/** Strokes only the top rounded edge of a bottom sheet so vertical screen edges stay clean. */
private fun DrawScope.drawSheetTopRim(color: Color, cornerRadius: Float, strokeWidth: Float) {
    if (color.alpha == 0f || size.width <= 0f || size.height <= 0f) return
    val half = strokeWidth / 2f
    val r = (cornerRadius - half).coerceIn(0f, minOf(size.width / 2f - half, size.height - half).coerceAtLeast(0f))
    val path = Path().apply {
        moveTo(half, half + r)
        arcTo(
            rect = Rect(half, half, half + 2 * r, half + 2 * r),
            startAngleDegrees = 180f,
            sweepAngleDegrees = 90f,
            forceMoveTo = false,
        )
        lineTo(size.width - half - r, half)
        arcTo(
            rect = Rect(size.width - half - 2 * r, half, size.width - half, half + 2 * r),
            startAngleDegrees = 270f,
            sweepAngleDegrees = 90f,
            forceMoveTo = false,
        )
    }
    drawPath(path, color = color, style = Stroke(width = strokeWidth))
}

/**
 * Pre-built GPU linear and radial gradient brushes for a bottom sheet's layered upward shadow,
 * cached per (width, density, theme) in `drawWithCache` so animation frames allocate nothing.
 */
private class SheetShadowBrushes(
    private val width: Float,
    private val r: Float,
    private val spread: Float,
    private val top: Brush,
    private val topLeft: Brush,
    private val topRight: Brush,
    private val left: Brush,
    private val right: Brush,
) {
    fun draw(scope: DrawScope, alpha: Float, sideHeight: Float, drawSides: Boolean) {
        if (width <= 0f || spread <= 0f || alpha <= 0f) return
        val straight = (width - 2f * r).coerceAtLeast(0f)
        if (straight > 0f) {
            scope.drawRect(
                brush = top,
                topLeft = Offset(r, -spread),
                size = Size(straight, spread),
                alpha = alpha,
            )
        }
        val cornerSize = Size(r + spread, r + spread)
        scope.drawRect(
            brush = topLeft,
            topLeft = Offset(-spread, -spread),
            size = cornerSize,
            alpha = alpha,
        )
        scope.drawRect(
            brush = topRight,
            topLeft = Offset(width - r, -spread),
            size = cornerSize,
            alpha = alpha,
        )
        if (drawSides && sideHeight > r) {
            val sideSize = Size(spread, sideHeight - r)
            scope.drawRect(brush = left, topLeft = Offset(-spread, r), size = sideSize, alpha = alpha)
            scope.drawRect(brush = right, topLeft = Offset(width, r), size = sideSize, alpha = alpha)
        }
    }

    companion object {
        fun of(width: Float, cornerRadius: Float, spread: Float, dark: Boolean): SheetShadowBrushes {
            val r = cornerRadius.coerceIn(0f, (width / 2f).coerceAtLeast(0f))
            val s = spread.coerceAtLeast(1f)
            // Ascending stops from outer edge (-s, transparent) to sheet edge (0, edgeAlpha).
            val toEdgeStops = SHEET_SHADOW_SAMPLES_DP.reversed().map { d ->
                (1f - d / SHEET_SHADOW_SPREAD_DP) to Color.Black.copy(alpha = sheetShadowAlpha(d, dark))
            }.toTypedArray()
            // Descending stops from sheet edge (width, edgeAlpha) to outer edge (width + s, transparent).
            val fromEdgeStops = SHEET_SHADOW_SAMPLES_DP.map { d ->
                (d / SHEET_SHADOW_SPREAD_DP) to Color.Black.copy(alpha = sheetShadowAlpha(d, dark))
            }.toTypedArray()
            val outer = r + s
            val edgeColor = Color.Black.copy(alpha = sheetShadowAlpha(0f, dark))
            val cornerStops = buildList(SHEET_SHADOW_SAMPLES_DP.size + 1) {
                add(0f to edgeColor)
                for (d in SHEET_SHADOW_SAMPLES_DP) {
                    val stop = ((r + s * (d / SHEET_SHADOW_SPREAD_DP)) / outer).coerceIn(0f, 1f)
                    add(stop to Color.Black.copy(alpha = sheetShadowAlpha(d, dark)))
                }
            }.toTypedArray()
            return SheetShadowBrushes(
                width = width,
                r = r,
                spread = s,
                top = Brush.verticalGradient(colorStops = toEdgeStops, startY = -s, endY = 0f),
                topLeft = Brush.radialGradient(colorStops = cornerStops, center = Offset(r, r), radius = outer),
                topRight = Brush.radialGradient(colorStops = cornerStops, center = Offset(width - r, r), radius = outer),
                left = Brush.horizontalGradient(colorStops = toEdgeStops, startX = -s, endX = 0f),
                right = Brush.horizontalGradient(colorStops = fromEdgeStops, startX = width, endX = width + s),
            )
        }
    }
}

/**
 * Combined alpha of the sheet's upward lift + contact Gaussian shadows at [distanceDp] outward
 * from the sheet's top edge, smoothly reaching 0 at [SHEET_SHADOW_SPREAD_DP].
 */
internal fun sheetShadowAlpha(distanceDp: Float, dark: Boolean): Float {
    val d = distanceDp.coerceAtLeast(0f)
    if (d >= SHEET_SHADOW_SPREAD_DP) return 0f
    val liftAlpha = if (dark) SHEET_LIFT_DARK else SHEET_LIFT_LIGHT
    val contactAlpha = if (dark) SHEET_CONTACT_DARK else SHEET_CONTACT_LIGHT
    val lift = liftAlpha * gaussianHalfPlane(d, SHEET_LIFT_RADIUS_DP, SHEET_LIFT_OFFSET_DP)
    val contact = contactAlpha * gaussianHalfPlane(d, SHEET_CONTACT_RADIUS_DP, SHEET_CONTACT_OFFSET_DP)
    val taper = ((SHEET_SHADOW_SPREAD_DP - d) / SHEET_SHADOW_TAPER_DP).coerceIn(0f, 1f)
    return (1f - (1f - lift) * (1f - contact)) * taper
}

/** 1D Gaussian blur of a half-plane shifted upward by [offsetDp] with Skia blur radius [radiusDp]. */
private fun gaussianHalfPlane(distanceDp: Float, radiusDp: Float, offsetDp: Float): Float {
    val sigma = radiusDp * SKIA_BLUR_SIGMA_SCALE
    return 0.5f * erfc((distanceDp - offsetDp) / (sigma * SQRT2))
}

/** Complementary error function (Abramowitz & Stegun 7.1.26, max error < 1.5e-7). */
private fun erfc(x: Float): Float {
    val a = abs(x.toDouble())
    val t = 1.0 / (1.0 + 0.3275911 * a)
    val poly = t * (0.254829592 + t * (-0.284496736 + t * (1.421413741 + t * (-1.453152027 + t * 1.061405429))))
    val tail = poly * exp(-a * a)
    return (if (x >= 0f) tail else 2.0 - tail).toFloat()
}

private const val SHEET_LIFT_RADIUS_DP = 20f
private const val SHEET_LIFT_OFFSET_DP = 5f
private const val SHEET_CONTACT_RADIUS_DP = 5f
private const val SHEET_CONTACT_OFFSET_DP = 1f
private const val SHEET_SHADOW_SPREAD_DP = 30f
private const val SHEET_SHADOW_TAPER_DP = 4f
private val SHEET_SHADOW_SPREAD = SHEET_SHADOW_SPREAD_DP.dp
private val SHEET_SHADOW_SAMPLES_DP = floatArrayOf(0f, 1f, 2f, 4f, 6f, 9f, 13f, 18f, 24f, SHEET_SHADOW_SPREAD_DP)
private const val SKIA_BLUR_SIGMA_SCALE = 0.57735f
private val SQRT2 = sqrt(2f)
private const val SHEET_LIFT_LIGHT = 0.14f
private const val SHEET_CONTACT_LIGHT = 0.10f
private const val SHEET_LIFT_DARK = 0.50f
private const val SHEET_CONTACT_DARK = 0.42f

private val PILL_LIFT_RADIUS = 16.dp
private val PILL_LIFT_OFFSET = 5.dp
private val PILL_CONTACT_RADIUS = 4.dp
private val PILL_CONTACT_OFFSET = 1.dp
private const val PILL_LIFT_LIGHT = 0.16f
private const val PILL_CONTACT_LIGHT = 0.12f
private const val PILL_LIFT_DARK = 0.55f
private const val PILL_CONTACT_DARK = 0.45f
