package app.quokka.reader.selection

import android.graphics.Path
import app.quokka.reader.layout.TextPiece
import app.quokka.reader.layout.drawnHorizontal
import app.quokka.reader.layout.drawnLineLeft
import app.quokka.reader.layout.drawnLineRight
import app.quokka.reader.layout.drawnOffsetForHorizontal
import app.quokka.reader.layout.drawnSelectionPath
import kotlin.math.max
import kotlin.math.min

/** Where one end of a selection sits: x, and the top and bottom of its line, in pixels from the block's top. */
class Caret(val x: Float, val top: Int, val bottom: Int)

/** The piece under ([x], [y]), or the nearest one: first the nearest by rows, then by columns. */
internal fun List<TextPiece>.nearest(x: Float, y: Int): TextPiece? = minWithOrNull(
    compareBy<TextPiece> { distance(y.toFloat(), it.y.toFloat(), (it.y + it.layout.height).toFloat()) }
        .thenBy { distance(x, it.x, it.x + it.layout.width) },
)

private fun distance(value: Float, from: Float, to: Float) = if (value < from) from - value else if (value > to) value - to else 0f

/** The line of this piece at [y], in pixels from the block's top. */
internal fun TextPiece.lineAt(y: Int) = layout.getLineForVertical((y - this.y).coerceIn(0, max(0, layout.height - 1)))

/** The place between two characters nearest to ([x], [y]), as an offset in the block's plain text. */
internal fun TextPiece.offsetAt(x: Float, y: Int) = start + layout.drawnOffsetForHorizontal(lineAt(y), x - this.x, justified)

/** Where the drawn text of [line] starts horizontally, in the block's pixels. */
internal fun TextPiece.lineLeft(line: Int) = x + layout.drawnLineLeft(line, justified)

/** Where the drawn text of [line] ends horizontally, in the block's pixels. */
internal fun TextPiece.lineRight(line: Int) = x + layout.drawnLineRight(line, justified)

/** Whether ([x], [y]) is on this piece's text, give or take [slop] pixels: on a line, not beside a short one. */
internal fun TextPiece.holds(x: Float, y: Int, slop: Int): Boolean {
    if (y < this.y - slop || y > this.y + layout.height + slop) return false
    val line = lineAt(y)
    return x >= lineLeft(line) - slop && x <= lineRight(line) + slop
}

/** The character offsets of [line], in the block's plain text. */
internal fun TextPiece.lineRange(line: Int): IntRange = start + layout.getLineStart(line)..start + layout.getLineEnd(line)

/**
 * Where a selection that starts at [offset] (or ends there, when [end]) is drawn. An end at the
 * start of a line belongs to the line before, where the selected text stops.
 */
internal fun List<TextPiece>.caret(offset: Int, end: Boolean): Caret? {
    val piece = (if (end) lastOrNull { offset > it.start && offset <= it.end } else firstOrNull { offset >= it.start && offset < it.end })
        ?: (if (end) lastOrNull { it.end <= offset } else firstOrNull { it.start >= offset })
        ?: (if (end) firstOrNull() else lastOrNull())
        ?: return null
    val layout = piece.layout
    val local = (offset - piece.start).coerceIn(0, layout.text.length)
    var line = layout.getLineForOffset(local)
    if (end && line > 0 && local == layout.getLineStart(line)) line--
    return Caret(piece.x + layout.drawnHorizontal(local, piece.justified, line), piece.y + layout.getLineTop(line), piece.y + layout.getLineBottom(line))
}

/** Adds the outline of the characters from [from] up to [to], in the block drawn at [top], to [outline]. [scratch] is reused. */
internal fun List<TextPiece>.outline(top: Float, from: Int, to: Int, outline: Path, scratch: Path) {
    for (piece in this) {
        val start = max(from, piece.start) - piece.start
        val end = min(to, piece.end) - piece.start
        if (start >= end) continue
        piece.layout.drawnSelectionPath(start, end, piece.justified, scratch)
        outline.addPath(scratch, piece.x, top + piece.y)
    }
}
