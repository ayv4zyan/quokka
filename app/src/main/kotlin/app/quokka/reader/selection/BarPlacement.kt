package app.quokka.reader.selection

import kotlin.math.roundToInt

/**
 * Where a settled selection's actions anchor in the window, given its [start] and [end] carets
 * (each null when its block isn't on screen) inside the visible band [top]..[bottom], with
 * [handleHeight]-pixel handles hanging under them, [handles] of which are in sight. A caret stays
 * active as long as any row of its line overlaps the band, so scrolling a selection off the top or
 * bottom moves the actions smoothly with it instead of jumping to the screen's top edge.
 */
internal fun anchorFor(
    start: Caret?,
    end: Caret?,
    movedStart: Boolean,
    top: Int,
    bottom: Int,
    viewWidth: Int,
    handleHeight: Int,
    handles: List<HandleSpot>,
    windowX: Int,
    windowY: Int,
): SelectionAnchor {
    val visibleStart = start?.takeIf { it.bottom > top && it.top < bottom }
    val visibleEnd = end?.takeIf { it.bottom > top && it.top < bottom }
    // The actions float under the handle the finger let go of, while it is in sight.
    val by = (if (movedStart) visibleStart else visibleEnd) ?: visibleEnd ?: visibleStart
    // Over one line, they center on what is selected; over more, where the finger let go.
    val x = when {
        visibleStart != null && visibleEnd != null && visibleStart.top == visibleEnd.top -> (visibleStart.x + visibleEnd.x) / 2
        by != null -> by.x
        else -> viewWidth / 2f
    }
    return SelectionAnchor(
        top = by?.let { windowY + it.top },
        // The handle's lower half overlaps the actions' top edge, so they sit close to the text.
        bottom = by?.let { windowY + it.bottom + handleHeight / 2 },
        x = windowX + x.roundToInt(),
        handles = handles,
    )
}

/**
 * The row where the selection's action bar goes, [height] pixels tall, in a window whose free rows
 * run from [areaTop] to [areaBottom], the sheet's top while one is up. Just below the text where the
 * finger let go comes first, with the lower half of that handle over the bar's top edge: the thumb
 * lifts away from there, and it is the shortest move back, however long the selection is. [gap]
 * pixels above that line comes next, when there is no room below. A selection the sheet covers gets
 * the bar just above the sheet, nearest to it, and one that fills the screen gets it at the top,
 * over it.
 */
fun barTop(anchor: SelectionAnchor, height: Int, gap: Int, areaTop: Int, areaBottom: Int): Int {
    val lowest = areaBottom - height
    val below = anchor.bottom
    if (below != null && below in areaTop..lowest) return below
    val above = anchor.top?.let { it - gap - height }
    if (above != null && above in areaTop..lowest) return above
    if (above != null && above > lowest) return (lowest - gap).coerceAtLeast(areaTop)
    return areaTop + gap
}

/** The column where a bar [width] pixels wide goes: centered on the anchor's [x], inside [areaLeft] to [areaRight]. */
fun barLeft(x: Int, width: Int, areaLeft: Int, areaRight: Int): Int =
    (x - width / 2).coerceAtMost(areaRight - width).coerceAtLeast(areaLeft)

/** A handle's touch pass-through box in the action bar's local pixels. */
internal data class HandleNotch(val left: Float, val top: Float, val right: Float, val bottom: Float)

/**
 * The pass-through area cut in the action bar's touch layer for [spot], in the bar's pixels: wider
 * and deeper than the visual handle bulb so a thumb press around the handle reaches it reliably,
 * while never reaching past [handleTouch] (the handle's own touch target) or past [maxDepth] into
 * the bar's icons below.
 */
internal fun handleNotch(
    spot: HandleSpot,
    barLeft: Int,
    barTop: Int,
    minWidth: Float,
    belowExtra: Float,
    handleTouch: Float,
    maxDepth: Float,
): HandleNotch {
    val spotLeft = (spot.left - barLeft).toFloat()
    val spotTop = (spot.top - barTop).toFloat()
    val spotRight = (spot.right - barLeft).toFloat()
    val spotBottom = (spot.bottom - barTop).toFloat()
    val centerX = (spotLeft + spotRight) / 2f
    val centerY = (spotTop + spotBottom) / 2f
    val halfWidth = maxOf(spotRight - spotLeft, minOf(minWidth, handleTouch)) / 2f
    val touchBottom = centerY + maxOf(spotBottom - spotTop, handleTouch) / 2f
    val bottom = maxOf(spotBottom, minOf(spotBottom + belowExtra, touchBottom, maxDepth))
    return HandleNotch(centerX - halfWidth, spotTop, centerX + halfWidth, bottom)
}

/**
 * How many of the actions, [widths] pixels wide in order, fit on a bar [available] pixels wide.
 * The ones that don't wait in the sheet behind the more button, [moreWidth] wide, which the bar
 * also shows when [more] other things wait there. The likeliest action always shows.
 */
fun fitting(widths: List<Int>, moreWidth: Int, available: Int, more: Boolean): Int {
    if (!more && widths.sum() <= available) return widths.size
    var used = moreWidth
    var count = 0
    for (width in widths) {
        if (used + width > available) break
        used += width
        count++
    }
    return count.coerceAtLeast(minOf(1, widths.size))
}
