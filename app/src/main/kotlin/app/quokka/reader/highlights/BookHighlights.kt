package app.quokka.reader.highlights

import app.quokka.engine.position.Locators
import app.quokka.engine.position.Position
import app.quokka.library.Highlight
import app.quokka.library.Highlights
import app.quokka.library.OpenBook
import app.quokka.reader.selection.TextPoint
import app.quokka.reader.selection.TextRange
import app.quokka.reader.selection.text
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

/** A highlight placed in the open book's reading stream. */
data class PlacedHighlight(val highlight: Highlight, val range: TextRange)

/**
 * The open book's highlights, in reading order. A change shows at once and reaches the database
 * through [disk], which runs one task at a time, so writes land in the order they were made.
 */
class BookHighlights(private val book: OpenBook, private val store: Highlights, private val disk: CoroutineScope) {
    private val state = MutableStateFlow<List<PlacedHighlight>>(emptyList())
    val placed: StateFlow<List<PlacedHighlight>> = state

    /** Reads the book's highlights and places them, finding their text again if the book was converted anew. */
    fun load() {
        disk.launch {
            val stored = store.inBook(book.id).mapNotNull(::place)
            state.update { (stored + it).distinctBy { placed -> placed.highlight.id }.sortedBy { placed -> placed.range.start } }
        }
    }

    /** Highlights [range]. Highlights it overlaps or touches join it, so one passage is one highlight. */
    fun add(range: TextRange) {
        val joined = state.value.filter { it.range.touches(range) }
        val union = joined.fold(range) { all, other -> all.union(other.range) }
        val highlight = Highlight(UUID.randomUUID().toString(), locate(union.start), locate(union.end), book.stream.text(union))
        val replaced = joined.map { it.highlight.id }
        state.update { all -> (all.filterNot { it.highlight.id in replaced } + PlacedHighlight(highlight, union)).sortedBy { it.range.start } }
        disk.launch { store.add(book.id, highlight, replaced) }
    }

    fun remove(id: String) {
        state.update { all -> all.filterNot { it.highlight.id == id } }
        disk.launch { store.remove(id) }
    }

    private fun locate(point: TextPoint) = Locators.locate(book.book, book.stream.position(point.index, point.offset))

    private fun place(highlight: Highlight): PlacedHighlight? {
        val start = point(Locators.resolve(book.book, highlight.start)) ?: return null
        val end = point(Locators.resolve(book.book, highlight.end)) ?: return null
        return if (start < end) PlacedHighlight(highlight, TextRange(start, end)) else null
    }

    /** Where [position] is in the stream; null in a chapter the stream leaves out. */
    private fun point(position: Position) = book.stream.indexOf(position.chapter, position.block)?.let { TextPoint(it, position.offset) }
}
