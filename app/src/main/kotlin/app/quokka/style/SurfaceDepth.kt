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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp

/**
 * Shared visual depth for every layer over the reading page and the library: bottom sheets, the
 * reader's bottom bar, the floating selection bar and the scrubber bubble.
 *
 * The reading page is pure white in light mode and warm near-black (#1A1815) in dark mode.
 * Material's default sheet surface (surfaceContainerLow) nearly matches both, and hardware
 * shadows cast downward off a bottom sheet and disappear on dark ground. Every elevated layer
 * here combines a clear tonal step, a crisp edge rim, and a layered shadow in the right direction.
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

/** Surface color for floating controls (the selection action bar) above both the page and any open note sheet. */
@Composable
fun floatingSurfaceColor(): Color {
    val scheme = MaterialTheme.colorScheme
    return if (isSystemInDarkTheme()) scheme.surfaceContainerHighest else scheme.surfaceContainerHigh
}

/** Surface color for the reader's bottom chrome bar: opaque and clearly distinct from the reading page. */
@Composable
fun chromeBarColor(): Color {
    val scheme = MaterialTheme.colorScheme
    return if (isSystemInDarkTheme()) scheme.surfaceContainerHigh else scheme.surfaceContainer
}

/** Hairline edge color along the top of sheets and bars, catching light in dark mode and defining the seam in light mode. */
@Composable
fun surfaceEdgeColor(): Color {
    val dark = isSystemInDarkTheme()
    return MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (dark) 0.90f else 0.85f)
}

/**
 * A bottom sheet's drag handle with a crisp 1dp top rim hugging the 28dp rounded top corners.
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
 * Soft upward shadow behind a standard bottom sheet ([androidx.compose.material3.BottomSheetScaffold]),
 * following [sheet]'s offset in the graphics layer without recomposing during drags or animations.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SheetBackdropShadow(sheet: SheetState, modifier: Modifier = Modifier) {
    val dark = isSystemInDarkTheme()
    val liftAlpha = if (dark) SHEET_LIFT_DARK else SHEET_LIFT_LIGHT
    val contactAlpha = if (dark) SHEET_CONTACT_DARK else SHEET_CONTACT_LIGHT
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Box(
            Modifier
                .widthIn(max = BottomSheetDefaults.SheetMaxWidth)
                .fillMaxSize()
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
                .dropShadow(
                    SheetShape,
                    Shadow(radius = SHEET_LIFT_RADIUS, color = Color.Black, offset = DpOffset(0.dp, -SHEET_LIFT_OFFSET), alpha = liftAlpha),
                )
                .dropShadow(
                    SheetShape,
                    Shadow(radius = SHEET_CONTACT_RADIUS, color = Color.Black, offset = DpOffset(0.dp, -SHEET_CONTACT_OFFSET), alpha = contactAlpha),
                ),
        )
    }
}

/**
 * Soft upward shadow behind a [androidx.compose.material3.ModalBottomSheet]. Applied to the
 * sheet's modifier, which sits outside its drag-offset node, so the shadow tracks [sheet]'s offset
 * in the draw phase without recomposing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Modifier.modalSheetShadow(sheet: SheetState): Modifier {
    val dark = isSystemInDarkTheme()
    val windowHeight = LocalWindowInfo.current.containerSize.height.toFloat()
    val liftAlpha = if (dark) SHEET_LIFT_DARK else SHEET_LIFT_LIGHT
    val contactAlpha = if (dark) SHEET_CONTACT_DARK else SHEET_CONTACT_LIGHT
    return this
        .dropShadow(SheetShape) {
            val top = sheet.offsetOrNull()
            if (top == null || top >= windowHeight) {
                alpha = 0f
            } else {
                radius = SHEET_LIFT_RADIUS.toPx()
                color = Color.Black
                offset = Offset(0f, top - SHEET_LIFT_OFFSET.toPx())
                alpha = liftAlpha * ((windowHeight - top) / SheetCornerRadius.toPx()).coerceIn(0f, 1f)
            }
        }
        .dropShadow(SheetShape) {
            val top = sheet.offsetOrNull()
            if (top == null || top >= windowHeight) {
                alpha = 0f
            } else {
                radius = SHEET_CONTACT_RADIUS.toPx()
                color = Color.Black
                offset = Offset(0f, top - SHEET_CONTACT_OFFSET.toPx())
                alpha = contactAlpha * ((windowHeight - top) / SheetCornerRadius.toPx()).coerceIn(0f, 1f)
            }
        }
}

/**
 * Layered elevation shadow, fill, and perimeter hairline for pills floating directly over text
 * (the selection action bar and the scrubber's chapter bubble).
 */
@Composable
fun Modifier.floatingPillSurface(
    shape: Shape,
    color: Color,
    borderColor: Color = surfaceEdgeColor(),
): Modifier {
    val dark = isSystemInDarkTheme()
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
        .border(SheetEdgeWidth, borderColor, shape)
}

/** The sheet's top pixel offset, or null before its anchors are laid out. */
@OptIn(ExperimentalMaterial3Api::class)
internal fun SheetState.offsetOrNull(): Float? =
    if (hasPartiallyExpandedState || hasExpandedState) runCatching { requireOffset() }.getOrNull() else null

/** Strokes only the top rounded edge of a bottom sheet so vertical screen edges stay clean. */
private fun DrawScope.drawSheetTopRim(color: Color, cornerRadius: Float, strokeWidth: Float) {
    if (size.width <= 0f || size.height <= 0f) return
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

private val SHEET_LIFT_RADIUS = 20.dp
private val SHEET_LIFT_OFFSET = 5.dp
private val SHEET_CONTACT_RADIUS = 5.dp
private val SHEET_CONTACT_OFFSET = 1.dp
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
