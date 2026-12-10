package app.quokka.reader.selection

import app.quokka.engine.model.Block
import app.quokka.engine.model.Heading
import app.quokka.engine.model.Language
import app.quokka.engine.model.Paragraph
import app.quokka.engine.model.Preformatted
import app.quokka.engine.model.StyledText
import app.quokka.engine.model.Table
import app.quokka.engine.position.ReadingStream

/** Text a reader can select: paragraphs, headings, preformatted text and table cells. Pictures, ornaments and figure captions are not. */
fun Block.isSelectable() = this is Paragraph || this is Heading || this is Preformatted || this is Table

/** The text [range] covers, the way a reader would paste it: one paragraph per block, without inline pictures or soft hyphens. */
fun ReadingStream.text(range: TextRange): String {
    val parts = ArrayList<String>()
    for (index in range.start.index..range.end.index) {
        val block = block(index)
        if (!block.isSelectable()) continue
        val text = block.plainText()
        val part = text.substring(range.startIn(index).coerceIn(0, text.length), range.endIn(index, text.length).coerceIn(0, text.length))
        parts += part.filterNot { it == StyledText.OBJECT_REPLACEMENT || it == SOFT_HYPHEN }
    }
    return parts.filter { it.isNotBlank() }.joinToString("\n\n")
}

/**
 * [range] without spaces at its ends, and with ends inside the text they belong to: it never starts
 * at the end of a block, never ends at the start of one, and never ends in a picture.
 */
fun ReadingStream.tidy(range: TextRange): TextRange {
    fun text(index: Int) = block(index).let { if (it.isSelectable()) it.plainText() else "" }
    var start = range.start
    var end = range.end
    while (start < end) {
        val text = text(start.index)
        if (start.offset < text.length && !text[start.offset].isWhitespace()) break
        start = if (start.offset < text.length) TextPoint(start.index, start.offset + 1) else TextPoint(start.index + 1, 0)
    }
    while (end > start) {
        val text = text(end.index)
        val offset = end.offset.coerceAtMost(text.length)
        if (offset > 0 && !text[offset - 1].isWhitespace()) break
        end = if (offset > 0) TextPoint(end.index, offset - 1) else TextPoint(end.index - 1, text(end.index - 1).length)
    }
    return TextRange(start, end)
}

/** The language of the text at [point]: a language span's, else its block's, else the book's. Null when the book doesn't say. */
fun ReadingStream.languageAt(point: TextPoint): String? {
    val block = block(point.index)
    val styled = when (block) {
        is Paragraph -> block.text
        is Heading -> block.text
        is Preformatted -> block.text
        else -> null
    }
    val span = styled?.spans?.lastOrNull { it.style is Language && point.offset >= it.start && point.offset < it.end }
    if (span != null) return (span.style as Language).tag
    return languageOf(point.index)
}

/** The language of stream block [index]: its own, else the book's. Null when the book doesn't say. */
fun ReadingStream.languageOf(index: Int): String? = when (val block = block(index)) {
    is Paragraph -> block.lang
    is Heading -> block.lang
    else -> null
} ?: book.metadata.language

private const val SOFT_HYPHEN = '­'
