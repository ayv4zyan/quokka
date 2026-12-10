package app.quokka.engine.position

import app.quokka.engine.model.Block
import app.quokka.engine.model.BlockRange
import app.quokka.engine.model.Book
import app.quokka.engine.model.Fallback
import app.quokka.engine.model.Heading
import app.quokka.engine.model.Image
import app.quokka.engine.model.InternalTarget
import app.quokka.engine.model.Link
import app.quokka.engine.model.Nesting
import app.quokka.engine.model.NoteRef
import app.quokka.engine.model.Paragraph
import app.quokka.engine.model.Preformatted
import app.quokka.engine.model.SceneBreak
import app.quokka.engine.model.Stream
import app.quokka.engine.model.StyledText
import app.quokka.engine.model.Table

/**
 * Blocks a sheet shows over the text, so the reader sees them without leaving their place: a
 * note, or a document outside the reading order. The sheet opens at block [focus].
 *
 * Links that only lead back to the reference are left out, since the reference is right below
 * the sheet, which closes with back or a swipe.
 */
class Excerpt private constructor(
    override val book: Book,
    /** What the link pointed at. */
    val target: BlockRange,
    private val blocks: List<Block>,
    private val sources: List<BlockRange>,
    val focus: Int,
) : Passage {
    override val size get() = blocks.size

    override fun block(index: Int) = blocks[index]

    override fun chapter(index: Int) = target.chapter

    override fun startsChapter(index: Int) = false

    override fun source(index: Int) = sources[index]

    companion object {
        /**
         * The note at [target], set flush with the sheet's edges: a list or quote that holds all
         * of it, such as the numbered list of a book's endnotes, is left out. Null when [target]
         * holds no blocks.
         */
        fun note(book: Book, target: BlockRange): Excerpt? {
            val count = book.blocksOf(target.chapter, target.stream).size
            if (count == 0) return null
            val start = target.start.coerceIn(0, count - 1)
            val end = target.end.coerceIn(start + 1, count)
            return build(book, target, target.stream, start until end, focus = start)?.flush()
        }

        /** The whole document holding [target], opened at [target]. Null when it holds no blocks. */
        fun document(book: Book, target: BlockRange): Excerpt? {
            val indices = book.blocksOf(target.chapter, Stream.MAIN).indices
            return build(book, target, Stream.MAIN, indices, focus = target.start)
        }

        private fun build(book: Book, target: BlockRange, stream: Stream, indices: IntRange, focus: Int): Excerpt? {
            val list = book.blocksOf(target.chapter, stream)
            val blocks = ArrayList<Block>()
            val sources = ArrayList<BlockRange>()
            var shownFocus = 0
            for (index in indices) {
                val source = BlockRange(target.chapter, index, index + 1, stream)
                // A block that held nothing but a link back is left out.
                val block = book.withoutLinksBack(list[index], source) ?: continue
                if (index < focus) shownFocus = blocks.size + 1
                blocks += block
                sources += source
            }
            if (blocks.isEmpty()) {
                // Nothing but links back: showing them beats showing nothing.
                if (indices.isEmpty()) return null
                return Excerpt(book, target, indices.map { list[it] }, indices.map { BlockRange(target.chapter, it, it + 1, stream) }, 0)
            }
            return Excerpt(book, target, blocks, sources, shownFocus.coerceAtMost(blocks.size - 1))
        }

        private fun Excerpt.flush(): Excerpt {
            val quotes = blocks.minOf { it.nesting.quoteDepth }
            val lists = blocks.minOf { it.nesting.listDepth }
            if (quotes == 0 && lists == 0) return this
            val flush = blocks.map { block ->
                val nesting = block.nesting
                val listDepth = nesting.listDepth - lists
                block.withNesting(Nesting(nesting.quoteDepth - quotes, listDepth, nesting.marker.takeIf { listDepth > 0 }))
            }
            return Excerpt(book, target, flush, sources, focus)
        }
    }
}

/**
 * What following a link from block [from] to [target] shows over the text, or null when the
 * reader goes to [target] in this stream instead. [note] when the link is a note reference.
 *
 * A note reference shows its note, unless it is a note's own link back to the reference. Any
 * link shows what the stream doesn't hold: a note the book hides from the text, or a document
 * outside the reading order, opened at [target].
 */
fun ReadingStream.excerptFor(target: BlockRange, note: Boolean, from: BlockRange): Excerpt? = when {
    note && !book.leadsBack(from, target) -> Excerpt.note(book, target)
    target.stream == Stream.NOTES -> Excerpt.note(book, target)
    indexOf(target.chapter, target.start) == null -> Excerpt.document(book, target)
    else -> null
}

/**
 * Whether a link from block [from] to [target] leads back to a note reference to [from]: the
 * link a note has back to where the text refers to it. A note and its reference point at each
 * other, so the one that points back in the book is the note: notes come after their references,
 * and notes the book hides from the text come after all of it.
 */
fun Book.leadsBack(from: BlockRange, target: BlockRange): Boolean {
    val backward = if (from.stream != target.stream) {
        from.stream == Stream.NOTES
    } else {
        target.chapter < from.chapter || target.chapter == from.chapter && target.start < from.start
    }
    if (!backward) return false
    val block = blocksOf(target.chapter, target.stream).getOrNull(target.start) ?: return false
    return block.texts().any { text ->
        text.spans.any { span ->
            val reference = (span.style as? NoteRef)?.target
            reference != null && reference.chapter == from.chapter && reference.stream == from.stream &&
                reference.start < from.end && from.start < reference.end
        }
    }
}

private fun Book.blocksOf(chapter: Int, stream: Stream): List<Block> {
    val found = chapters.getOrNull(chapter) ?: return emptyList()
    return if (stream == Stream.NOTES) found.notes else found.blocks
}

/** [block], which sits at [source], without its links back to references; null when nothing else is left of it. */
private fun Book.withoutLinksBack(block: Block, source: BlockRange): Block? {
    var emptied = false
    val result = block.mapTexts { text ->
        val cuts = text.spans.filter { span ->
            val target = when (val style = span.style) {
                is NoteRef -> style.target
                is Link -> (style.target as? InternalTarget)?.range
                else -> null
            }
            target != null && leadsBack(source, target)
        }.map { it.start until it.end }
        if (cuts.isEmpty()) return@mapTexts text
        text.without(cuts).also { if (it.text.isBlank()) emptied = true }
    }
    return if (emptied && (block is Paragraph || block is Heading)) null else result
}

/** This text without the characters in [cuts], and without the spaces and empty brackets that a cut leaves behind. */
private fun StyledText.without(cuts: List<IntRange>): StyledText {
    val removed = BooleanArray(text.length)
    for (cut in cuts) for (i in cut) if (i in text.indices) removed[i] = true
    for (cut in cuts) {
        var before = cut.first - 1
        var after = cut.last + 1
        // "[" and "]" around a label that was the link.
        while (before >= 0 && after < text.length && text[before] to text[after] in BRACKETS) {
            removed[before--] = true
            removed[after++] = true
        }
        while (before >= 0 && removed[before]) before--
        while (after < text.length && removed[after]) after++
        val spaceBefore = before >= 0 && text[before].isWhitespace()
        val spaceAfter = after < text.length && text[after].isWhitespace()
        when {
            // At the start of the text, or between two spaces: the spaces after the cut go.
            before < 0 || spaceBefore && spaceAfter -> while (after < text.length && text[after].isWhitespace()) removed[after++] = true
            // At the end of the text: the spaces before it go.
            after >= text.length -> while (before >= 0 && text[before].isWhitespace()) removed[before--] = true
        }
    }
    val shift = IntArray(text.length + 1)
    for (i in text.indices) shift[i + 1] = shift[i] + if (removed[i]) 0 else 1
    val kept = buildString { for (i in text.indices) if (!removed[i]) append(text[i]) }
    val spans = spans.mapNotNull { span ->
        val start = shift[span.start.coerceIn(0, text.length)]
        val end = shift[span.end.coerceIn(0, text.length)]
        if (start < end) span.copy(start = start, end = end) else null
    }
    return StyledText(kept, spans)
}

private val BRACKETS = setOf('[' to ']', '(' to ')', '{' to '}')

private fun Block.texts(): List<StyledText> = when (this) {
    is Paragraph -> listOf(text)
    is Heading -> listOf(text)
    is Preformatted -> listOf(text)
    is Table -> rows.flatMap { row -> row.cells.map { it.text } }
    is Image, is SceneBreak, is Fallback -> emptyList()
}

private fun Block.mapTexts(transform: (StyledText) -> StyledText): Block = when (this) {
    is Paragraph -> copy(text = transform(text))
    is Heading -> copy(text = transform(text))
    is Preformatted -> copy(text = transform(text))
    is Table -> copy(rows = rows.map { row -> row.copy(cells = row.cells.map { it.copy(text = transform(it.text)) }) })
    is Image, is SceneBreak, is Fallback -> this
}

private fun Block.withNesting(nesting: Nesting): Block = when (this) {
    is Paragraph -> copy(nesting = nesting)
    is Heading -> copy(nesting = nesting)
    is Preformatted -> copy(nesting = nesting)
    is Table -> copy(nesting = nesting)
    is Image -> copy(nesting = nesting)
    is SceneBreak -> copy(nesting = nesting)
    is Fallback -> copy(nesting = nesting)
}
