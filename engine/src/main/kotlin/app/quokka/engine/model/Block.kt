package app.quokka.engine.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * One unit of the reading stream. Blocks form a flat list: quotes and lists are expressed by
 * [nesting], not by a tree, which is what a virtualized scroll renderer needs.
 */
@Serializable
sealed interface Block {
    val nesting: Nesting

    /** The block's text as plain characters; used for positions, search and word counts. */
    fun plainText(): String
}

@Serializable
@SerialName("paragraph")
data class Paragraph(
    val text: StyledText,
    val align: Align = Align.START,
    /** Language of the paragraph, only when it differs from the book's language. */
    val lang: String? = null,
    override val nesting: Nesting = Nesting.NONE,
) : Block {
    override fun plainText() = text.text
}

@Serializable
@SerialName("heading")
data class Heading(
    val level: Int,
    val text: StyledText,
    val lang: String? = null,
    override val nesting: Nesting = Nesting.NONE,
) : Block {
    override fun plainText() = text.text
}

@Serializable
@SerialName("image")
data class Image(
    /** Path of the image inside the EPUB. */
    val source: String,
    val alt: String = "",
    /** Intrinsic size from the markup, when the publisher declared it. */
    val width: Int? = null,
    val height: Int? = null,
    /** Size relative to the text, when the book sets one; it wins over [width] and [height]. */
    val size: RelativeSize? = null,
    override val nesting: Nesting = Nesting.NONE,
) : Block {
    override fun plainText() = ""
}

@Serializable
@SerialName("scene-break")
data class SceneBreak(override val nesting: Nesting = Nesting.NONE) : Block {
    override fun plainText() = ""
}

/** Text whose line breaks and spacing are meaningful (code, ASCII art). */
@Serializable
@SerialName("preformatted")
data class Preformatted(
    val text: StyledText,
    override val nesting: Nesting = Nesting.NONE,
) : Block {
    override fun plainText() = text.text
}

@Serializable
@SerialName("table")
data class Table(
    val rows: List<TableRow>,
    override val nesting: Nesting = Nesting.NONE,
) : Block {
    override fun plainText() = rows.joinToString("\n") { row -> row.cells.joinToString("\t") { it.text.text } }
}

@Serializable
data class TableRow(val cells: List<TableCell>)

@Serializable
data class TableCell(
    val text: StyledText,
    val header: Boolean = false,
    val colSpan: Int = 1,
    val rowSpan: Int = 1,
)

/**
 * Content Quokka can't express as text or images (MathML, drawn SVG). The renderer shows
 * [markup] in a dedicated view; [description] is its text alternative.
 */
@Serializable
@SerialName("fallback")
data class Fallback(
    val kind: FallbackKind,
    val markup: String,
    val description: String = "",
    override val nesting: Nesting = Nesting.NONE,
) : Block {
    override fun plainText() = description
}

@Serializable
enum class FallbackKind { MATH, SVG }

@Serializable
enum class Align { START, CENTER, END }

/** How deep a block sits inside quotes and lists. */
@Serializable
data class Nesting(
    val quoteDepth: Int = 0,
    val listDepth: Int = 0,
    /** Set on the first block of a list item. */
    val marker: ListMarker? = null,
) {
    companion object {
        val NONE = Nesting()
    }
}

@Serializable
data class ListMarker(val ordered: Boolean, val number: Int = 1, val numbering: Numbering = Numbering.DECIMAL) {
    /** The marker as it should read, for example "3.", "c." or "iv.". Unordered markers are a bullet. */
    fun label(): String = if (!ordered) "\u2022" else when (numbering) {
        Numbering.DECIMAL -> "$number."
        Numbering.LOWER_ALPHA -> "${alpha(number)}."
        Numbering.UPPER_ALPHA -> "${alpha(number).uppercase()}."
        Numbering.LOWER_ROMAN -> "${roman(number)}."
        Numbering.UPPER_ROMAN -> "${roman(number).uppercase()}."
    }

    private fun alpha(n: Int): String {
        if (n <= 0) return n.toString()
        val sb = StringBuilder()
        var v = n
        while (v > 0) {
            v -= 1
            sb.append('a' + v % 26)
            v /= 26
        }
        return sb.reverse().toString()
    }

    private fun roman(n: Int): String {
        if (n <= 0 || n >= 4000) return n.toString()
        val values = intArrayOf(1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1)
        val symbols = arrayOf("m", "cm", "d", "cd", "c", "xc", "l", "xl", "x", "ix", "v", "iv", "i")
        val sb = StringBuilder()
        var v = n
        for (i in values.indices) {
            while (v >= values[i]) {
                sb.append(symbols[i])
                v -= values[i]
            }
        }
        return sb.toString()
    }
}

@Serializable
enum class Numbering { DECIMAL, LOWER_ALPHA, UPPER_ALPHA, LOWER_ROMAN, UPPER_ROMAN }

internal fun Block.mapTexts(transform: (StyledText) -> StyledText): Block = when (this) {
    is Paragraph -> transform(text).let { if (it === text) this else copy(text = it) }
    is Heading -> transform(text).let { if (it === text) this else copy(text = it) }
    is Preformatted -> transform(text).let { if (it === text) this else copy(text = it) }
    is Table -> {
        var changed = false
        val mappedRows = rows.map { row ->
            var rowChanged = false
            val mappedCells = row.cells.map { cell ->
                val mapped = transform(cell.text)
                if (mapped === cell.text) cell else {
                    rowChanged = true
                    cell.copy(text = mapped)
                }
            }
            if (!rowChanged) row else {
                changed = true
                row.copy(cells = mappedCells)
            }
        }
        if (changed) copy(rows = mappedRows) else this
    }
    is Image, is SceneBreak, is Fallback -> this
}
