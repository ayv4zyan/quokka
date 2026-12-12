package app.quokka.reader.layout

import android.graphics.Path
import android.text.Layout
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/*
 * Positions in justified text. Layout draws a justified line with wider spaces, but its
 * getPrimaryHorizontal, getOffsetForHorizontal and getSelectionPath measure the line as if it
 * weren't justified, so near the end of a long line they land a word or two away from the text
 * on screen. These add the width justification gives each space back in.
 *
 * A line that mixes directions is left to Layout's own measurements. Layout only says whether it
 * justifies from API 35 on, so callers pass [justified]: whether it was built to.
 */

/** Where the caret before [offset] is drawn, in pixels from the layout's left, on [line] (an offset at a line's end also ends the line before). */
fun Layout.drawnHorizontal(offset: Int, justified: Boolean, line: Int = getLineForOffset(offset)): Float {
    val added = addedPerSpace(line, justified)
    if (added == 0f) return if (offset == getLineEnd(line)) naturalEnd(line, offset) else getPrimaryHorizontal(offset)
    val natural = naturalEnd(line, offset)
    val spaces = spacesBetween(getLineStart(line), min(offset, visibleEnd(line)))
    return if (isRtl(line)) natural - added * spaces else natural + added * spaces
}

/** The offset on [line] whose caret is drawn nearest to [x]. */
fun Layout.drawnOffsetForHorizontal(line: Int, x: Float, justified: Boolean): Int {
    if (addedPerSpace(line, justified) == 0f) return getOffsetForHorizontal(line, x)
    val start = getLineStart(line)
    val rtl = isRtl(line)
    fun past(offset: Int) = drawnHorizontal(offset, justified, line).let { if (rtl) it <= x else it >= x }
    // Carets move one way along a line of one direction, so the first one past x is found by halving.
    var low = start
    var high = visibleEnd(line)
    while (low < high) {
        val middle = (low + high) ushr 1
        if (past(middle)) high = middle else low = middle + 1
    }
    if (low > start && abs(drawnHorizontal(low - 1, justified, line) - x) <= abs(drawnHorizontal(low, justified, line) - x)) low--
    if (low > start && Character.isLowSurrogate(text[low])) low--
    return low
}

/** Where the drawn text of [line] starts horizontally, in pixels from the layout's left. */
fun Layout.drawnLineLeft(line: Int, justified: Boolean): Float {
    if (addedPerSpace(line, justified) == 0f) return getLineLeft(line)
    return min(drawnHorizontal(getLineStart(line), justified, line), drawnHorizontal(visibleEnd(line), justified, line))
}

/** Where the drawn text of [line] ends horizontally, in pixels from the layout's left. */
fun Layout.drawnLineRight(line: Int, justified: Boolean): Float {
    if (addedPerSpace(line, justified) == 0f) return getLineRight(line)
    return max(drawnHorizontal(getLineStart(line), justified, line), drawnHorizontal(visibleEnd(line), justified, line))
}

/** The outline of the characters from [start] up to [end] as they are drawn, one rectangle per line. */
fun Layout.drawnSelectionPath(start: Int, end: Int, justified: Boolean, path: Path) {
    path.reset()
    if (start >= end) return
    for (line in getLineForOffset(start)..getLineForOffset(end - 1)) {
        val lineEnd = getLineEnd(line)
        val from = max(start, getLineStart(line))
        val to = min(end, lineEnd)
        if (addedPerSpace(line, justified) == 0f && mixed(line)) {
            val part = Path()
            getSelectionPath(from, to, part)
            path.addPath(part)
            continue
        }
        val a = drawnHorizontal(from, justified, line)
        // A range that runs on past the line covers the line up to where its text ends.
        val b = drawnHorizontal(if (to == lineEnd && end > lineEnd) visibleEnd(line) else to, justified, line)
        path.addRect(min(a, b), getLineTop(line).toFloat(), max(a, b), getLineBottom(line).toFloat(), Path.Direction.CW)
    }
}

/**
 * Pixels justification adds to each space of [line]; 0 when the line isn't justified or mixes
 * directions. The line breaker may also fit a line slightly wider than the column by shrinking its
 * spaces, and then this is negative.
 */
private fun Layout.addedPerSpace(line: Int, justified: Boolean): Float {
    if (!justified) return 0f
    val start = getLineStart(line)
    val end = getLineEnd(line)
    // The last line of a paragraph keeps its natural spacing.
    if (line == lineCount - 1 || end == start || text[end - 1] == '\n') return 0f
    val visible = visibleEnd(line)
    val spaces = spacesBetween(start, visible)
    if (spaces == 0 || mixed(line)) return 0f
    val natural = abs(naturalEnd(line, visible) - getPrimaryHorizontal(start))
    return (width - natural) / spaces
}

/**
 * Where the caret before [offset] sits before justification. At the very end of a line Layout
 * would measure the start of the next line, so the last character, and the hyphen a broken word
 * gets, are measured instead.
 */
private fun Layout.naturalEnd(line: Int, offset: Int): Float {
    if (offset < getLineEnd(line) || offset <= getLineStart(line) || line == lineCount - 1) return getPrimaryHorizontal(offset)
    val last = getPrimaryHorizontal(offset - 1)
    val hyphen = if (Character.isLetter(text[offset - 1])) paint.measureText("-") else 0f
    val advance = Layout.getDesiredWidth(text, offset - 1, offset, paint) + hyphen
    return if (isRtl(line)) last - advance else last + advance
}

/** Where the text of [line] ends, before the trailing spaces that justification leaves alone. */
private fun Layout.visibleEnd(line: Int): Int {
    val start = getLineStart(line)
    var end = getLineEnd(line)
    while (end > start && isLineEndSpace(text[end - 1])) end--
    return end
}

private fun Layout.spacesBetween(start: Int, end: Int): Int {
    var spaces = 0
    for (i in start until end) if (text[i] == ' ') spaces++
    return spaces
}

private fun Layout.isRtl(line: Int) = getParagraphDirection(line) == Layout.DIR_RIGHT_TO_LEFT

/** Whether [line] holds text running against its paragraph's direction. */
private fun Layout.mixed(line: Int): Boolean {
    val rtl = isRtl(line)
    for (i in getLineStart(line) until visibleEnd(line)) {
        val direction = Character.getDirectionality(text[i])
        val against = if (rtl) direction == Character.DIRECTIONALITY_LEFT_TO_RIGHT
        else direction == Character.DIRECTIONALITY_RIGHT_TO_LEFT || direction == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC
        if (against) return true
    }
    return false
}

/** The spaces at a line's end that justification never stretches, as the platform counts them. */
private fun isLineEndSpace(c: Char) = c == ' ' || c == '\t' || c == '\n' || c == ' ' || (c in ' '..' ' && c != ' ') || c == ' ' || c == '　'
