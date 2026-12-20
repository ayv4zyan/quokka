package app.quokka.style

import android.graphics.Bitmap
import android.util.LruCache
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
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.preferredFrameRate
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt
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
            .drawWithCache {
                if (edge.alpha == 0f || size.width <= 0f || size.height <= 0f) {
                    onDrawWithContent { drawContent() }
                } else {
                    val strokeWidth = SheetEdgeWidth.toPx()
                    val path = sheetTopRimPath(size.width, size.height, SheetCornerRadius.toPx(), strokeWidth)
                    val stroke = Stroke(width = strokeWidth)
                    onDrawWithContent {
                        drawContent()
                        drawPath(path, color = edge, style = stroke)
                    }
                }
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
                    val shadow = SheetShadowTextures.of(
                        cornerPx = SheetCornerRadius.toPx().roundToInt().coerceAtMost((size.width / 2f).roundToInt()),
                        spreadPx = SHEET_SHADOW_SPREAD.toPx().roundToInt(),
                        density = density,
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
 * Soft upward shadow behind a [QuokkaSheet]. Applied to the
 * sheet's modifier, which sits outside its drag-offset node, so the shadow tracks [sheet]'s offset
 * in the draw phase without recomposing. Uses tiny process-cached shadow textures instead of
 * Compose's `dropShadow` block modifier, which allocates full-sheet software bitmaps and blurs
 * them on the CPU whenever alpha changes.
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
            val shadow = SheetShadowTextures.of(
                cornerPx = cornerPx.roundToInt().coerceAtMost((size.width / 2f).roundToInt()),
                spreadPx = SHEET_SHADOW_SPREAD.toPx().roundToInt(),
                density = density,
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

/** Path hugging only the top rounded edge of a bottom sheet so vertical screen edges stay clean. */
private fun sheetTopRimPath(width: Float, height: Float, cornerRadius: Float, strokeWidth: Float): Path {
    val half = strokeWidth / 2f
    val r = (cornerRadius - half).coerceIn(0f, minOf(width / 2f - half, height - half).coerceAtLeast(0f))
    return Path().apply {
        moveTo(half, half + r)
        arcTo(
            rect = Rect(half, half, half + 2 * r, half + 2 * r),
            startAngleDegrees = 180f,
            sweepAngleDegrees = 90f,
            forceMoveTo = false,
        )
        lineTo(width - half - r, half)
        arcTo(
            rect = Rect(width - half - 2 * r, half, width - half, half + 2 * r),
            startAngleDegrees = 270f,
            sweepAngleDegrees = 90f,
            forceMoveTo = false,
        )
    }
}

/**
 * Process-cached tiny shadow textures (one 1px strip + one rounded-corner tile, ~90 KB total)
 * computed once analytically from [sheetShadowAlpha]. Drawn as plain textured quads so sheet
 * animations allocate nothing, run no CPU blurs, and never compile multi-stop gradient shaders.
 */
private class SheetShadowTextures(
    private val cornerPx: Int,
    private val spreadPx: Int,
    private val topStrip: ImageBitmap,
    private val leftStrip: ImageBitmap,
    private val corner: ImageBitmap,
) {
    fun draw(scope: DrawScope, alpha: Float, sideHeight: Float, drawSides: Boolean) {
        val width = scope.size.width.roundToInt()
        if (width <= 0 || spreadPx <= 0 || alpha <= 0f) return
        val r = cornerPx.coerceIn(0, width / 2)
        val outer = r + spreadPx
        val straight = (width - 2 * r).coerceAtLeast(0)
        if (straight > 0) {
            scope.drawImage(
                image = topStrip,
                dstOffset = IntOffset(r, -spreadPx),
                dstSize = IntSize(straight, spreadPx),
                alpha = alpha,
            )
        }
        val cornerSize = IntSize(outer, outer)
        scope.drawImage(
            image = corner,
            dstOffset = IntOffset(-spreadPx, -spreadPx),
            dstSize = cornerSize,
            alpha = alpha,
        )
        scope.scale(scaleX = -1f, scaleY = 1f, pivot = Offset(width / 2f, 0f)) {
            drawImage(
                image = corner,
                dstOffset = IntOffset(-spreadPx, -spreadPx),
                dstSize = cornerSize,
                alpha = alpha,
            )
        }
        val sideH = (sideHeight.roundToInt() - r).coerceAtLeast(0)
        if (drawSides && sideH > 0) {
            val sideSize = IntSize(spreadPx, sideH)
            scope.drawImage(image = leftStrip, dstOffset = IntOffset(-spreadPx, r), dstSize = sideSize, alpha = alpha)
            scope.scale(scaleX = -1f, scaleY = 1f, pivot = Offset(width / 2f, 0f)) {
                drawImage(image = leftStrip, dstOffset = IntOffset(-spreadPx, r), dstSize = sideSize, alpha = alpha)
            }
        }
    }

    private data class Key(val cornerPx: Int, val spreadPx: Int, val dark: Boolean)

    companion object {
        private val cache = LruCache<Key, SheetShadowTextures>(4)

        fun of(cornerPx: Int, spreadPx: Int, density: Float, dark: Boolean): SheetShadowTextures {
            val r = cornerPx.coerceAtLeast(0)
            val s = spreadPx.coerceAtLeast(1)
            val key = Key(r, s, dark)
            cache.get(key)?.let { return it }
            val built = build(r, s, density.coerceAtLeast(0.5f), dark)
            cache.put(key, built)
            return built
        }

        private fun build(r: Int, s: Int, density: Float, dark: Boolean): SheetShadowTextures {
            val topPixels = IntArray(s) { y ->
                val dDp = (s - y - 0.5f) / density
                blackAlphaPixel(sheetShadowAlpha(dDp, dark))
            }
            val topStrip = Bitmap.createBitmap(topPixels, 1, s, Bitmap.Config.ARGB_8888).asImageBitmap()
            val leftStrip = Bitmap.createBitmap(topPixels, s, 1, Bitmap.Config.ARGB_8888).asImageBitmap()

            val outer = r + s
            val cornerPixels = IntArray(outer * outer)
            val center = outer.toFloat()
            val rf = r.toFloat()
            for (y in 0 until outer) {
                val dy = center - (y + 0.5f)
                val row = y * outer
                for (x in 0 until outer) {
                    val dx = center - (x + 0.5f)
                    val dDp = (hypot(dx, dy) - rf).coerceAtLeast(0f) / density
                    cornerPixels[row + x] = blackAlphaPixel(sheetShadowAlpha(dDp, dark))
                }
            }
            val corner = Bitmap.createBitmap(cornerPixels, outer, outer, Bitmap.Config.ARGB_8888).asImageBitmap()
            return SheetShadowTextures(r, s, topStrip, leftStrip, corner)
        }

        /** Premultiplied black pixel with [alpha] in 0..1: RGB are 0, so only the alpha byte is non-zero. */
        private fun blackAlphaPixel(alpha: Float): Int =
            (alpha.coerceIn(0f, 1f) * 255f).roundToInt() shl 24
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
