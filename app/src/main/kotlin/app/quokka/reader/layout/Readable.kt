package app.quokka.reader.layout

import android.graphics.Rect

/**
 * Something on the page that TalkBack reads, at [bounds] in its block's pixels. Decorations (scene
 * breaks, quote rules, the re-entry mark) read nothing, so they have none.
 */
sealed class Readable(val bounds: Rect) {
    /**
     * Text TalkBack moves through by character, word and line: [piece] of the block's text. A list
     * item reads its [marker] first. [selectable] text can be selected, as with a finger. A table's
     * cells follow their [Table], each in its [cell].
     */
    class Text(
        bounds: Rect,
        val piece: TextPiece,
        val heading: Boolean = false,
        val marker: String? = null,
        val selectable: Boolean = true,
        val cell: Cell? = null,
    ) : Readable(bounds)

    /** A picture or a formula, which [alt] describes; [open] shows it fullscreen, when there is more to see there. */
    class Picture(bounds: Rect, val alt: String, val open: Tap?) : Readable(bounds)

    /** A table of [rows] and [columns], whose cells follow it; [open] shows it fullscreen, when it is drawn smaller than its words. */
    class Table(bounds: Rect, val rows: Int, val columns: Int, val open: Tap?) : Readable(bounds)

    class Button(bounds: Rect, val label: String, val tap: Tap) : Readable(bounds)

    /** Where a cell sits in its table. */
    class Cell(val row: Int, val column: Int, val rowSpan: Int, val columnSpan: Int, val header: Boolean)
}
