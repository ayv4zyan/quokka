package app.quokka.reader.selection

/**
 * The row where the selection's action bar goes, [height] pixels tall and [gap] pixels from the
 * text, in a window whose free rows run from [areaTop] to [areaBottom], the sheet's top while one
 * is up. Just below the handle where the finger let go comes first: the thumb lifts away from
 * there, and it is the shortest move back, however long the selection is. Above that line comes
 * next, when there is no room below. A selection the sheet covers gets the bar just above the
 * sheet, nearest to it, and one that fills the screen gets it at the top, over it.
 */
fun barTop(anchor: SelectionAnchor, height: Int, gap: Int, areaTop: Int, areaBottom: Int): Int {
    val lowest = areaBottom - height
    val below = anchor.bottom?.let { it + gap }
    if (below != null && below in areaTop..lowest) return below
    val above = anchor.top?.let { it - gap - height }
    if (above != null && above in areaTop..lowest) return above
    if (above != null && above > lowest) return (lowest - gap).coerceAtLeast(areaTop)
    return areaTop + gap
}

/** The column where a bar [width] pixels wide goes: centered on the anchor's [x], inside [areaLeft] to [areaRight]. */
fun barLeft(x: Int, width: Int, areaLeft: Int, areaRight: Int): Int =
    (x - width / 2).coerceAtMost(areaRight - width).coerceAtLeast(areaLeft)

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
